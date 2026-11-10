import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Icon } from './icons';
import { PassengerApiError, unavailable } from './passengerApi';
import type { Conflict, DiningSession, Person, Reservation } from './passengerApi';
import { dayName, localMoment, mealWord, seatsText } from './diningFormat';

/** A person that the sheet can offer. `locked` people show checked and cannot change (R-06 Add people). */
export type Choice = Person & { minor: boolean; onboard?: boolean; viewer?: boolean; locked?: boolean; unavailable?: string };

type Problem = { tone: 'fixable' | 'final'; lines: string[]; byPerson: Record<string, string> };

const nameOf = (person: Person, me: string) => person.passengerId === me ? 'You' : person.givenName;
const fullName = (person: Person) => `${person.givenName} ${person.surname}`;

/** "has a dinner reservation at 18:30, Fictional Harbor Grill" for one dining-limit conflict. */
export function conflictText(reason: string, conflict: Conflict | undefined, meal: string) {
  if (reason === 'ALREADY_IN_SESSION') return `already has a seat at this ${meal}`;
  if (!conflict) return 'has a dining reservation that conflicts';
  const at = `at ${conflict.localStart}, ${conflict.restaurantName}`;
  return reason === 'OVERLAP' ? `has a reservation at that time, ${at}` : `has a ${mealWord(conflict.mealPeriod)} reservation ${at}`;
}

/** Turns an error from a reservation write into the sheet message (mock 2.4–2.6). */
export function problemFrom(error: unknown, session: DiningSession, people: Person[], me: string): Problem {
  const meal = mealWord(session.mealPeriod);
  const named = (id: string) => people.find(person => person.passengerId === id);
  if (!(error instanceof PassengerApiError)) {
    return { tone: 'fixable', lines: ['The connection failed. Nothing changed that we can confirm. Try again.'], byPerson: {} };
  }
  const body = error.body;
  if (error.code === 'NOT_ENOUGH_SEATS') {
    const left = Number(body.seatsLeft ?? 0);
    return { tone: 'fixable', lines: [left === 0 ? 'No seats are left now.' : `Only ${seatsText(left)} ${left === 1 ? 'is' : 'are'} left now.`], byPerson: {} };
  }
  if (error.code === 'DINING_LIMIT') {
    const entries = (body.attendees as { passengerId: string; reason: string; conflict?: Conflict }[] | undefined) ?? [];
    const byPerson: Record<string, string> = {};
    const lines = entries.map(entry => {
      const person = named(entry.passengerId);
      const text = conflictText(entry.reason, entry.conflict, meal);
      byPerson[entry.passengerId] = text.charAt(0).toUpperCase() + text.slice(1);
      if (!person) return `One person ${text}.`;
      const who = person.passengerId === me ? 'You' : person.givenName;
      const verb = person.passengerId === me ? text.replace(/^has /u, 'have ').replace(/^already has /u, 'already have ') : text;
      return people.length > 1 ? `${who} ${verb}. Clear ${person.passengerId === me ? 'yourself' : person.givenName} to reserve for the others.` : `${who} ${verb}.`;
    });
    return { tone: 'fixable', lines, byPerson };
  }
  if (error.code === 'BOOKING_NOT_OPEN') {
    const closes = typeof body.bookingClosesLocal === 'string' ? body.bookingClosesLocal : null;
    const line = body.availability === 'NOT_YET_OPEN' ? `Booking for this ${meal} is not open yet.`
      : closes ? `Booking for this ${meal} closed at ${localMoment(closes, session.sessionDate)}.` : `This ${meal} takes walk-ins only.`;
    return { tone: 'final', lines: [line], byPerson: {} };
  }
  if (error.code === 'ATTENDEE_NOT_ELIGIBLE') {
    const entries = (body.attendees as { passengerId: string }[] | undefined) ?? [];
    const names = entries.map(entry => named(entry.passengerId)).filter(Boolean).map(person => fullName(person!));
    return { tone: 'final', lines: [names.length ? `${names.join(' and ')} can no longer be reserved for.` : 'A person can no longer be reserved for.'], byPerson: {} };
  }
  if (error.code === 'SESSION_NOT_FOUND') return { tone: 'final', lines: [`This ${meal} is no longer available.`], byPerson: {} };
  return { tone: 'fixable', lines: [error.message || unavailable], byPerson: {} };
}

type SheetProps = {
  title: string; session: DiningSession; people: Choice[]; me: string; hint?: string;
  submitLabel: (count: number) => string; pendingLabel: string;
  /** People checked when the sheet opens. The default is the viewer. */
  initial?: string[];
  send: (attendeeIds: string[], mutationId: string) => Promise<Reservation | null>;
  onDone: (result: Reservation | null) => void; onClose: () => void; onBackToDining?: () => void;
  result: (reservation: Reservation) => ReactNode;
};

/** Bottom sheet that picks people and sends one write (mock 2.1–2.6, 5.1). */
export function PeopleSheet({ title, session, people, me, hint, submitLabel, pendingLabel, initial, send, onDone, onClose, onBackToDining, result }: SheetProps) {
  const [selected, setSelected] = useState<string[]>(() => initial
    ?? people.filter(person => !person.locked && !person.unavailable && person.viewer).map(person => person.passengerId));
  const [pending, setPending] = useState(false);
  const [problem, setProblem] = useState<Problem | null>(null);
  const [left, setLeft] = useState(session.seatsLeft);
  const [saved, setSaved] = useState<Reservation | null>(null);
  // One mutation ID per attempt. A retry after a lost response reuses it, so the server returns the saved result (R-03 Decision 9).
  const mutation = useRef<{ id: string; key: string } | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const alertRef = useRef<HTMLDivElement>(null);

  useEffect(() => { heading.current?.focus(); }, [saved]);
  useEffect(() => { if (problem) alertRef.current?.focus(); }, [problem]);
  useEffect(() => {
    const close = (event: KeyboardEvent) => { if (event.key === 'Escape' && !pending) onClose(); };
    window.addEventListener('keydown', close);
    return () => window.removeEventListener('keydown', close);
  }, [onClose, pending]);

  const count = selected.length;
  async function submit() {
    if (pending || count === 0) return;
    const key = JSON.stringify([...selected].sort());
    if (!mutation.current || mutation.current.key !== key) mutation.current = { id: crypto.randomUUID(), key };
    setPending(true);
    setProblem(null);
    try {
      const reservation = await send(selected, mutation.current.id);
      mutation.current = null;
      if (reservation) { setSaved(reservation); setLeft(reservation.session.seatsLeft); }
      else onDone(null);
    } catch (error) {
      if (error instanceof PassengerApiError && error.status === 401) { onDone(null); return; }
      // A definite answer from the server ends the attempt. A lost response keeps the ID for the retry.
      if (error instanceof PassengerApiError) mutation.current = null;
      const next = problemFrom(error, session, people, me);
      if (error instanceof PassengerApiError && error.code === 'NOT_ENOUGH_SEATS') setLeft(Number(error.body.seatsLeft ?? 0));
      setProblem(next);
    } finally {
      setPending(false);
    }
  }

  const when = `${session.restaurantName} · ${dayName(session.sessionDate)}, ${session.localStart}–${session.localEnd}`;
  return <div className="overlay">
    <div className="scrim" aria-hidden="true" onClick={() => { if (!pending) onClose(); }} />
    <div className="sheet" role="dialog" aria-modal="true" aria-labelledby="sheet-title">
      <div className="grip" aria-hidden="true" />
      {saved ? <>
        {result(saved)}
        <div className="btns"><button type="button" onClick={() => onDone(saved)}>Done</button></div>
      </> : <>
        <h2 id="sheet-title" ref={heading} tabIndex={-1}>{title}</h2>
        <p className="when">{when}</p>
        {problem && <div ref={alertRef} tabIndex={-1} role="alert" className="alert">
          <Icon name="alert" /><strong>Nothing was {title.startsWith('Add') ? 'added' : 'reserved'}.</strong>
          {problem.lines.map(line => <p key={line}>{line}</p>)}
        </div>}
        {problem?.tone === 'final' ? <div className="btns">
          <button type="button" onClick={() => (onBackToDining ?? onClose)()}>Back to dining</button>
        </div> : <>
          <fieldset disabled={pending}>
            <legend>{title.startsWith('Add') ? 'Who else is coming?' : 'Who is coming?'}</legend>
            {hint && <p className="hint">{hint}</p>}
            {people.map(person => {
              const checked = person.locked || selected.includes(person.passengerId);
              const reason = problem?.byPerson[person.passengerId] ?? person.unavailable;
              const notes = [person.viewer ? 'You' : null, person.minor ? 'Minor' : null, person.onboard === false ? 'Ashore now' : null,
                person.locked ? 'On this reservation' : null].filter(Boolean).join(' · ');
              const id = `who-${person.passengerId}`;
              return <label key={person.passengerId} htmlFor={id} className={`check${reason ? ' bad' : ''}${person.locked || person.unavailable ? ' off' : ''}`}>
                <input id={id} type="checkbox" checked={checked} disabled={person.locked || Boolean(person.unavailable)}
                  aria-describedby={reason ? `${id}-why` : undefined}
                  onChange={event => setSelected(current => event.target.checked
                    ? [...current, person.passengerId] : current.filter(entry => entry !== person.passengerId))} />
                <span className="who"><span>{fullName(person)}</span>
                  {(notes || reason) && <small>{notes}{notes && reason ? ' · ' : ''}{reason && <span className="err" id={`${id}-why`}>{reason}</span>}</small>}</span>
              </label>;
            })}
          </fieldset>
          <div className={`total${count > left ? ' bad' : ''}`}>
            <span>{seatsText(count)} · {left} left</span><b>{session.priceType === 'PAID' ? 'Paid' : 'Complimentary'}</b>
          </div>
          <div className="btns">
            <button type="button" disabled={pending || count === 0} onClick={() => void submit()}>{pending ? pendingLabel : submitLabel(count)}</button>
            <button type="button" className="secondary" disabled={pending} onClick={onClose}>Close</button>
          </div>
        </>}
      </>}
    </div>
  </div>;
}

/** The reservation result (mock 2.2). */
export function ReservedResult({ reservation, me, onPlans }: { reservation: Reservation; me: string; onPlans?: () => void }) {
  const session = reservation.session;
  const seats = reservation.attendees;
  const mine = seats.some(person => person.passengerId === me);
  return <div className="done">
    <span className="okmark" aria-hidden="true"><Icon name="check" /></span>
    <h2 id="sheet-title" tabIndex={-1}>{mine && seats.length === 1 ? 'You have a seat' : `${seatsText(seats.length)} reserved`}</h2>
    <p className="muted">{session.mealPeriod.charAt(0) + session.mealPeriod.slice(1).toLowerCase()} at {session.restaurantName}</p>
    <dl className="facts tight">
      <div><dt>When</dt><dd>{dayName(session.sessionDate)}, {session.localStart}–{session.localEnd}</dd></div>
      <div><dt>Seats</dt><dd>{seats.map(person => person.passengerId === me ? `${fullName(person)} (you)` : fullName(person)).join(', ')}</dd></div>
      {(seats.length > 1 || !mine) && <div><dt>Manager</dt><dd>{nameOf(reservation.manager, me) === 'You' ? 'You' : fullName(reservation.manager)}</dd></div>}
    </dl>
    {onPlans && <button type="button" className="secondary" onClick={onPlans}>See in My plans</button>}
  </div>;
}
