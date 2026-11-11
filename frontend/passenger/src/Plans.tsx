import { useEffect, useState } from 'react';
import type { RefObject } from 'react';
import { Icon } from './icons';
import { PassengerApiError, passengerApi } from './passengerApi';
import type { Person } from './passengerApi';
import { dayName, mealName, nameList, seatsText } from './diningFormat';
import { initials } from './voyageFormat';

export type ItineraryItem = {
  reservationId: string; sessionDate: string; mealPeriod: string; localStart: string; localEnd: string; startsAt: string; endsAt: string;
  restaurantName: string; ended: boolean; attendees: Person[]; manager: Person; viewerManages: boolean;
};
export type ManagedItem = {
  reservationId: string; sessionDate: string; mealPeriod: string; localStart: string; localEnd: string; restaurantName: string;
  attendees: Person[]; viewerAttends: boolean;
};
type Itinerary = { today: string; viewer: { passengerId: string; adult: boolean }; items: ItineraryItem[] };

type Props = {
  tab: 'itinerary' | 'managed'; heading: RefObject<HTMLHeadingElement | null>; onSignedOut: () => void;
  voyage: { startDate: string; endDate: string } | null; flash?: string;
};

/** "Day 2 of 5" for a voyage date. */
function voyageDay(date: string, voyage: { startDate: string; endDate: string } | null) {
  if (!voyage) return '';
  const day = (iso: string) => Date.UTC(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)) - 1, Number(iso.slice(8, 10))) / 86_400_000;
  return `Day ${day(date) - day(voyage.startDate) + 1} of ${day(voyage.endDate) - day(voyage.startDate) + 1}`;
}

/** "You, Faye and Gus · Ada manages" (R-07 Decision 1). */
export function itineraryMeta(item: ItineraryItem, me: string) {
  const names = item.attendees.map(person => person.passengerId === me ? 'You' : person.givenName);
  const ordered = names.includes('You') ? ['You', ...names.filter(name => name !== 'You')] : names;
  const parts = [item.restaurantName, nameList(ordered)];
  if (!item.viewerManages) parts.push(`${item.manager.givenName} manages`);
  else if (item.attendees.length > 1) parts.push('You manage');
  return parts.join(' · ');
}

export function managedLine(item: ManagedItem, me: string) {
  const others = item.attendees.filter(person => person.passengerId !== me).map(person => person.givenName);
  return item.viewerAttends ? (others.length ? `${nameList(['You', ...others])}` : 'You') : `You manage seats for ${nameList(others)}`;
}

/** My plans: Itinerary and Managed (mock 3.1, 3.2, 3.5, 3.6). */
export function PlansPage({ tab, heading, onSignedOut, voyage, flash }: Props) {
  const [itinerary, setItinerary] = useState<Itinerary | null>(null);
  const [managed, setManaged] = useState<ManagedItem[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    Promise.all([passengerApi<Itinerary>('/me/itinerary'), passengerApi<{ items: ManagedItem[] }>('/me/managed-reservations')]).then(([plan, list]) => {
      if (!active) return;
      setFailed(false);
      setItinerary(plan);
      setManaged(list?.items ?? []);
    }, (error: unknown) => {
      if (!active) return;
      if (error instanceof PassengerApiError && error.status === 401) onSignedOut();
      else setFailed(true);
    });
    return () => { active = false; };
  }, [attempt, onSignedOut]);

  const me = itinerary?.viewer.passengerId ?? null;
  const adult = itinerary?.viewer.adult ?? false;
  const showManaged = adult && tab === 'managed';
  const title = showManaged ? 'Reservations you manage' : 'My itinerary';
  return <>
    <nav className="subtabs" aria-label="My plans">
      <a href="#/plans" aria-current={showManaged ? undefined : 'page'}>Itinerary</a>
      {adult && <a href="#/plans/managed" aria-current={showManaged ? 'page' : undefined}>Managed{managed && <span className="n">{managed.length}</span>}</a>}
    </nav>
    <main className="page">
      <h1 ref={heading} tabIndex={-1} className="sr-only">{title}</h1>
      {flash && <p className="note" role="status"><Icon name="check" />{flash}</p>}
      {failed ? <section className="card empty"><h2>{showManaged ? 'Managed reservations' : 'My itinerary'} could not load</h2>
        <p role="alert">Check your connection to the ship network.</p>
        <button type="button" className="secondary compact" onClick={() => { setFailed(false); setAttempt(value => value + 1); }}>Try again</button></section>
        : !itinerary || !managed || !me ? <section className="card"><p role="status" className="loading">Loading your plans…</p></section>
          : showManaged ? <Managed items={managed} me={me} /> : <ItineraryList itinerary={itinerary} me={me} voyage={voyage} />}
    </main>
  </>;
}

function ItineraryList({ itinerary, me, voyage }: { itinerary: Itinerary; me: string; voyage: Props['voyage'] }) {
  if (itinerary.items.length === 0) {
    return <section className="card empty"><h2>No plans yet</h2><p>Reserve dining from What's on.</p>
      <a className="button secondary" href="#/dining">Go to What's on</a></section>;
  }
  const upcoming = itinerary.items.filter(item => !item.ended).sort((a, b) => a.startsAt.localeCompare(b.startsAt));
  const past = itinerary.items.filter(item => item.ended).sort((a, b) => b.startsAt.localeCompare(a.startsAt));
  const byDate = (items: ItineraryItem[]) => items.reduce<[string, ItineraryItem[]][]>((groups, item) => {
    const last = groups[groups.length - 1];
    if (last && last[0] === item.sessionDate) last[1].push(item); else groups.push([item.sessionDate, [item]]);
    return groups;
  }, []);
  const day = (date: string, items: ItineraryItem[], ended: boolean) => <section key={`${ended}-${date}`} className="stack" aria-label={dayName(date)}>
    <div className="dayhead"><h2>{date === itinerary.today ? `Today, ${dayName(date)}` : dayName(date)}</h2><span>{voyageDay(date, voyage)}</span></div>
    {(ended ? [...items].sort((a, b) => a.startsAt.localeCompare(b.startsAt)) : items).map(item => <a key={item.reservationId}
      className={`stub${ended ? ' past' : ''}`} href={`#/reservations/${item.reservationId}`}>
      <span className="when"><span className="t">{item.localStart}</span><span className="t-end">to {item.localEnd}</span></span>
      <span className="what"><span className="title">{mealName(item.mealPeriod)}</span>
        <span className="meta">{itineraryMeta(item, me)}</span>
        <span className="tail"><span className={`pill ${ended ? 'full' : 'active'}`}>{ended ? 'Ended' : 'Reserved'}</span></span></span>
    </a>)}
  </section>;
  return <>
    {byDate(upcoming).map(([date, items]) => day(date, items, false))}
    {/* The divider separates Past from upcoming items. With no upcoming item, Past starts the page without it. */}
    {past.length > 0 && <h2 className={`pasthead${upcoming.length === 0 ? ' first' : ''}`}>Past</h2>}
    {byDate(past).map(([date, items]) => day(date, items, true))}
  </>;
}

function Managed({ items, me }: { items: ManagedItem[]; me: string }) {
  if (items.length === 0) return <section className="card empty"><h2>You don't manage any reservations.</h2>
    <p>Reservations that you make for your booking group show here.</p></section>;
  return <div className="stack">{items.map(item => <a key={item.reservationId} className="card resrow" href={`#/reservations/${item.reservationId}`}>
    <h2>{mealName(item.mealPeriod)}, {item.restaurantName}</h2>
    <span className="line">{dayName(item.sessionDate)}, {item.localStart}–{item.localEnd} · {seatsText(item.attendees.length)}</span>
    <span className="faces">{item.attendees.map(person => <span key={person.passengerId} aria-hidden="true"
      className={`avatar sm${person.passengerId === me ? '' : ' alt'}`}>{initials(person.givenName, person.surname)}</span>)}
      <span>{managedLine(item, me)}</span></span>
    <Icon name="chev" />
  </a>)}</div>;
}
