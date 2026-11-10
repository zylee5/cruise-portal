import { useEffect, useRef, useState } from 'react';
import { Icon } from './icons';
import { PassengerApiError, passengerApi } from './passengerApi';
import type { Attendee, Person, Reservation } from './passengerApi';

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
      onDone({ reservation: next, notice: `${fullName(chosen)} now manages this reservation.` });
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


/** The actions of the reservation page by the viewer's role (R-05; R-06 adds more). */
export function ReservationActions({ reservation, update, onGone }: {
  reservation: Reservation; update: (next: Reservation | null, notice?: string) => void;
  /** The viewer can no longer read the reservation: return to Dining with this message. */
  onGone: (notice: string) => void;
}) {
  const [sheet, setSheet] = useState<'transfer' | null>(null);
  if (reservation.status !== 'ACTIVE' || !beforeStart(reservation)) return null;
  const others = reservation.attendees.filter(person => person.passengerId !== reservation.manager.passengerId);
  const canTransfer = reservation.viewer.manager && others.length > 0;
  if (!canTransfer) return null;
  return <>
    <div className="actions">
      <button type="button" className="secondary" onClick={() => setSheet('transfer')}><Icon name="swap" />Transfer management</button>
    </div>
    {sheet === 'transfer' && <TransferSheet reservation={reservation} onClose={() => setSheet(null)} onDone={({ reservation: next, notice }) => {
      setSheet(null);
      if (next && (next.viewer.manager || next.viewer.attendee)) update(next, notice);
      else onGone(notice);
    }} />}
  </>;
}
