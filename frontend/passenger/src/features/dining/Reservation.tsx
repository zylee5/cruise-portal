import { useEffect, useState } from 'react';
import type { ReactNode, RefObject } from 'react';
import { Icon } from '../../shared/icons';
import { PassengerApiError, passengerApi } from '../../shared/passengerApi';
import type { Person, Reservation } from '../../shared/passengerApi';
import { dayName, mealName } from './diningFormat';
import { initials } from '../../shared/voyageFormat';

type Props = {
  id: string; heading: RefObject<HTMLHeadingElement | null>; onSignedOut: () => void; backHref: string;
  /** R-05 and R-06 add the actions. They get the loaded reservation and a setter for a changed one. */
  actions?: (reservation: Reservation, update: Update) => ReactNode;
  /** R-06: the deadline lines, and the Remove or Leave button of each person row. */
  deadlines?: (reservation: Reservation) => ReactNode;
  rowAction?: (reservation: Reservation, person: Person, update: Update) => ReactNode;
};

export type Update = (next: Reservation | null, notice?: string) => void;

const fullName = (person: Person) => `${person.givenName} ${person.surname}`;

/** True when the session has ended. An active reservation then shows "Ended", as in My plans (R-07 Decision 1). */
export const sessionEnded = (reservation: Reservation, now = Date.now()) => now >= Date.parse(reservation.session.endsAt);

export function ReservationPage({ id, heading, onSignedOut, backHref, actions, deadlines, rowAction }: Props) {
  const [reservation, setReservation] = useState<Reservation | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'failed' | 'missing'>('loading');
  const [attempt, setAttempt] = useState(0);
  const [notice, setNotice] = useState('');

  useEffect(() => {
    let active = true;
    passengerApi<Reservation>(`/dining/reservations/${encodeURIComponent(id)}`).then(body => {
      if (!active) return;
      setReservation(body);
      setState(body ? 'ready' : 'missing');
    }, (error: unknown) => {
      if (!active) return;
      if (error instanceof PassengerApiError && error.status === 401) onSignedOut();
      else setState(error instanceof PassengerApiError && error.status === 404 ? 'missing' : 'failed');
    });
    return () => { active = false; };
  }, [id, attempt, onSignedOut]);

  const back = <a className="iconbtn" href={backHref} aria-label="Back"><Icon name="back" /></a>;
  if (state !== 'ready' || !reservation) {
    return <main className="page">
      <div className="back">{back}<h1 ref={heading} tabIndex={-1}>Reservation</h1></div>
      {state === 'loading' ? <section className="card"><p role="status" className="loading">Loading the reservation…</p></section>
        : state === 'missing' ? <section className="card empty"><h2>This reservation is not available</h2>
          <p>It may have changed. Your current plans are in Dining.</p></section>
          : <section className="card empty"><h2>The reservation could not load</h2>
            <p role="alert">Check your connection to the ship network.</p>
            <button type="button" className="secondary compact" onClick={() => { setState('loading'); setAttempt(value => value + 1); }}>Try again</button>
          </section>}
    </main>;
  }

  const session = reservation.session;
  const me = reservation.viewer.passengerId;
  const update: Update = (next, text) => { setNotice(text ?? ''); if (next) setReservation(next); else setState('missing'); };
  const managerAttends = reservation.attendees.some(person => person.passengerId === reservation.manager.passengerId);
  const others = reservation.attendees.filter(person => person.passengerId !== reservation.manager.passengerId);
  const managerRow = managerAttends ? reservation.attendees.find(person => person.passengerId === reservation.manager.passengerId)! : null;
  const row = (person: Person & { minor?: boolean; status?: string; releasedAt?: string | null; entered?: boolean }, manager: boolean, attends: boolean) => <li key={person.passengerId}>
    <span className={`avatar sm${person.passengerId === me ? '' : ' alt'}`} aria-hidden="true">{initials(person.givenName, person.surname)}</span>
    <span className="who"><span className="nm">{fullName(person)}
      {manager && <span className="role-tag">Manager</span>}</span>
      <small>{[person.passengerId === me ? 'You' : null, person.minor ? 'Minor' : null, attends ? null : 'Not attending'].filter(Boolean).join(' · ')}</small>
      {person.status === 'RELEASED' && <small>Place released{person.releasedAt ? ` at ${person.releasedAt}` : ''}</small>}
      {person.entered && <small>Checked in</small>}</span>
    {attends && person.status !== 'RELEASED' && rowAction?.(reservation, person, update)}
  </li>;
  const cancelled = reservation.status === 'CANCELLED';
  const ended = !cancelled && sessionEnded(reservation);
  return <main className="page">
    <div className="back">{back}<h1 ref={heading} tabIndex={-1}>Reservation</h1></div>
    <section className="card res" aria-labelledby="res-title">
      <div className="head"><div><h2 id="res-title">{session.restaurantName}</h2>
        <p className="when">{mealName(session.mealPeriod)} · {dayName(session.sessionDate)}, {session.localStart}–{session.localEnd}</p></div>
        <span className={`pill ${cancelled ? 'void' : ended ? 'full' : 'active'}`}>{cancelled ? 'Cancelled' : ended ? 'Ended' : 'Reserved'}</span></div>
      {notice && <p className="note" role="status"><Icon name="check" />{notice}</p>}
      {deadlines?.(reservation)}
      <ul className="people" aria-label="People">
        {managerRow ? row(managerRow, true, true) : row(reservation.manager, true, false)}
        {others.map(person => row(person, false, true))}
      </ul>
      <p className="roles">Created by {reservation.createdBy.passengerId === me ? 'you' : <b>{fullName(reservation.createdBy)}</b>}</p>
      {actions?.(reservation, update)}
    </section>
  </main>;
}
