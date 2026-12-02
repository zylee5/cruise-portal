import { useEffect, useRef, useState } from 'react';
import { Icon } from '../../shared/icons';
import { PassengerApiError, passengerApi } from '../../shared/passengerApi';
import type { Attendee, GroupMember, Person, Reservation } from '../../shared/passengerApi';
import type { Update } from './Reservation';
import { PeopleSheet } from './Reserve';
import type { Choice } from './Reserve';
import { dayName, localMoment, mealWord, nameList, seatsText } from './diningFormat';

const fullName = (person: Person) => `${person.givenName} ${person.surname}`;

/** True while the scheduled start is in the future (R-05 Decision 1, R-06 Decision 1). */
export const beforeStart = (reservation: Reservation, now = Date.now()) => now < Date.parse(reservation.session.startsAt);

type Outcome = { reservation: Reservation | null; notice: string };

/** Sends one reservation change with a mutation ID that a retry after a lost response reuses. */
export function useChange() {
  const mutation = useRef<{ id: string; key: string } | null>(null);
  return async function change(path: string, body: Record<string, unknown>) {
    const key = JSON.stringify([path, body]);
    if (!mutation.current || mutation.current.key !== key) mutation.current = { id: crypto.randomUUID(), key };
    try {
      const result = await passengerApi<unknown>(path, 'POST', { ...body, mutationId: mutation.current.id });
      mutation.current = null;
      return result;
    } catch (error) {
      if (error instanceof PassengerApiError) mutation.current = null;
      throw error;
    }
  };
}

/** Transfer management sheet (mock 4.1–4.3, R-05 contract). */
export function TransferSheet({ reservation, onClose, onDone }: {
  reservation: Reservation; onClose: () => void; onDone: (outcome: Outcome) => void;
}) {
  const [current, setCurrent] = useState(reservation);
  const [choice, setChoice] = useState('');
  const [pending, setPending] = useState(false);
  const [problem, setProblem] = useState<string[] | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const change = useChange();
  useEffect(() => { heading.current?.focus(); }, []);

  const me = current.viewer.passengerId;
  const options = current.attendees.filter(person => person.passengerId !== current.manager.passengerId);
  const eligible = options.filter(person => person.canManage);
  const chosen = options.find(person => person.passengerId === choice && person.canManage);
  const managerAttends = current.attendees.some(person => person.passengerId === me);

  async function transfer() {
    if (!chosen || pending) return;
    setPending(true);
    setProblem(null);
    try {
      const next = await change(`/dining/reservations/${current.id}/transfer`, { expectedRevision: current.revision, newManagerId: chosen.passengerId }) as Reservation;
      // A manager who does not attend loses access, so the list-page message names the reservation (R-05 Amendment 1).
      const session = current.session;
      const notice = next && (next.viewer.manager || next.viewer.attendee) ? `${fullName(chosen)} now manages this reservation.`
        : `${fullName(chosen)} now manages the ${mealWord(session.mealPeriod)} on ${dayName(session.sessionDate)} at ${session.restaurantName}. You no longer have access to it.`;
      onDone({ reservation: next, notice });
    } catch (error) {
      const body = error instanceof PassengerApiError ? error.body : {};
      const fresh = (body.reservation as Reservation | undefined) ?? null;
      if (fresh) { setCurrent(fresh); setChoice(''); }
      if (error instanceof PassengerApiError && error.code === 'MANAGER_NOT_ELIGIBLE') {
        const still = fresh?.attendees.find(person => person.passengerId === chosen.passengerId);
        setProblem([still ? `${chosen.givenName} can no longer manage this reservation.` : `${fullName(chosen)} has left this reservation.`]);
      } else if (error instanceof PassengerApiError && error.code === 'REVISION_CONFLICT') {
        setProblem(['The reservation changed. Check the people and try again.']);
      } else if (error instanceof PassengerApiError && error.code === 'CHANGE_CLOSED') {
        setProblem(['The meal has started, so management can no longer change.']);
      } else {
        setProblem([error instanceof PassengerApiError ? error.message : 'The connection failed. Try again.']);
      }
    } finally {
      setPending(false);
    }
  }

  const noOne = eligible.length === 0;
  return <div className="overlay">
    <div className="scrim" aria-hidden="true" onClick={() => { if (!pending) onClose(); }} />
    <div className="sheet" role="dialog" aria-modal="true" aria-labelledby="transfer-title">
      <div className="grip" aria-hidden="true" />
      <h2 id="transfer-title" ref={heading} tabIndex={-1}>Transfer management</h2>
      {problem && <div role="alert" className="alert"><Icon name="alert" /><strong>Management was not transferred.</strong>
        {problem.map(line => <p key={line}>{line}</p>)}</div>}
      <fieldset disabled={pending}>
        <legend>New manager</legend>
        {options.some(person => person.minor) && <p className="hint">Only adults on this reservation can manage it.</p>}
        {options.map(person => <Option key={person.passengerId} person={person} checked={choice === person.passengerId} onPick={setChoice} />)}
      </fieldset>
      {noOne ? <p className="lead">No other adult on this reservation can manage it. You still manage it.</p>
        : chosen && <p className="lead">{chosen.givenName} takes over right away. {managerAttends
          ? `You keep your seat, but only ${chosen.givenName} can make changes.` : 'You lose access to this reservation.'} {chosen.givenName} won't get a message, so let them know.</p>}
      <div className="btns">
        {!noOne && <button type="button" disabled={!chosen || pending} onClick={() => void transfer()}>
          {pending ? 'Transferring…' : chosen ? `Transfer to ${chosen.givenName}` : 'Choose a new manager'}</button>}
        <button type="button" className="secondary" disabled={pending} onClick={onClose}>Close</button>
      </div>
    </div>
  </div>;
}

function Option({ person, checked, onPick }: { person: Attendee; checked: boolean; onPick: (id: string) => void }) {
  const id = `manager-${person.passengerId}`;
  const reason = person.canManage ? null : person.minor ? 'Minor' : 'Not eligible';
  return <label htmlFor={id} className={`check${reason ? ' off' : ''}`}>
    <input id={id} type="radio" name="new-manager" checked={checked} disabled={Boolean(reason)} onChange={() => onPick(person.passengerId)} />
    <span className="who"><span>{fullName(person)}</span>{reason && <small>{reason}</small>}</span>
  </label>;
}


const addOpen = (reservation: Reservation) => ['OPEN', 'FULL'].includes(reservation.session.availability);
const capital = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);

/** Deadline lines (mock 3.3, 3.4, 5.6, 5.7; R-06 §3 Frontend). */
export function Deadlines({ reservation }: { reservation: Reservation }) {
  const session = reservation.session;
  const meal = mealWord(session.mealPeriod);
  const start = session.localStart;
  if (reservation.status !== 'ACTIVE') return null;
  if (!beforeStart(reservation)) {
    return <ul className="deadlines"><li className="closed"><Icon name="clock" /><span>
      {capital(meal)} started at <b>{start}</b>. The reservation can no longer change.</span></li></ul>;
  }
  const viewer = reservation.viewer;
  const self = reservation.attendees.find(person => person.passengerId === viewer.passengerId);
  if (!viewer.manager) {
    return self && !self.minor ? <ul className="deadlines"><li><Icon name="clock" /><span>You can leave until <b>{start}</b>, when {meal} starts</span></li></ul> : null;
  }
  const close = reservation.addUntilLocal ? localMoment(reservation.addUntilLocal, session.sessionDate) : null;
  const many = reservation.attendees.length > 1;
  const verbs = viewer.attendee ? many ? 'Leave, remove, transfer or cancel' : 'Leave or cancel'
    : many ? 'Remove, transfer or cancel' : 'Remove or cancel';
  return <ul className="deadlines">
    {close && (addOpen(reservation)
      ? <li><Icon name="plus" /><span>Add people until <b>{close}</b>, when booking closes</span></li>
      : <li className="closed"><Icon name="plus" /><span>Adding people closed at <b>{close}</b>, when booking closed</span></li>)}
    <li><Icon name="clock" /><span>{verbs} until <b>{start}</b>, when {meal} starts</span></li>
  </ul>;
}

type Confirm = { title: string; body: string; confirm: string; keep: string; danger: boolean; run: () => Promise<void> };

/** A confirmation for one change that cannot be undone (mock 5.2–5.5, 5.8). */
export function ConfirmDialog({ confirm, onClose }: { confirm: Confirm; onClose: () => void }) {
  const [pending, setPending] = useState(false);
  const [problem, setProblem] = useState('');
  const keep = useRef<HTMLButtonElement>(null);
  useEffect(() => { keep.current?.focus(); }, []);
  return <div className="overlay">
    <div className="scrim" aria-hidden="true" onClick={() => { if (!pending) onClose(); }} />
    <div className="dialog" role="alertdialog" aria-modal="true" aria-labelledby="confirm-title" aria-describedby="confirm-body">
      <h2 id="confirm-title">{confirm.title}</h2>
      <p id="confirm-body">{confirm.body}</p>
      {problem && <div role="alert" className="alert"><Icon name="alert" /><strong>Nothing changed.</strong><p>{problem}</p></div>}
      <div className="btns">
        <button type="button" className={confirm.danger ? 'danger' : undefined} disabled={pending} onClick={() => {
          setPending(true);
          setProblem('');
          confirm.run().catch((error: unknown) => setProblem(error instanceof Error ? error.message : 'The connection failed. Try again.'))
            .finally(() => setPending(false));
        }}>{pending ? 'Please wait…' : confirm.confirm}</button>
        <button type="button" ref={keep} className="secondary" disabled={pending} onClick={onClose}>{confirm.keep}</button>
      </div>
    </div>
  </div>;
}

/** Runs one R-06 change. A changed reservation reloads the page, closes the dialog, and says that nothing changed. */
function useRun(reservation: Reservation, update: Update, close: () => void) {
  const change = useChange();
  return async function run(path: string, extra: Record<string, unknown> = {}) {
    try {
      const result = await change(`/dining/reservations/${reservation.id}${path}`, { expectedRevision: reservation.revision, ...extra }) as { reservation: Reservation | null } | null;
      return result?.reservation ?? null;
    } catch (error) {
      if (!(error instanceof PassengerApiError)) throw new Error('The connection failed. Try again.', { cause: error });
      const fresh = error.body.reservation as Reservation | undefined;
      if (error.code === 'REVISION_CONFLICT' && fresh) {
        close();
        update(fresh, 'The reservation changed meanwhile, so nothing changed. Check it and try again.');
        return undefined;
      }
      const meal = mealWord(reservation.session.mealPeriod);
      if (error.code === 'CHANGE_CLOSED') throw new Error(`The ${meal} has started, so the reservation can no longer change.`, { cause: error });
      if (error.code === 'ADD_CLOSED') throw new Error(`Booking for this ${meal} has closed, so people can no longer be added.`, { cause: error });
      if (error.code === 'ENTRY_ALREADY_RECORDED') throw new Error(error.message || 'Cannot cancel or remove a guest who has already checked in.', { cause: error });
      throw new Error(error.message, { cause: error });
    }
  };
}

type ActionProps = { reservation: Reservation; update: Update; onGone: (notice: string, to?: 'managed') => void };

/** The Leave or Remove button in a person row, for the manager (mock 3.3, 5.2, 5.3, 5.4, 5.8). */
export function RowAction({ reservation, person, update, onGone }: ActionProps & { person: Person & { entered?: boolean } }) {
  const [open, setOpen] = useState(false);
  const run = useRun(reservation, update, () => setOpen(false));
  if (reservation.status !== 'ACTIVE' || !beforeStart(reservation) || !reservation.viewer.manager) return null;
  const self = person.passengerId === reservation.viewer.passengerId;
  const anyEntered = reservation.attendees.some(item => Boolean(item.entered));
  const blocked = Boolean(person.entered) || (self && Boolean(reservation.leavePreview?.cancels) && anyEntered);
  const confirm = self ? leaveConfirm(reservation, run, update, onGone) : removeConfirm(reservation, person, run, update);
  return <>
    <button type="button" className="textbtn" aria-label={self ? 'Leave' : `Remove ${person.givenName}`} disabled={blocked} onClick={() => setOpen(true)}>{self ? 'Leave' : 'Remove'}</button>
    {open && !blocked && <ConfirmDialog confirm={{ ...confirm, run: async () => { await confirm.run(); setOpen(false); } }} onClose={() => setOpen(false)} />}
  </>;
}

type Run = ReturnType<typeof useRun>;

function leaveConfirm(reservation: Reservation, run: Run, update: Update, onGone: (notice: string) => void): Confirm {
  const meal = mealWord(reservation.session.mealPeriod);
  const me = reservation.viewer.passengerId;
  const preview = reservation.leavePreview;
  const others = reservation.attendees.filter(person => person.passengerId !== me);
  let body = 'Your seat is released for other passengers.';
  let confirm = 'Leave';
  if (preview?.cancels) {
    confirm = 'Leave and cancel';
    const losing = preview.losing.map(person => person.givenName);
    body = losing.length === 0 ? 'You are the only person on this reservation, so leaving cancels it and releases your seat.'
      : `No other adult is coming, so leaving cancels this reservation. ${nameList(losing)} ${losing.length === 1 ? 'loses their seat' : 'lose their seats'} too.`;
  } else if (reservation.viewer.manager && preview?.successor) {
    body = `You manage this reservation. After you leave, ${fullName(preview.successor)} will manage it. ${nameList(others.map(person => person.givenName))} ${others.length === 1 ? 'keeps their seat' : 'keep their seats'}.`;
  }
  return { title: `Leave this ${meal}?`, body, confirm, keep: 'Stay', danger: Boolean(preview?.cancels), run: async () => {
    const result = await run(`/attendees/${encodeURIComponent(me)}/remove`);
    if (result === undefined) return;
    if (result && (result.viewer.manager || result.viewer.attendee)) update(result, `You left this ${meal}.`);
    else onGone(preview?.cancels ? `You left this ${meal}. The reservation is cancelled.` : `You left this ${meal}.`);
  } };
}

function removeConfirm(reservation: Reservation, person: Person, run: Run, update: Update): Confirm {
  const meal = mealWord(reservation.session.mealPeriod);
  const last = reservation.attendees.length === 1;
  return {
    title: `Remove ${person.givenName} from this ${meal}?`,
    body: last ? `${person.givenName} is the only person on this reservation, so removing them cancels it.` : 'Their seat is released for other passengers.',
    confirm: last ? 'Remove and cancel' : `Remove ${person.givenName}`, keep: `Keep ${person.givenName}`, danger: last,
    run: async () => {
      const result = await run(`/attendees/${encodeURIComponent(person.passengerId)}/remove`);
      if (result === undefined) return;
      update(result, result?.status === 'CANCELLED' ? 'Reservation cancelled.' : `${fullName(person)} was removed.`);
    },
  };
}

/** The actions under the people list, by the viewer's role (R-05, R-06). */
export function ReservationActions({ reservation, update, onGone }: ActionProps) {
  const [sheet, setSheet] = useState<'transfer' | 'add' | 'cancel' | 'leave' | null>(null);
  const [group, setGroup] = useState<GroupMember[] | 'failed' | null>(null);
  const run = useRun(reservation, update, () => setSheet(null));
  if (reservation.status !== 'ACTIVE' || !beforeStart(reservation)) return null;
  const viewer = reservation.viewer;
  const meal = mealWord(reservation.session.mealPeriod);
  const self = reservation.attendees.find(person => person.passengerId === viewer.passengerId);
  const anyEntered = reservation.attendees.some(person => Boolean(person.entered));

  if (!viewer.manager) {
    if (!self || self.minor) return null;
    const leaveBlocked = Boolean(self.entered) || (Boolean(reservation.leavePreview?.cancels) && anyEntered);
    const leave = leaveConfirm(reservation, run, update, onGone);
    return <>
      <div className="actions"><button type="button" className="secondary warn" disabled={leaveBlocked} onClick={() => setSheet('leave')}>Leave this {meal}</button></div>
      {sheet === 'leave' && !leaveBlocked && <ConfirmDialog confirm={{ ...leave, run: async () => { await leave.run(); setSheet(null); } }} onClose={() => setSheet(null)} />}
    </>;
  }

  const others = reservation.attendees.filter(person => person.passengerId !== reservation.manager.passengerId);
  const seatsNames = reservation.attendees.map(person => person.passengerId === viewer.passengerId ? 'you' : person.givenName);
  const cancel: Confirm = {
    title: 'Cancel this reservation?', keep: 'Keep reservation', confirm: 'Cancel reservation', danger: true,
    body: reservation.attendees.length === 1 ? `The seat is released: ${seatsNames[0]}. You cannot undo this.`
      : `All ${reservation.attendees.length} seats are released: ${nameList(seatsNames)}. You cannot undo this.`,
    run: async () => {
      const result = await run('/cancel');
      if (result === undefined) return;
      setSheet(null);
      onGone('Reservation cancelled.', 'managed');
    },
  };
  function openAdd() {
    setSheet('add');
    if (Array.isArray(group)) return;
    passengerApi<{ items: GroupMember[] }>('/dining/group').then(body => setGroup(body?.items ?? 'failed'), () => setGroup('failed'));
  }
  const active = new Set(reservation.attendees.map(person => person.passengerId));
  const choices: Choice[] = Array.isArray(group) ? group.map(member => ({ ...member, locked: active.has(member.passengerId) })) : [];
  return <>
    <div className="actions">
      {addOpen(reservation) && <button type="button" onClick={openAdd}><Icon name="plus" />Add people</button>}
      {others.length > 0 && <button type="button" className="secondary" onClick={() => setSheet('transfer')}><Icon name="swap" />Transfer management</button>}
      <button type="button" className="textbtn danger" disabled={anyEntered} onClick={() => setSheet('cancel')}>Cancel reservation</button>
    </div>
    {sheet === 'transfer' && <TransferSheet reservation={reservation} onClose={() => setSheet(null)} onDone={({ reservation: next, notice }) => {
      setSheet(null);
      if (next && (next.viewer.manager || next.viewer.attendee)) update(next, notice);
      else onGone(notice);
    }} />}
    {sheet === 'cancel' && !anyEntered && <ConfirmDialog confirm={cancel} onClose={() => setSheet(null)} />}
    {sheet === 'add' && group === 'failed' && <ConfirmDialog confirm={{ title: 'Your booking group could not load', body: 'Check your connection to the ship network.',
      confirm: 'Try again', keep: 'Close', danger: false, run: async () => { setGroup(null); openAdd(); } }} onClose={() => setSheet(null)} />}
    {sheet === 'add' && Array.isArray(group) && <PeopleSheet title="Add people" session={reservation.session} people={choices} me={viewer.passengerId}
      hint="Choose from your booking group." initial={[]} submitLabel={count => `Add ${seatsText(count)}`} pendingLabel="Adding…"
      send={async (attendeeIds, mutationId) => {
        const result = await passengerApi<{ reservation: Reservation | null }>(`/dining/reservations/${reservation.id}/attendees`, 'POST',
          { mutationId, expectedRevision: reservation.revision, attendeeIds });
        return result?.reservation ?? null;
      }}
      result={next => <div className="done"><span className="okmark" aria-hidden="true"><Icon name="check" /></span>
        <h2 id="sheet-title" tabIndex={-1}>{seatsText(next.attendees.length - reservation.attendees.length)} added</h2>
        <p className="muted">{nameList(next.attendees.filter(person => !active.has(person.passengerId)).map(fullName))}</p></div>}
      onDone={next => { setSheet(null); if (next) update(next, 'People added.'); }} onClose={() => setSheet(null)} />}
  </>;
}
