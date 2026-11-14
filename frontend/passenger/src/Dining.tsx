import { useEffect, useState } from 'react';
import type { RefObject } from 'react';
import { Icon } from './icons';
import { PassengerApiError, passengerApi } from './passengerApi';
import type { DiningSession, DiningWindow, GroupMember, Reservation } from './passengerApi';
import { admissionName, dayButton, dayName, localDateTime, localMoment, mealName, mealWord, nameList, seatsText, usedShare } from './diningFormat';
import { PeopleSheet, ReservedResult } from './Reserve';
import type { Choice } from './Reserve';

type Props = {
  heading: RefObject<HTMLHeadingElement | null>; onSignedOut: () => void;
  /** The signed-in passenger's name, from the voyage summary. */
  me: { givenName: string; surname: string } | null;
  /** R-07 sets it: "See in My plans" in the reservation result. */
  /** Opens My plans on the tab that holds the new reservation (R-07 Amendment 2). */
  onPlans?: (tab: 'itinerary' | 'managed') => void;
  /** A message from the previous page (R-05, R-06). */
  flash?: string;
};

/** The line under the times for the viewer's own reservation (R-03 §3 Frontend). */
export function mineLine(mine: NonNullable<DiningSession['mine']>) {
  if (!mine.manager) return `You have a seat. ${mine.managerGivenName} manages it.`;
  if (!mine.attending) return `You manage seats for ${nameList(mine.attendeeNames)}.`;
  return mine.attendeeNames.length === 0 ? 'You have a seat.' : `${nameList(['You', ...mine.attendeeNames])} have seats.`;
}

/** The info line for the viewer's own dining-limit conflict (mock 1.1, 1.2). */
export function conflictLine(session: DiningSession, today: string) {
  const conflict = session.ownConflict;
  if (!conflict) return null;
  if (conflict.reason === 'OVERLAP') return `You already have a reservation at ${conflict.localStart}, ${conflict.restaurantName}.`;
  return `You already have a ${mealWord(conflict.mealPeriod)} reservation${session.sessionDate === today ? ' today,' : ''} at ${conflict.localStart}.`;
}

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

/** The selected day stays in this browser tab, so a refresh or a return from a reservation keeps it. Storage can fail, so each access is guarded. */
const dayKey = 'cruise-portal.dining.day';
const storedDay = () => { try { return window.sessionStorage.getItem(dayKey) ?? ''; } catch { return ''; } };
const storeDay = (date: string) => { try { window.sessionStorage.setItem(dayKey, date); } catch { /* The day still works for this page. */ } };

export function DiningPage({ heading, onSignedOut, me, onPlans, flash }: Props) {
  const [data, setData] = useState<DiningWindow | null>(null);
  const [failed, setFailed] = useState(false);
  const [selected, setSelected] = useState(storedDay);
  const [attempt, setAttempt] = useState(0);
  const [reserving, setReserving] = useState<DiningSession | null>(null);
  // R-04: the people the viewer can choose. Loaded when the viewer first opens Reserve. 'failed' falls back to the viewer only.
  const [group, setGroup] = useState<GroupMember[] | 'failed' | null>(null);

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
  const viewer = data?.viewer;
  const canReserve = Boolean(viewer?.adult && viewer.eligible);
  const reload = () => setAttempt(value => value + 1);
  const people = (session: DiningSession): Choice[] => {
    if (!viewer || !me) return [];
    const own = session.ownConflict ? conflictLine(session, data!.today)!.replace(/^You already have/u, 'You have') : undefined;
    const self: Choice = { passengerId: viewer.passengerId, givenName: me.givenName, surname: me.surname, minor: false, viewer: true, unavailable: own };
    if (!Array.isArray(group)) return [self];
    return group.map(member => member.passengerId === viewer.passengerId ? { ...self, ...member, unavailable: own } : member);
  };
  function openReserve(session: DiningSession) {
    setReserving(session);
    if (Array.isArray(group)) return;
    passengerApi<{ items: GroupMember[] }>('/dining/group').then(body => setGroup(body?.items ?? 'failed'), (error: unknown) => {
      if (error instanceof PassengerApiError && error.status === 401) onSignedOut();
      else setGroup('failed');
    });
  }
  return <main className="page">
    <h1 ref={heading} tabIndex={-1} className="sr-only">Dining</h1>
    {data && data.dates.length > 1 && <div className={`days${data.dates.length === 2 ? ' two' : ''}`} role="group" aria-label="Day">
      {data.dates.map(date => {
        const label = dayButton(date, data.today);
        return <button key={date} type="button" aria-pressed={date === selected}
          aria-label={date === data.today ? `Today, ${dayName(date)}` : dayName(date)} onClick={() => { setSelected(date); storeDay(date); }}>
          <span className="wd">{label.top}</span><span className="dn">{label.main}</span></button>;
      })}
    </div>}
    {flash && <p className="note" role="status"><Icon name="check" />{flash}</p>}
    {viewer && !viewer.adult && <p className="note"><Icon name="info" />An adult in your booking group can reserve for you.</p>}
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
            {group.sessions.map(session => <SessionRow key={session.id} session={session} today={data.today}
              canReserve={canReserve && Boolean(me)} onReserve={() => openReserve(session)} />)}
          </section>)}
    {reserving && viewer && group === null && <div className="overlay"><div className="scrim" aria-hidden="true" />
      <p role="status" className="sr-only">Loading your booking group…</p></div>}
    {reserving && viewer && group !== null && <PeopleSheet title={`Reserve ${mealWord(reserving.mealPeriod)}`} session={reserving} people={people(reserving)}
      hint={group === 'failed' ? 'Your booking group could not load. You can reserve for yourself.' : group.length > 1 ? 'Choose from your booking group.' : undefined}
      me={viewer.passengerId} submitLabel={count => `Reserve ${seatsText(count)}`} pendingLabel="Reserving…"
      send={(attendeeIds, mutationId) => passengerApi<Reservation>('/dining/reservations', 'POST', { mutationId, sessionId: reserving.id, attendeeIds })}
      result={reservation => <ReservedResult reservation={reservation} me={viewer.passengerId} onPlans={onPlans} />}
      onDone={() => { setReserving(null); reload(); }} onClose={() => setReserving(null)}
      onBackToDining={() => { setReserving(null); reload(); }} />}
  </main>;
}

function SessionRow({ session, today, canReserve, onReserve }: { session: DiningSession; today: string; canReserve: boolean; onReserve: () => void }) {
  const state = session.availability;
  const mine = session.mine;
  const conflict = mine ? null : conflictLine(session, today);
  const closedLabel = session.admissionType === 'RESERVATION_AND_WALK_IN' ? 'Walk-in only now' : 'Booking closed';
  const showsClose = (state === 'OPEN' || state === 'FULL') && session.bookingClosesLocal;
  const showsSeats = state === 'OPEN' || state === 'FULL';
  return <div className={`sess${!mine && (state === 'FULL' || state === 'CLOSED') ? ' past' : ''}`}>
    <span className="st"><span className="meal">{mealName(session.mealPeriod)}</span>
      <span className="tm">{session.localStart}–{session.localEnd}</span></span>
    {mine ? <a className="button secondary small" href={`#/reservations/${mine.reservationId}`}>My reservation</a>
      : state === 'OPEN' ? (canReserve ? <button type="button" className="small" onClick={onReserve}
        aria-label={`Reserve ${mealWord(session.mealPeriod)}, ${session.restaurantName}, ${session.localStart}`}>Reserve</button>
        : <span className="pill sched">Booking open</span>)
      : state === 'FULL' ? <span className="pill full">Full</span>
        : state === 'CLOSED' ? <span className="pill full">{closedLabel}</span>
          : state === 'NOT_YET_OPEN' && session.bookingOpensLocal ? <span className="state">Opens<br />{localDateTime(session.bookingOpensLocal)}</span>
            : <span />}
    <span className="close-at">
      <span className="ln"><Icon name="door" />{admissionName(session.admissionType)}</span>
      {showsClose && <span className="ln"><Icon name="clock" />Booking closes <b>{localMoment(session.bookingClosesLocal!, session.sessionDate)}</b></span>}
      {conflict && <span className="ln own"><Icon name="info" />{conflict}</span>}
      {mine && <span className="ln mine">{mineLine(mine)}</span>}
      <a className="ln menu-ln" href={`#/dining/sessions/${encodeURIComponent(session.id)}/menu`}
        aria-label={`${mealName(session.mealPeriod)} menu, ${session.restaurantName}, ${session.localStart}`}><Icon name="menu" />{mealName(session.mealPeriod)} menu</a>
    </span>
    {showsSeats && <div className="meter">
      <span className={`track${session.seatsLeft === 0 ? ' is-full' : ''}`} aria-hidden="true"><i style={{ width: `${usedShare(session)}%` }} /></span>
      <span className="left">{seatsText(session.seatsLeft)} left</span>
    </div>}
  </div>;
}
