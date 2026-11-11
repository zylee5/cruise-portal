import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRef } from 'react';
import { DiningPage, conflictLine, mineLine } from './Dining';
import { ReservationPage } from './Reservation';
import { ReservedResult, problemFrom } from './Reserve';
import { PassengerApiError } from './passengerApi';
import type { DiningSession, Reservation } from './passengerApi';

// Fictional people and sessions for these disposable tests only.
const ada = { passengerId: 'p-ada', givenName: 'Ada', surname: 'Fictional', minor: false };
const faye = { passengerId: 'p-faye', givenName: 'Faye', surname: 'Fictional', minor: false };
const gus = { passengerId: 'p-gus', givenName: 'Gus', surname: 'Fictional', minor: true };
const lunch: DiningSession = {
  id: 's-lunch', restaurantId: 'r-coral', restaurantName: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY', sessionDate: '2026-11-10',
  mealPeriod: 'LUNCH', localStart: '12:00', localEnd: '14:00', timezone: 'Asia/Kuala_Lumpur', startsAt: '', endsAt: '',
  admissionType: 'RESERVATION_AND_WALK_IN', seats: 250, seatsLeft: 205, bookingOpensLocal: '2026-11-08T00:00',
  bookingClosesLocal: '2026-11-10T11:30', availability: 'OPEN', mine: null, ownConflict: null,
};
const windowOf = (items: DiningSession[], adult = true) =>
  ({ timezone: 'Asia/Kuala_Lumpur', today: '2026-11-10', dates: ['2026-11-10'], items, viewer: { passengerId: 'p-ada', adult, eligible: true } });
const reservation = (values: Partial<Reservation> = {}): Reservation => ({
  id: 'res-1', status: 'ACTIVE', revision: 0, session: { ...lunch, seatsLeft: 204 }, createdBy: ada, manager: ada, attendees: [ada],
  viewer: { passengerId: 'p-ada', manager: true, attendee: true }, addUntilLocal: '2026-11-10T11:30', changeUntilLocal: '2026-11-10T12:00', ...values,
});

type Reply = { status: number; body?: unknown } | Error;
/** Replies by "METHOD path". The last reply for a route repeats. */
function server(routes: Record<string, Reply[]>) {
  const fetch = vi.fn(async (url: string, options: RequestInit = {}) => {
    const key = `${options.method ?? 'GET'} ${url.replace('/api/v1/passenger', '')}`;
    const defaults: Record<string, Reply[]> = {
      'GET /auth/csrf': [{ status: 200, body: { token: 'test-csrf' } }],
      'GET /dining/group': [{ status: 200, body: { items: [{ ...ada, onboard: true, viewer: true }] } }],
    };
    const queue = routes[key] ?? defaults[key];
    if (!queue) throw new Error(`Unexpected request: ${key}`);
    const reply = queue.length > 1 ? queue.shift()! : queue[0];
    if (reply instanceof Error) throw reply;
    return { ok: reply.status < 300, status: reply.status, json: async () => reply.body } as Response;
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}
const posts = (fetch: ReturnType<typeof server>) => fetch.mock.calls.filter(([url, options]) => url.endsWith('/dining/reservations') && options?.method === 'POST')
  .map(([, options]) => JSON.parse(String(options!.body)));
const showDining = () => render(<DiningPage heading={createRef()} onSignedOut={vi.fn()} me={{ givenName: 'Ada', surname: 'Fictional' }} />);
const error = (status: number, code: string, extra: object = {}) => ({ status, body: { code, message: 'Fictional message.', requestId: 'r', ...extra } });

afterEach(() => { cleanup(); vi.unstubAllGlobals(); window.sessionStorage.clear(); });

describe('R-03 reserve one seat', () => {
  it('reserves one seat with a new mutation ID, shows the server result, and reloads the list', async () => {
    const fetch = server({
      'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) },
        { status: 200, body: windowOf([{ ...lunch, seatsLeft: 204, mine: { reservationId: 'res-1', manager: true, attending: true, attendeeNames: [], managerGivenName: 'Ada' } }]) }],
      'POST /dining/reservations': [{ status: 201, body: reservation() }],
    });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: 'Reserve lunch, Fictional Coral Dining, 12:00' }));
    const sheet = await screen.findByRole('dialog', { name: 'Reserve lunch' });
    expect(sheet).toHaveTextContent('Fictional Coral Dining · Tue 10 Nov, 12:00–14:00');
    expect(within(sheet).getByRole('checkbox', { name: /Ada Fictional/u })).toBeChecked();
    expect(sheet).toHaveTextContent('1 seat · 205 left');
    fireEvent.click(within(sheet).getByRole('button', { name: 'Reserve 1 seat' }));
    const result = await screen.findByRole('dialog', { name: 'You have a seat' });
    expect(result).toHaveTextContent('Ada Fictional (you)');
    expect(posts(fetch)).toEqual([{ mutationId: expect.any(String), sessionId: 's-lunch', attendeeIds: ['p-ada'] }]);
    fireEvent.click(within(result).getByRole('button', { name: 'Done' }));
    expect(await screen.findByRole('link', { name: 'My reservation' })).toHaveAttribute('href', '#/reservations/res-1');
    expect(screen.getByText('You have a seat.')).toBeInTheDocument();
  });

  it('reuses the mutation ID after a lost response and uses a new one after a server answer', async () => {
    const fetch = server({
      'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) }],
      'POST /dining/reservations': [new TypeError('Network error'), error(409, 'NOT_ENOUGH_SEATS', { seatsLeft: 0 }), { status: 201, body: reservation() }],
    });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: /^Reserve lunch/u }));
    fireEvent.click(await screen.findByRole('button', { name: 'Reserve 1 seat' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The connection failed.');
    fireEvent.click(await screen.findByRole('button', { name: 'Reserve 1 seat' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Nothing was reserved.No seats are left now.');
    expect(screen.getByRole('dialog')).toHaveTextContent('1 seat · 0 left');
    fireEvent.click(await screen.findByRole('button', { name: 'Reserve 1 seat' }));
    await screen.findByRole('dialog', { name: 'You have a seat' });
    const ids = posts(fetch).map(body => body.mutationId);
    expect(ids[0]).toBe(ids[1]);
    expect(ids[2]).not.toBe(ids[1]);
  });

  it('drops the picker for a closed booking and offers Back to dining', async () => {
    const fetch = server({
      'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) }],
      'POST /dining/reservations': [error(409, 'BOOKING_NOT_OPEN', { availability: 'CLOSED', bookingClosesLocal: '2026-11-10T11:30' })],
    });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: /^Reserve lunch/u }));
    fireEvent.click(await screen.findByRole('button', { name: 'Reserve 1 seat' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Booking for this lunch closed at 11:30.');
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Back to dining' }));
    await waitFor(() => expect(fetch.mock.calls.filter(([url]) => url.endsWith('/dining/sessions'))).toHaveLength(2));
  });

  it('shows the dining-limit reason for the passenger', async () => {
    server({
      'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) }],
      'POST /dining/reservations': [error(409, 'DINING_LIMIT', { attendees: [{ passengerId: 'p-ada', reason: 'MEAL_LIMIT',
        conflict: { restaurantName: 'Fictional Harbor Grill', mealPeriod: 'LUNCH', localStart: '12:30', sessionDate: '2026-11-10' } }] })],
    });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: /^Reserve lunch/u }));
    fireEvent.click(await screen.findByRole('button', { name: 'Reserve 1 seat' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('You have a lunch reservation at 12:30, Fictional Harbor Grill.');
  });

  it('marks the own conflict in the list and in the sheet', async () => {
    const conflict = { reason: 'MEAL_LIMIT', restaurantName: 'Fictional Harbor Grill', mealPeriod: 'LUNCH', localStart: '12:30', sessionDate: '2026-11-10' };
    server({ 'GET /dining/sessions': [{ status: 200, body: windowOf([{ ...lunch, ownConflict: conflict }]) }] });
    showDining();
    expect(await screen.findByText('You already have a lunch reservation today, at 12:30.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^Reserve lunch/u }));
    const own = await screen.findByRole('checkbox', { name: /Ada Fictional/u });
    expect(own).toBeDisabled();
    expect(own).toHaveAccessibleDescription(/You have a lunch reservation/u);
    // A disabled row explains itself without the error style (mock 2.4).
    expect(own.closest('label')).toHaveClass('off');
    expect(own.closest('label')).not.toHaveClass('bad');
    expect(screen.getByText(/You have a lunch reservation/u)).not.toHaveClass('err');
    expect(screen.getByRole('button', { name: 'Reserve 0 seats' })).toBeDisabled();
  });

  it('shows no Reserve button to a minor', async () => {
    server({ 'GET /dining/sessions': [{ status: 200, body: windowOf([lunch, { ...lunch, id: 's-2', localStart: '18:00', localEnd: '20:00', mealPeriod: 'DINNER',
      mine: { reservationId: 'res-2', manager: false, attending: true, attendeeNames: ['Ada'], managerGivenName: 'Ada' } }], false) }] });
    showDining();
    expect(await screen.findByText('An adult in your booking group can reserve for you.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /^Reserve/u })).not.toBeInTheDocument();
    expect(screen.getByText('Booking open')).toBeInTheDocument();
    expect(screen.getByText('You have a seat. Ada manages it.')).toBeInTheDocument();
  });

  it('writes the who-has-seats and conflict lines', () => {
    const mine = { reservationId: 'r', manager: true, attending: true, attendeeNames: ['Faye', 'Gus'], managerGivenName: 'Ada' };
    expect(mineLine(mine)).toBe('You, Faye and Gus have seats.');
    expect(mineLine({ ...mine, attending: false })).toBe('You manage seats for Faye and Gus.');
    const conflict = { reason: 'OVERLAP', restaurantName: 'Fictional Harbor Grill', mealPeriod: 'DINNER', localStart: '18:30', sessionDate: '2026-11-11' };
    expect(conflictLine({ ...lunch, sessionDate: '2026-11-11', ownConflict: conflict }, '2026-11-10')).toBe('You already have a reservation at 18:30, Fictional Harbor Grill.');
  });
});

describe('R-04 reserve for the group', () => {
  const ben = { passengerId: 'p-ben', givenName: 'Ben', surname: 'Fictional', minor: false };
  const group = { status: 200, body: { items: [{ ...ada, onboard: true, viewer: true }, { ...ben, onboard: false, viewer: false },
    { ...faye, onboard: true, viewer: false }, { ...gus, onboard: true, viewer: false }] } };

  it('lists the booking group, lets the adult reserve for others only, and shows the manager', async () => {
    const fetch = server({
      'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) }], 'GET /dining/group': [group],
      'POST /dining/reservations': [{ status: 201, body: reservation({ attendees: [faye, gus] }) }],
    });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: /^Reserve lunch/u }));
    const sheet = await screen.findByRole('dialog', { name: 'Reserve lunch' });
    expect(sheet).toHaveTextContent('Choose from your booking group.');
    expect(within(sheet).getByRole('checkbox', { name: /Ben Fictional/u })).toHaveAccessibleName(/Ashore now/u);
    expect(within(sheet).getByRole('checkbox', { name: /Gus Fictional/u })).toHaveAccessibleName(/Minor/u);
    fireEvent.click(within(sheet).getByRole('checkbox', { name: /Ada Fictional/u }));
    expect(within(sheet).getByRole('button', { name: 'Reserve 0 seats' })).toBeDisabled();
    fireEvent.click(within(sheet).getByRole('checkbox', { name: /Faye Fictional/u }));
    fireEvent.click(within(sheet).getByRole('checkbox', { name: /Gus Fictional/u }));
    expect(sheet).toHaveTextContent('2 seats · 205 left');
    fireEvent.click(within(sheet).getByRole('button', { name: 'Reserve 2 seats' }));
    const result = await screen.findByRole('dialog', { name: '2 seats reserved' });
    expect(result).toHaveTextContent('Faye Fictional, Gus Fictional');
    expect(result).toHaveTextContent('ManagerYou');
    expect(posts(fetch)[0].attendeeIds).toEqual(['p-faye', 'p-gus']);
  });

  it('keeps the picker and names each person after a dining-limit failure', async () => {
    server({
      'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) }], 'GET /dining/group': [group],
      'POST /dining/reservations': [error(409, 'DINING_LIMIT', { attendees: [{ passengerId: 'p-faye', reason: 'MEAL_LIMIT',
        conflict: { restaurantName: 'Fictional Harbor Grill', mealPeriod: 'LUNCH', localStart: '12:30', sessionDate: '2026-11-10' } }] })],
    });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: /^Reserve lunch/u }));
    const sheet = await screen.findByRole('dialog', { name: 'Reserve lunch' });
    fireEvent.click(within(sheet).getByRole('checkbox', { name: /Faye Fictional/u }));
    fireEvent.click(within(sheet).getByRole('button', { name: 'Reserve 2 seats' }));
    expect(await within(sheet).findByRole('alert')).toHaveTextContent(
      'Nothing was reserved.Faye has a lunch reservation at 12:30, Fictional Harbor Grill.Clear Faye to reserve for the others.');
    expect(within(sheet).getByRole('checkbox', { name: /Faye Fictional/u })).toHaveAccessibleDescription('Has a lunch reservation at 12:30, Fictional Harbor Grill');
  });

  it('falls back to the passenger alone when the group cannot load', async () => {
    server({ 'GET /dining/sessions': [{ status: 200, body: windowOf([lunch]) }], 'GET /dining/group': [new TypeError('Network error')] });
    showDining();
    fireEvent.click(await screen.findByRole('button', { name: /^Reserve lunch/u }));
    const sheet = await screen.findByRole('dialog', { name: 'Reserve lunch' });
    expect(sheet).toHaveTextContent('Your booking group could not load. You can reserve for yourself.');
    expect(within(sheet).getAllByRole('checkbox')).toHaveLength(1);
  });
});

describe('R-04 Amendment 1: grouped dining-limit lines', () => {
  const ben = { passengerId: 'p-ben', givenName: 'Ben', surname: 'Fictional', minor: false };
  const coral = { restaurantName: 'Fictional Coral Dining', mealPeriod: 'DINNER', localStart: '18:00', sessionDate: '2026-11-10' };
  const grill = { restaurantName: 'Fictional Harbor Grill', mealPeriod: 'LUNCH', localStart: '12:30', sessionDate: '2026-11-10' };
  const limit = (attendees: object[]) => new PassengerApiError('DINING_LIMIT', 'Fictional message.', 409, { attendees });
  const everyone = [ada, ben, faye, gus];

  it('names everyone with the same conflict in one line, and asks for free people when all clash', () => {
    const problem = problemFrom(limit(['p-gus', 'p-ada', 'p-faye'].map(passengerId => ({ passengerId, reason: 'OVERLAP', conflict: coral }))),
      lunch, everyone, 'p-ada', ['p-ada', 'p-faye', 'p-gus']);
    expect(problem.lines).toEqual(['You, Gus and Faye have a reservation at that time, at 18:00, Fictional Coral Dining.',
      'Choose people who are free at that time.']);
    expect(problem.byPerson['p-faye']).toBe('Has a reservation at that time, at 18:00, Fictional Coral Dining');
  });

  it('keeps one line for each different conflict and says "Clear them" when others are free', () => {
    const problem = problemFrom(limit([{ passengerId: 'p-faye', reason: 'OVERLAP', conflict: coral },
      { passengerId: 'p-gus', reason: 'OVERLAP', conflict: coral }, { passengerId: 'p-ben', reason: 'MEAL_LIMIT', conflict: grill }]),
    lunch, everyone, 'p-ada', ['p-ada', 'p-ben', 'p-faye', 'p-gus']);
    expect(problem.lines).toEqual(['Faye and Gus have a reservation at that time, at 18:00, Fictional Coral Dining.',
      'Ben has a lunch reservation at 12:30, Fictional Harbor Grill.', 'Clear them to reserve for the others.']);
  });

  it('says "Clear yourself" when only the actor clashes', () => {
    const problem = problemFrom(limit([{ passengerId: 'p-ada', reason: 'OVERLAP', conflict: coral }]), lunch, everyone, 'p-ada', ['p-ada', 'p-faye']);
    expect(problem.lines).toEqual(['You have a reservation at that time, at 18:00, Fictional Coral Dining.', 'Clear yourself to reserve for the others.']);
  });
});

describe('R-07 Amendment 2: See in My plans', () => {
  it('opens Itinerary when the viewer attends', () => {
    const onPlans = vi.fn();
    render(<ReservedResult reservation={reservation({ attendees: [ada, faye] })} me="p-ada" onPlans={onPlans} />);
    fireEvent.click(screen.getByRole('button', { name: 'See in My plans' }));
    expect(onPlans).toHaveBeenCalledWith('itinerary');
  });

  it('opens Managed when the viewer manages but does not attend', () => {
    const onPlans = vi.fn();
    render(<ReservedResult reservation={reservation({ attendees: [faye, gus] })} me="p-ada" onPlans={onPlans} />);
    fireEvent.click(screen.getByRole('button', { name: 'See in My plans' }));
    expect(onPlans).toHaveBeenCalledWith('managed');
  });
});

describe('R-03 reservation page', () => {
  const show = () => render(<ReservationPage id="res-1" heading={createRef()} onSignedOut={vi.fn()} backHref="#/dining" />);

  it('shows the manager first, each attendee, and the creator', async () => {
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ attendees: [ada, faye, gus], createdBy: faye }) }] });
    show();
    const people = await screen.findByRole('list', { name: 'People' });
    const rows = within(people).getAllByRole('listitem');
    expect(rows.map(row => row.textContent)).toEqual(['AFAda FictionalManagerYou', 'FFFaye Fictional', 'GFGus FictionalMinor']);
    expect(screen.getByText('Reserved')).toBeInTheDocument();
    expect(screen.getByText(/Created by/u)).toHaveTextContent('Created by Faye Fictional');
  });

  it('shows a manager who does not attend without a seat', async () => {
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ attendees: [faye, gus] }) }] });
    show();
    const rows = within(await screen.findByRole('list', { name: 'People' })).getAllByRole('listitem');
    expect(rows[0]).toHaveTextContent('Ada FictionalManagerYou · Not attending');
    expect(rows).toHaveLength(3);
  });

  it('R-07.2: shows Ended for an active reservation after its session ends, and Reserved while it runs', async () => {
    const ago = (minutes: number) => new Date(Date.now() - minutes * 60_000).toISOString();
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ session: { ...lunch, startsAt: ago(120), endsAt: ago(5) } }) }] });
    show();
    expect(await screen.findByText('Ended')).toHaveClass('pill');
    expect(screen.queryByText('Reserved')).not.toBeInTheDocument();
    cleanup();
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ session: { ...lunch, startsAt: ago(30), endsAt: ago(-60) } }) }] });
    show();
    expect(await screen.findByText('Reserved')).toBeInTheDocument();
  });

  it('says the reservation is not available on 404', async () => {
    server({ 'GET /dining/reservations/res-1': [error(404, 'RESERVATION_NOT_FOUND')] });
    show();
    expect(await screen.findByRole('heading', { name: 'This reservation is not available' })).toBeInTheDocument();
  });
});
