import { useEffect, useState } from 'react';
import type { RefObject } from 'react';
import { Icon } from './icons';
import { PassengerApiError, passengerApi } from './passengerApi';
import type { DiningSession, DiningWindow } from './passengerApi';
import { admissionName, dayButton, dayName, localDateTime, localMoment, mealName, seatsText, usedShare } from './diningFormat';

type Props = { heading: RefObject<HTMLHeadingElement | null>; onSignedOut: () => void };

/** Groups sessions by restaurant, in the server order. */
function byRestaurant(items: DiningSession[]) {
  const groups: { id: string; name: string; priceType: string; sessions: DiningSession[] }[] = [];
  for (const item of items) {
    let group = groups.find(entry => entry.id === item.restaurantId);
    if (!group) { group = { id: item.restaurantId, name: item.restaurantName, priceType: item.priceType, sessions: [] }; groups.push(group); }
    group.sessions.push(item);
  }
  return groups;
}

export function DiningPage({ heading, onSignedOut }: Props) {
  const [data, setData] = useState<DiningWindow | null>(null);
  const [failed, setFailed] = useState(false);
  const [selected, setSelected] = useState('');
  const [attempt, setAttempt] = useState(0);

  // Loads the window on open and after "Try again". State changes only in the request callbacks.
  useEffect(() => {
    let active = true;
    passengerApi<DiningWindow>('/dining/sessions').then(body => {
      if (!active || !body) return;
      setFailed(false);
      setData(body);
      setSelected(current => body.dates.includes(current) ? current : body.dates[0] ?? '');
    }, (error: unknown) => {
      if (!active) return;
      if (error instanceof PassengerApiError && error.status === 401) onSignedOut();
      else { setData(null); setFailed(true); }
    });
    return () => { active = false; };
  }, [attempt, onSignedOut]);

  const sessions = data?.items.filter(item => item.sessionDate === selected) ?? [];
  return <main className="page">
    <h1 ref={heading} tabIndex={-1} className="sr-only">Dining</h1>
    {data && data.dates.length > 1 && <div className={`days${data.dates.length === 2 ? ' two' : ''}`} role="group" aria-label="Day">
      {data.dates.map(date => {
        const label = dayButton(date, data.today);
        return <button key={date} type="button" aria-pressed={date === selected}
          aria-label={date === data.today ? `Today, ${dayName(date)}` : dayName(date)} onClick={() => setSelected(date)}>
          <span className="wd">{label.top}</span><span className="dn">{label.main}</span></button>;
      })}
    </div>}
    {failed ? <section className="card empty">
      <h2>Dining could not load</h2>
      <p role="alert">Check your connection to the ship network.</p>
      <button type="button" className="secondary compact" onClick={() => { setFailed(false); setAttempt(value => value + 1); }}>Try again</button>
    </section>
      : !data ? <section className="card"><p role="status" className="loading">Loading dining…</p></section>
        : sessions.length === 0 ? <section className="card empty">
          <h2>No dining on {dayName(selected)}</h2>
          <p>Restaurants have not scheduled any sessions for this day yet.</p>
        </section>
          : byRestaurant(sessions).map(group => <section key={group.id} className="card venue" aria-labelledby={`venue-${group.id}`}>
            <div className="vhead"><h2 id={`venue-${group.id}`}>{group.name}</h2>
              <span className="price-tag">{group.priceType === 'PAID' ? 'Paid' : 'Complimentary'}</span></div>
            {group.sessions.map(session => <SessionRow key={session.id} session={session} />)}
          </section>)}
  </main>;
}

function SessionRow({ session }: { session: DiningSession }) {
  const state = session.availability;
  const closedLabel = session.admissionType === 'RESERVATION_AND_WALK_IN' ? 'Walk-in only now' : 'Booking closed';
  const showsClose = state !== 'WALK_IN_ONLY' && state !== 'NOT_YET_OPEN' && session.bookingClosesLocal;
  const showsSeats = state === 'OPEN' || state === 'FULL';
  return <div className={`sess${state === 'FULL' || state === 'CLOSED' ? ' past' : ''}`}>
    <span className="st"><span className="meal">{mealName(session.mealPeriod)}</span>
      <span className="tm">{session.localStart}–{session.localEnd}</span></span>
    {state === 'OPEN' ? <span className="pill sched">Booking open</span>
      : state === 'FULL' ? <span className="pill full">Full</span>
        : state === 'CLOSED' ? <span className="pill full">{closedLabel}</span>
          : state === 'NOT_YET_OPEN' && session.bookingOpensLocal ? <span className="state">Opens<br />{localDateTime(session.bookingOpensLocal)}</span>
            : <span />}
    <span className="close-at">
      <span className="ln"><Icon name="door" />{admissionName(session.admissionType)}</span>
      {showsClose && <span className="ln"><Icon name="clock" />Booking closes <b>{localMoment(session.bookingClosesLocal!, session.sessionDate)}</b></span>}
    </span>
    {showsSeats && <div className="meter">
      <span className={`track${session.seatsLeft === 0 ? ' done' : ''}`} aria-hidden="true"><i style={{ width: `${usedShare(session)}%` }} /></span>
      <span className="left">{seatsText(session.seatsLeft)} left</span>
    </div>}
  </div>;
}
