import { cleanup, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRef } from 'react';
import { PlansPage, itineraryMeta, managedLine } from './Plans';
import type { ItineraryItem, ManagedItem } from './Plans';

// Fictional people and plans for these disposable tests only.
const ada = { passengerId: 'p-ada', givenName: 'Ada', surname: 'Fictional', minor: false };
const faye = { passengerId: 'p-faye', givenName: 'Faye', surname: 'Fictional', minor: false };
const gus = { passengerId: 'p-gus', givenName: 'Gus', surname: 'Fictional', minor: true };
const item = (id: string, values: Partial<ItineraryItem>): ItineraryItem => ({
  reservationId: id, sessionDate: '2026-11-08', mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45',
  startsAt: '2026-11-08T12:00:00Z', endsAt: '2026-11-08T13:45:00Z', restaurantName: 'Fictional Coral Dining', ended: false,
  attendees: [ada], manager: ada, viewerManages: true, ...values,
});
const itinerary = (items: ItineraryItem[], adult = true, viewer = 'p-ada') => ({ status: 200, body: { today: '2026-11-08', viewer: { passengerId: viewer, adult }, items } });
const managed = (items: ManagedItem[]) => ({ status: 200, body: { items } });

function server(plan: { status: number; body: unknown } | Error, list: { status: number; body: unknown }) {
  vi.stubGlobal('fetch', vi.fn(async (url: string) => {
    const reply = url.endsWith('/me/itinerary') ? plan : list;
    if (reply instanceof Error) throw reply;
    return { ok: reply.status < 300, status: reply.status, json: async () => reply.body } as Response;
  }));
}
const show = (tab: 'itinerary' | 'managed' = 'itinerary') => render(<PlansPage tab={tab} heading={createRef()} onSignedOut={vi.fn()}
  voyage={{ startDate: '2026-11-07', endDate: '2026-11-11' }} />);

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe('R-07 my plans', () => {
  it('orders today, later days, then Past with the latest day first, and links each item', async () => {
    server(itinerary([
      item('later', { sessionDate: '2026-11-10', startsAt: '2026-11-10T10:30:00Z', localStart: '18:30', localEnd: '20:30', restaurantName: 'Fictional Harbor Grill',
        attendees: [ada, faye], manager: faye, viewerManages: false }),
      item('today', { attendees: [ada, faye, gus] }),
      item('past', { sessionDate: '2026-11-07', startsAt: '2026-11-07T10:00:00Z', localStart: '18:00', localEnd: '19:45', ended: true }),
    ]), managed([]));
    show();
    const days = await screen.findAllByRole('heading', { level: 2 });
    expect(days.map(day => day.textContent)).toEqual(['Today, Sun 8 Nov', 'Tue 10 Nov', 'Past', 'Sat 7 Nov']);
    expect(screen.getByText('Day 2 of 5')).toBeInTheDocument();
    const today = screen.getByRole('link', { name: /20:00/u });
    expect(today).toHaveAttribute('href', '#/reservations/today');
    expect(today).toHaveTextContent('Fictional Coral Dining · You, Faye and Gus · You manage');
    expect(screen.getByRole('link', { name: /18:30/u })).toHaveTextContent('You and Faye · Faye manages');
    expect(within(screen.getByRole('link', { name: /18:00/u })).getByText('Ended')).toBeInTheDocument();
  });

  it('shows the Managed tab with its count for an adult, and the managed cards', async () => {
    server(itinerary([]), managed([{ reservationId: 'm-1', sessionDate: '2026-11-09', mealPeriod: 'LUNCH', localStart: '12:00', localEnd: '14:00',
      restaurantName: 'Fictional Coral Dining', attendees: [faye, gus], viewerAttends: false }]));
    show('managed');
    expect(await screen.findByRole('link', { name: 'Managed1' })).toHaveAttribute('aria-current', 'page');
    const card = screen.getByRole('link', { name: /Lunch, Fictional Coral Dining/u });
    expect(card).toHaveTextContent('Mon 9 Nov, 12:00–14:00 · 2 seats');
    expect(card).toHaveTextContent('You manage seats for Faye and Gus');
    expect(card).toHaveAttribute('href', '#/reservations/m-1');
  });

  it('hides Managed for a minor and shows the empty itinerary', async () => {
    server(itinerary([], false, 'p-gus'), managed([]));
    show('managed');
    expect(await screen.findByRole('heading', { name: 'No plans yet' })).toBeInTheDocument();
    expect(screen.queryByRole('link', { name: /Managed/u })).not.toBeInTheDocument();
  });

  it('R-07.2: starts with Past and no divider when nothing is upcoming', async () => {
    server(itinerary([item('past', { ended: true })]), managed([]));
    show();
    const past = await screen.findByRole('heading', { level: 2, name: 'Past' });
    expect(past).toHaveClass('pasthead', 'first');
    cleanup();
    server(itinerary([item('next', {}), item('old', { sessionDate: '2026-11-07', startsAt: '2026-11-07T10:00:00Z', ended: true })]), managed([]));
    show();
    expect(await screen.findByRole('heading', { level: 2, name: 'Past' })).not.toHaveClass('first');
  });

  it('offers a retry after a load failure', async () => {
    server(new TypeError('Network error'), managed([]));
    show();
    expect(await screen.findByRole('heading', { name: 'My itinerary could not load' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument();
  });

  it('writes the item and managed lines', () => {
    expect(itineraryMeta(item('x', { attendees: [gus, ada], manager: ada, viewerManages: false }), 'p-gus')).toBe('Fictional Coral Dining · You and Ada · Ada manages');
    expect(managedLine({ reservationId: 'm', sessionDate: '', mealPeriod: 'DINNER', localStart: '', localEnd: '', restaurantName: '',
      attendees: [ada, faye], viewerAttends: true }, 'p-ada')).toBe('You and Faye');
  });
});
