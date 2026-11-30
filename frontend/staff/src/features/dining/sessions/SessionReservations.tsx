import { useEffect, useRef, useState } from 'react';
import { staffApi, StaffApiError } from '../../../shared/staffApi';
import { admissionLabel, formatDay, mealLabel, sessionStatus, statusLabel } from '../diningModel';
import type { Restaurant, Session } from '../diningModel';
import { isDenied, LockIcon, restaurantHash } from '../diningShared';
import type { DiningRoute } from '../diningShared';
import { LoadError } from '../../../shared/LoadError';

type Name = { givenName: string; surname: string };
type Attendee = Name & { minor: boolean };
export type StaffReservation = { id: string; createdBy: Name; manager: Name; attendees: Attendee[]; seats: number };
type Result = { session: Session; activePlaces: number; seatsLeft: number; items: StaffReservation[] };

const nameOf = (person: Name) => `${person.givenName} ${person.surname}`;

/** Read-only reservations of one dining session (R-07 Decision 4). */
export function SessionReservations({ route, listName, onAuthenticationRequired }: {
  route: Extract<DiningRoute, { view: 'reservations' }>; listName: string; onAuthenticationRequired: () => void;
}) {
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [result, setResult] = useState<Result | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'no-access' | 'failed'>('loading');
  const title = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    let active = true;
    Promise.all([staffApi('/dining/restaurants'), staffApi(`/dining/sessions/${route.sessionId}/reservations`)]).then(([list, body]) => {
      if (!active) return;
      setRestaurant((list.items as Restaurant[]).find(item => item.id === route.restaurantId) ?? null);
      setResult(body as Result);
      setState('ready');
    }, (error: unknown) => {
      if (!active) return;
      if (error instanceof StaffApiError && error.status === 401) { onAuthenticationRequired(); return; }
      setState(isDenied(error) ? 'no-access' : error instanceof StaffApiError && error.status === 404 ? 'missing' : 'failed');
    }).finally(() => { if (active) title.current?.focus(); });
    return () => { active = false; };
  }, [route.restaurantId, route.sessionId, onAuthenticationRequired]);

  const session = result?.session;
  const back = restaurantHash(route.restaurantId, route.voyageId, session?.sessionDate);
  const heading = session ? `${mealLabel(session.mealPeriod)}, ${session.localStart}–${session.localEnd}` : 'Reservations';
  return <section aria-busy={state === 'loading'} className="account-workspace">
    <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/restaurants">{listName}</a></li>
      {restaurant && <li><a href={back}>{restaurant.name}</a></li>}
      <li><span aria-current="page">Reservations</span></li>
    </ol></nav>
    <div className="venue-head"><div>
      <h1 ref={title} tabIndex={-1}>{heading}</h1>
      {session && <p className="venue-sub">{formatDay(session.sessionDate)}</p>}
    </div></div>
    {state === 'loading' && <><p role="status" className="sr-only">Loading reservations…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /></div></>}
    {state === 'missing' && <p>This session does not exist. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'no-access' && <p>You don’t have access to reservations at this restaurant. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'failed' && <LoadError>The reservations could not load. Try again later.</LoadError>}
    {state === 'ready' && result && session && <>
      <p className="readonly-note"><LockIcon /><span>Read only. </span><span>Passengers change their own reservations. You can’t change them here.</span></p>
      <ReservationCard result={result} session={session} />
    </>}
  </section>;
}

function ReservationCard({ result, session }: { result: Result; session: Session }) {
  const status = sessionStatus(session);
  const taken = Math.min(session.seats, Math.max(0, session.seats - result.seatsLeft));
  const fill = session.seats > 0 ? `${(taken / session.seats) * 100}%` : '0%';
  return <section className="reservation-card" aria-label="Reservations">
    <div className="capacity-bar">
      <div className="capacity-tags"><span className={`status-chip status-${status}`}>{statusLabel[status]}</span>
        <span className="capacity-admission">{admissionLabel(session.admissionType)}</span></div>
      <div className="capacity">
        <p className="capacity-text"><strong>{result.activePlaces}</strong> reserved · <strong>{result.seatsLeft} of {session.seats}</strong> seats left</p>
        <div className={status === 'ended' ? 'meter is-past' : 'meter'} aria-hidden="true"><span style={{ width: fill }} /></div>
      </div>
    </div>
    {result.items.length === 0 ? <p className="reservation-empty">No reservations for this session.</p>
      : <div className="table-scroll"><table className="reservation-table">
        <colgroup><col className="col-attendees" /><col className="col-seats" /><col /></colgroup>
        <thead><tr><th scope="col">Attendees</th><th scope="col" className="num">Seats</th><th scope="col">Manager</th></tr></thead>
        <tbody>{result.items.map(item => <tr key={item.id}>
          <td className="attendees"><ul className="attendee-list">{item.attendees.map((person, index) => <li key={index}>{nameOf(person)}
            {person.minor && <span className="minor-tag">Minor</span>}</li>)}</ul></td>
          <td className="cap num"><span className="cap-num">{item.seats}</span><span className="cap-unit"> {item.seats === 1 ? 'seat' : 'seats'}</span></td>
          <th scope="row" className="manager"><span className="cell-label">Manager </span>{nameOf(item.manager)}
            {nameOf(item.createdBy) !== nameOf(item.manager) && <span className="row-meta">Created by {nameOf(item.createdBy)}</span>}</th>
        </tr>)}</tbody>
      </table></div>}
  </section>;
}
