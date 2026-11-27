import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRef } from 'react';
import { DiningPage } from './Dining';
import type { DiningSession } from '../../shared/passengerApi';
import { dayButton, localMoment } from './diningFormat';

// Fictional sessions for these disposable tests only.
const coral = { restaurantId: 'r-coral', restaurantName: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY' };
const harbor = { restaurantId: 'r-harbor', restaurantName: 'Fictional Harbor Grill', priceType: 'COMPLIMENTARY' };
function session(id: string, values: Partial<DiningSession>): DiningSession {
  return {
    id, ...coral, sessionDate: '2026-11-08', mealPeriod: 'DINNER', localStart: '18:00', localEnd: '19:45',
    timezone: 'Asia/Kuala_Lumpur', startsAt: '', endsAt: '', admissionType: 'RESERVATION_AND_WALK_IN', seats: 250, seatsLeft: 38,
    bookingOpensLocal: '2026-11-06T00:00', bookingClosesLocal: '2026-11-08T17:30', availability: 'OPEN', ...values,
  };
}
const items = [
  session('lunch', { mealPeriod: 'LUNCH', localStart: '12:00', localEnd: '14:00', availability: 'CLOSED', bookingClosesLocal: '2026-11-08T11:30' }),
  session('dinner', {}),
  session('late', { localStart: '20:00', localEnd: '21:45', admissionType: 'RESERVATION_ONLY', bookingClosesLocal: '2026-11-08T16:00', availability: 'CLOSED' }),
  session('grill', { ...harbor, localStart: '18:30', localEnd: '20:30', admissionType: 'RESERVATION_ONLY', seats: 150, seatsLeft: 0, availability: 'FULL' }),
  session('breakfast', { sessionDate: '2026-11-09', mealPeriod: 'BREAKFAST', localStart: '07:00', localEnd: '09:30', admissionType: 'WALK_IN_ONLY',
    bookingOpensLocal: null, bookingClosesLocal: null, availability: 'WALK_IN_ONLY' }),
  session('opens', { sessionDate: '2026-11-09', localStart: '20:00', localEnd: '21:45', admissionType: 'RESERVATION_ONLY',
    bookingOpensLocal: '2026-11-09T10:00', bookingClosesLocal: '2026-11-09T16:00', availability: 'NOT_YET_OPEN' }),
];
const window3 = { timezone: 'Asia/Kuala_Lumpur', today: '2026-11-08', dates: ['2026-11-08', '2026-11-09', '2026-11-10'], items };

function reply(...bodies: ({ status: number; body: unknown } | Error)[]) {
  const fetch = vi.fn(async () => {
    const next = bodies.length > 1 ? bodies.shift()! : bodies[0];
    if (next instanceof Error) throw next;
    return { ok: next.status < 300, status: next.status, json: async () => next.body } as Response;
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}
const show = (onSignedOut = vi.fn()) => render(<DiningPage heading={createRef()} onSignedOut={onSignedOut} me={{ givenName: 'Ada', surname: 'Fictional' }} />);
const row = (meal: string, time: string) => screen.getByText(time).closest('.sess') as HTMLElement;

afterEach(() => { cleanup(); vi.unstubAllGlobals(); window.sessionStorage.clear(); });

describe('dining list', () => {
  it('keeps the selected day after a reload, and uses today when that day has left the window', async () => {
    reply({ status: 200, body: window3 });
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Mon 9 Nov' }));
    cleanup();
    show();
    expect(await screen.findByRole('button', { name: 'Mon 9 Nov' })).toHaveAttribute('aria-pressed', 'true');
    cleanup();
    reply({ status: 200, body: { ...window3, today: '2026-11-10', dates: ['2026-11-10', '2026-11-11', '2026-11-12'], items: [] } });
    show();
    expect(await screen.findByRole('button', { name: 'Today, Tue 10 Nov' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('still works when the browser blocks storage', async () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked'); });
    reply({ status: 200, body: window3 });
    show();
    expect(await screen.findByRole('button', { name: 'Today, Sun 8 Nov' })).toHaveAttribute('aria-pressed', 'true');
    fireEvent.click(screen.getByRole('button', { name: 'Mon 9 Nov' }));
    expect(screen.getByRole('button', { name: 'Mon 9 Nov' })).toHaveAttribute('aria-pressed', 'true');
    vi.restoreAllMocks();
  });

  it('shows today first, groups sessions by restaurant, and states each row', async () => {
    const fetch = reply({ status: 200, body: window3 });
    show();
    const today = await screen.findByRole('button', { name: 'Today, Sun 8 Nov' });
    expect(today).toHaveAttribute('aria-pressed', 'true');
    expect(fetch).toHaveBeenCalledWith('/api/v1/passenger/dining/sessions', expect.objectContaining({ method: 'GET', cache: 'no-store' }));
    expect(screen.getAllByRole('heading', { level: 2 }).map(h => h.textContent)).toEqual(['Fictional Coral Dining', 'Fictional Harbor Grill']);

    const lunch = row('Lunch', '12:00–14:00');
    expect(within(lunch).getByText('Walk-in only now')).toBeInTheDocument();
    expect(within(lunch).queryByText(/seats left/u)).not.toBeInTheDocument();
    const dinner = row('Dinner', '18:00–19:45');
    expect(within(dinner).getByText('Booking open')).toBeInTheDocument();
    expect(within(dinner).getByText('38 seats left')).toBeInTheDocument();
    expect(dinner).toHaveTextContent('Booking closes 17:30');
    expect(within(row('Dinner', '20:00–21:45')).getByText('Booking closed')).toBeInTheDocument();
    expect(row('Dinner', '20:00–21:45')).not.toHaveTextContent('Booking closes');
    expect(lunch).not.toHaveTextContent('Booking closes');
    const grill = row('Dinner', '18:30–20:30');
    expect(within(grill).getByText('Full')).toBeInTheDocument();
    expect(within(grill).getByText('0 seats left')).toBeInTheDocument();
    // The full bar must not reuse the confirmation screen's "done" class (its padding hid the fill).
    const track = grill.querySelector('.track');
    expect(track).toHaveClass('is-full');
    expect(track).not.toHaveClass('done');
    expect(track?.querySelector('i')).toHaveStyle({ width: '100%' });
  });

  it('changes the day, and shows walk-in only and not-yet-open rows without seats', async () => {
    reply({ status: 200, body: window3 });
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Mon 9 Nov' }));
    const breakfast = row('Breakfast', '07:00–09:30');
    expect(breakfast).toHaveTextContent('Walk-in only');
    expect(breakfast).not.toHaveTextContent('Booking closes');
    const later = row('Dinner', '20:00–21:45');
    expect(later).toHaveTextContent('OpensMon 9 Nov, 10:00');
    expect(later).not.toHaveTextContent('seats left');
    expect(later).not.toHaveTextContent('Booking closes');
  });

  it('shows the empty day message', async () => {
    reply({ status: 200, body: window3 });
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Tue 10 Nov' }));
    expect(screen.getByRole('heading', { name: 'No dining on Tue 10 Nov' })).toBeInTheDocument();
    expect(screen.getByText('Restaurants have not scheduled any sessions for this day yet.')).toBeInTheDocument();
  });

  it('uses two day buttons near the voyage end and none on the last day', async () => {
    reply({ status: 200, body: { ...window3, dates: ['2026-11-08', '2026-11-09'] } });
    show();
    expect(await screen.findByRole('group', { name: 'Day' })).toHaveClass('two');
    cleanup();
    reply({ status: 200, body: { ...window3, dates: ['2026-11-08'] } });
    show();
    expect(await screen.findByText('Fictional Coral Dining')).toBeInTheDocument();
    expect(screen.queryByRole('group', { name: 'Day' })).not.toBeInTheDocument();
  });

  it('offers a retry after a load failure, and returns to sign-in on 401', async () => {
    const fetch = reply(new TypeError('Network error'), { status: 200, body: window3 });
    show();
    expect(await screen.findByRole('heading', { name: 'Dining could not load' })).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent('Check your connection to the ship network.');
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('Fictional Coral Dining')).toBeInTheDocument();
    expect(fetch).toHaveBeenCalledTimes(2);
    cleanup();
    const onSignedOut = vi.fn();
    reply({ status: 401, body: { code: 'AUTHENTICATION_REQUIRED', message: 'Sign in to continue.' } });
    show(onSignedOut);
    await vi.waitFor(() => expect(onSignedOut).toHaveBeenCalledOnce());
  });
});

describe('dining format', () => {
  it('labels day buttons and closing times', () => {
    expect(dayButton('2026-11-08', '2026-11-08')).toEqual({ top: 'Today', main: 'Sun 8' });
    expect(dayButton('2026-11-09', '2026-11-08')).toEqual({ top: 'Mon', main: '9 Nov' });
    expect(localMoment('2026-11-08T17:30', '2026-11-08')).toBe('17:30');
    expect(localMoment('2026-11-07T22:00', '2026-11-08')).toBe('Sat 7 Nov, 22:00');
  });
});
