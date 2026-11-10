import { useEffect, useRef, useState } from 'react';
import { staffApi, StaffApiError } from './staffApi';
import { formatDay, mealLabel } from './diningModel';
import type { Restaurant, Session } from './diningModel';
import { isDenied, restaurantHash } from './diningShared';
import type { DiningRoute } from './diningShared';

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
    <h1 ref={title} tabIndex={-1}>{heading}</h1>
    {state === 'loading' && <><p role="status" className="sr-only">Loading reservations…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /></div></>}
    {state === 'missing' && <p>This session does not exist. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'no-access' && <p>You need a restaurant role with reservation access at this restaurant. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'failed' && <p role="alert">The reservations could not load. Try again later.</p>}
    {state === 'ready' && result && session && <>
      <p className="page-intro">{formatDay(session.sessionDate)} · Read only. Passengers change their own reservations.</p>
      <dl className="fact-list"><div><dt>Reserved places</dt><dd>{result.activePlaces}</dd></div>
        <div><dt>Seats left</dt><dd>{result.seatsLeft} of {session.seats}</dd></div></dl>
      {result.items.length === 0 ? <p className="empty-state">No reservations for this session.</p>
        : <div className="table-wrap"><table className="session-table" aria-label="Reservations">
          <thead><tr><th scope="col">Manager</th><th scope="col">Attendees</th><th scope="col">Seats</th><th scope="col">Created by</th></tr></thead>
          <tbody>{result.items.map(item => <tr key={item.id}>
            <th scope="row">{nameOf(item.manager)}</th>
            <td>{item.attendees.map(person => person.minor ? `${nameOf(person)} (minor)` : nameOf(person)).join(', ')}</td>
            <td className="cap"><span className="cap-num">{item.seats}</span></td>
            <td>{nameOf(item.createdBy)}</td>
          </tr>)}</tbody>
        </table></div>}
    </>}
  </section>;
}
