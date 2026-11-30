import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Restaurants } from './Restaurants';
import * as api from '../../shared/staffApi';
import { addDays, bookingDates, closingTimes, defaultCloses, openingTimes, shipToday } from './diningModel';
import type { Session } from './diningModel';

const auth = () => undefined;
const coral = { id: '0190f000-0000-7000-8000-0000000000c1', name: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY',
  defaultAdmissionType: 'RESERVATION_AND_WALK_IN', defaultSeats: 250, revision: 2 };
const harbor = { id: '0190f000-0000-7000-8000-0000000000c2', name: 'Fictional Harbor Grill', priceType: 'COMPLIMENTARY',
  defaultAdmissionType: 'RESERVATION_ONLY', defaultSeats: 150, revision: 1 };
// The voyage uses UTC so the test dates match the browser calculations.
const today = shipToday('UTC');
const voyage = { id: '0190f000-0000-7000-8000-0000000000a1', name: 'Fictional November voyage', startDate: addDays(today, -1),
  endDate: addDays(today, 3), status: 'ACTIVE', shipTimezone: 'UTC' };
const completed = { id: '0190f000-0000-7000-8000-0000000000a0', name: 'Fictional October voyage', startDate: addDays(today, -30),
  endDate: addDays(today, -26), status: 'COMPLETED', shipTimezone: 'UTC' };
function session(id: string, date: string, mealPeriod: Session['mealPeriod'], localStart: string, localEnd: string, extra: Partial<Session> = {}): Session {
  return { id, restaurantId: coral.id, voyageId: voyage.id, sessionDate: date, mealPeriod, localStart, localEnd, timezone: 'UTC',
    startsAt: `${date}T${localStart}:00Z`, endsAt: `${date}T${localEnd}:00Z`, seats: 250, admissionType: 'RESERVATION_AND_WALK_IN',
    bookingOpensLocal: null, bookingClosesLocal: null, effectiveBookingOpensLocal: `${addDays(date, -2)}T00:00`,
    effectiveBookingClosesLocal: defaultCloses(date, localStart), editable: true, revision: 1, activePlaces: 0, hadReservations: false, ...extra };
}
const tomorrow = addDays(today, 1);
const dinner = session('0190f000-0000-7000-8000-0000000000d1', tomorrow, 'DINNER', '18:00', '19:45');
const custom = session('0190f000-0000-7000-8000-0000000000d2', tomorrow, 'DINNER', '20:00', '21:45', {
  seats: 120, admissionType: 'RESERVATION_ONLY', bookingOpensLocal: `${addDays(tomorrow, -1)}T10:00`, bookingClosesLocal: `${tomorrow}T16:00`,
  effectiveBookingOpensLocal: `${addDays(tomorrow, -1)}T10:00`, effectiveBookingClosesLocal: `${tomorrow}T16:00` });
const ended = session('0190f000-0000-7000-8000-0000000000d3', addDays(today, -1), 'BREAKFAST', '07:00', '09:30', { editable: false });

type Handler = (path: string, method: string, body?: Record<string, unknown>) => unknown;
function serve(handler: Handler) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    const result = handler(path, method, body as Record<string, unknown>);
    if (result instanceof Error) throw result;
    return result;
  });
}
const base = (sessions: Session[] = [dinner, custom, ended]): Handler => path => {
  if (path === '/dining/restaurants') return { items: [coral, harbor] };
  if (path === '/dining/voyages') return { items: [voyage, completed] };
  if (path.startsWith(`/dining/restaurants/${coral.id}/sessions?voyageId=${voyage.id}`)) return { items: sessions };
  if (path.startsWith(`/dining/restaurants/${coral.id}/sessions?voyageId=${completed.id}`)) return { items: [] };
  return undefined;
};
const denied = () => new api.StaffApiError('ACCESS_DENIED', 'Access denied', 403);
function show(hash: string, permissions: string[] = []) {
  window.history.replaceState(null, '', `/${hash}`);
  render(<Restaurants permissions={permissions} onAuthenticationRequired={auth} />);
}

afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });

it('names the list for session managers and offers Add restaurant only with restaurant management', async () => {
  serve(base());
  show('#/restaurants');
  expect(await screen.findByRole('heading', { level: 1, name: 'Your restaurants' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add restaurant' })).not.toBeInTheDocument();
  const row = screen.getByRole('row', { name: /Fictional Coral Dining/ });
  expect(row).toHaveTextContent('Complimentary');
  expect(row).toHaveTextContent('Reservation and walk-in');
  expect(row).toHaveTextContent('250');
  cleanup();
  show('#/restaurants', ['dining.restaurants.manage']);
  expect(await screen.findByRole('heading', { level: 1, name: 'Restaurants' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Add restaurant' })).toBeInTheDocument();
});

it('shows one date at a time with ship-local status, seats, admission, and custom booking times', async () => {
  serve(base());
  show(`#/restaurants/${coral.id}?date=${tomorrow}`);
  expect(await screen.findByRole('heading', { level: 1, name: 'Fictional Coral Dining' })).toBeInTheDocument();
  expect(screen.getByText('Complimentary')).toHaveClass('venue-sub');
  expect(screen.getByLabelText('Voyage')).toHaveDisplayValue('Fictional November voyage (active)');
  expect(screen.getByText('UTC+00:00')).toBeInTheDocument();
  const tabs = screen.getAllByRole('tab');
  expect(tabs).toHaveLength(5);
  expect(tabs[1]).toHaveTextContent('Today');
  expect(tabs[0]).toHaveClass('past');
  expect(screen.getByRole('tab', { selected: true })).toHaveAttribute('data-date', tomorrow);
  expect(screen.getByRole('button', { name: 'Go to today' })).toBeInTheDocument();
  const panel = screen.getByRole('tabpanel');
  const plain = within(panel).getByRole('row', { name: /18:00–19:45/ });
  expect(plain).toHaveTextContent('Scheduled');
  expect(plain).not.toHaveTextContent('Custom booking times');
  const changed = within(panel).getByRole('row', { name: /20:00–21:45/ });
  expect(changed).toHaveTextContent('120');
  expect(changed).toHaveTextContent('Reservation only');
  expect(changed).toHaveTextContent(/Custom booking times: opens \w{3} \d+ \w{3} 10:00, closes 16:00/);
  expect(within(changed).getByRole('link')).toHaveAttribute('href', `#/restaurants/${coral.id}/sessions/${custom.id}?voyage=${voyage.id}`);

  // Arrow keys move between dates. Ended sessions are not links.
  fireEvent.keyDown(screen.getByRole('tablist'), { key: 'Home' });
  expect(screen.getByRole('tab', { selected: true })).toHaveAttribute('data-date', voyage.startDate);
  const endedRow = within(screen.getByRole('tabpanel')).getByRole('row', { name: /07:00–09:30/ });
  expect(endedRow).toHaveTextContent('Ended');
  expect(within(endedRow).queryByRole('link')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Go to today' }));
  expect(screen.getByRole('tab', { selected: true })).toHaveTextContent('No sessions');
  expect(screen.getByText('Use Add session to schedule one.')).toBeInTheDocument();
  expect(window.location.hash).toBe(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${today}`);
});

it('shows the completed voyage as read-only and the empty voyage state', async () => {
  serve(base([]));
  show(`#/restaurants/${coral.id}`);
  expect(await screen.findByRole('heading', { level: 2, name: 'No sessions for this voyage' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Add session' })).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Voyage'), { target: { value: completed.id } });
  expect(await screen.findByText('This voyage is completed. Its sessions are read-only.')).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 2, name: 'No sessions on this voyage' })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add session' })).not.toBeInTheDocument();
});

it('explains that a restaurant administrator without a session role cannot see sessions', async () => {
  serve(path => path === '/dining/voyages' ? denied() : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}`, ['dining.restaurants.manage']);
  expect(await screen.findByRole('heading', { level: 2, name: 'Sessions are managed by restaurant staff' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Edit restaurant' })).toBeInTheDocument();
  expect(screen.queryByLabelText('Voyage')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add session' })).not.toBeInTheDocument();
});

it('adds a restaurant and shows the name conflict at the field', async () => {
  const calls: Record<string, unknown>[] = [];
  serve((path, method, body) => {
    if (method === 'POST') {
      calls.push(body!);
      return calls.length === 1 ? new api.StaffApiError('RESTAURANT_NAME_TAKEN', 'Choose a unique restaurant name.', 409)
        : { ...coral, id: '0190f000-0000-7000-8000-0000000000c9', name: 'Fictional Lagoon' };
    }
    return base()(path, method);
  });
  show('#/restaurants/new', ['dining.restaurants.manage']);
  fireEvent.click(await screen.findByRole('button', { name: 'Add restaurant' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Correct these problems:');
  expect(screen.getByLabelText('Paid', { exact: false })).toBeDisabled();
  fireEvent.change(screen.getByLabelText('Name'), { target: { value: ' fictional harbor grill ' } });
  fireEvent.click(screen.getByLabelText('Walk-in only', { exact: false }));
  fireEvent.change(screen.getByLabelText('Seats per session'), { target: { value: '80' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add restaurant' }));
  expect(await screen.findByText('A restaurant named “fictional harbor grill” already exists. Names must be different, ignoring capital letters.')).toHaveClass('field-error');
  expect(calls[0]).toMatchObject({ name: 'fictional harbor grill', priceType: 'COMPLIMENTARY', defaultAdmissionType: 'WALK_IN_ONLY', defaultSeats: 80 });
  fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'Fictional Lagoon' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add restaurant' }));
  expect(await screen.findByText('Restaurant "Fictional Lagoon" added.')).toBeInTheDocument();
  expect(calls[1].mutationId).not.toBe(calls[0].mutationId);
});

it('adds a session with the restaurant defaults and default booking times', async () => {
  const posts: Record<string, unknown>[] = [];
  serve((path, method, body) => {
    if (method === 'POST') { posts.push(body!); return session('0190f000-0000-7000-8000-0000000000d9', tomorrow, 'LUNCH', '12:00', '14:00'); }
    return base()(path, method);
  });
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${voyage.id}&date=${tomorrow}`);
  expect(await screen.findByRole('heading', { level: 1, name: 'Add session' })).toBeInTheDocument();
  // The voyage is page context under the title, not a fact inside the When group.
  expect(screen.getByText(/^Fictional November voyage · /)).toHaveClass('venue-sub');
  expect(screen.getByRole('group', { name: 'When' })).not.toHaveTextContent('Fictional November voyage');
  expect(screen.getByLabelText('Date')).toHaveValue(tomorrow);
  // Only dates on which a new session can start.
  expect(Array.from((screen.getByLabelText('Date') as HTMLSelectElement).options).map(option => option.value))
    .toEqual([today, tomorrow, addDays(today, 2), addDays(today, 3)]);
  expect(screen.getByText('Uses the restaurant defaults.')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Add session' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Correct these problems:');
  expect(screen.getByRole('alert')).toHaveTextContent('Meal period: Select a meal period.');
  // Start and end are lists in 15-minute steps (Amendment 5). The end list holds only times after the start.
  const startOptions = Array.from((screen.getByLabelText('Start') as HTMLSelectElement).options).map(option => option.value);
  expect(startOptions.slice(0, 3)).toEqual(['', '00:00', '00:15']);
  fireEvent.change(screen.getByLabelText('End'), { target: { value: '11:00' } });
  fireEvent.change(screen.getByLabelText('Start'), { target: { value: '12:00' } });
  const endOptions = Array.from((screen.getByLabelText('End') as HTMLSelectElement).options).map(option => option.value);
  // The end chosen before the start stays in the list, so the value does not jump.
  expect(endOptions.slice(0, 3)).toEqual(['11:00', '12:15', '12:30']);
  fireEvent.click(screen.getByLabelText('Lunch'));
  fireEvent.click(screen.getByRole('button', { name: 'Add session' }));
  expect(await screen.findByText('Select an end time after the start time. A session cannot cross midnight.')).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('End'), { target: { value: '14:00' } });
  fireEvent.click(screen.getByRole('button', { name: 'Add session' }));
  await waitFor(() => expect(posts).toHaveLength(1));
  expect(posts[0]).toMatchObject({ voyageId: voyage.id, sessionDate: tomorrow, mealPeriod: 'LUNCH', localStart: '12:00', localEnd: '14:00',
    seats: 250, admissionType: 'RESERVATION_AND_WALK_IN', bookingOpensLocal: null, bookingClosesLocal: null });
  expect(await screen.findByText(/^Session added: Lunch/)).toBeInTheDocument();
});

it('shows only allowed booking times and sends only values that differ from the defaults', async () => {
  const posts: Record<string, unknown>[] = [];
  serve((path, method, body) => {
    if (method === 'POST') { posts.push(body!); return dinner; }
    return base()(path, method);
  });
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${voyage.id}&date=${tomorrow}`);
  fireEvent.change(await screen.findByLabelText('Start'), { target: { value: '18:00' } });
  fireEvent.change(screen.getByLabelText('End'), { target: { value: '20:00' } });
  fireEvent.click(screen.getByLabelText('Dinner'));
  fireEvent.click(screen.getByLabelText('Set different booking times'));
  const closeTime = document.getElementById('s-close-time') as HTMLSelectElement;
  expect(closeTime).toHaveValue('17:30');
  expect(Array.from(closeTime.options).map(option => option.value).at(-1)).toBe('18:00');
  expect(screen.queryByText(/^Default:/)).not.toBeInTheDocument();
  fireEvent.change(closeTime, { target: { value: '16:00' } });
  expect(screen.getByText(/^Default: .*, 17:30$/)).toBeInTheDocument();

  // A start change that makes the closing time invalid shows the error at once, before Add session (Amendment 5).
  fireEvent.change(screen.getByLabelText('Start'), { target: { value: '15:00' } });
  expect(screen.getByText(/Booking must close by the session start\.$/)).toHaveClass('field-error');
  expect(closeTime).toHaveAttribute('aria-invalid', 'true');
  fireEvent.change(screen.getByLabelText('Start'), { target: { value: '18:00' } });
  expect(screen.queryByText(/Booking must close by the session start/)).not.toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Add session' }));
  await waitFor(() => expect(posts).toHaveLength(1));
  expect(posts[0]).toMatchObject({ bookingOpensLocal: null, bookingClosesLocal: `${tomorrow}T16:00` });
});

it('keeps saved times that are not on a 15-minute step', async () => {
  const offStep = session('0190f000-0000-7000-8000-0000000000d7', tomorrow, 'DINNER', '18:10', '19:50', {
    bookingClosesLocal: `${tomorrow}T17:00`, effectiveBookingClosesLocal: `${tomorrow}T17:00` });
  serve(path => path.includes('/sessions?') ? { items: [offStep] } : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}/sessions/${offStep.id}?voyage=${voyage.id}`);
  expect(await screen.findByLabelText('Start')).toHaveValue('18:10');
  expect(screen.getByLabelText('End')).toHaveValue('19:50');
  expect(screen.getByLabelText('Set different booking times')).toBeChecked();
  // The default closing time (17:40) and the start (18:10) are off the 15-minute steps, so the closing list holds them too.
  const options = Array.from((document.getElementById('s-close-time') as HTMLSelectElement).options).map(option => option.value);
  expect(options).toContain('17:40');
  expect(options.at(-1)).toBe('18:10');
  expect(screen.getByText(/^Default: .*, 17:40$/)).toBeInTheDocument();
});

it('names the overlapping session after a 409 overlap', async () => {
  serve((path, method) => method === 'POST' ? new api.StaffApiError('SESSION_OVERLAP', 'Choose a time that does not overlap another session.', 409)
    : base()(path, method));
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${voyage.id}&date=${tomorrow}`);
  fireEvent.change(await screen.findByLabelText('Start'), { target: { value: '19:00' } });
  fireEvent.change(screen.getByLabelText('End'), { target: { value: '20:30' } });
  fireEvent.click(screen.getByLabelText('Dinner'));
  fireEvent.click(screen.getByRole('button', { name: 'Add session' }));
  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('Nothing was saved. This session overlaps another session at Fictional Coral Dining:');
  expect(alert).toHaveTextContent(/Dinner, \w{3} \d+ \w{3}, 18:00–19:45\. Change the start or end time\./);
});

it('reloads after a revision conflict and marks the changed field', async () => {
  let version = 0;
  serve((path, method) => {
    if (method === 'PUT') return new api.StaffApiError('REVISION_CONFLICT', 'Reload the page to see the latest changes.', 409);
    if (!path.includes('/sessions?')) return base()(path, method);
    return { items: version++ === 0 ? [dinner] : [{ ...dinner, seats: 130, revision: 2 }] };
  });
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}?voyage=${voyage.id}`);
  expect(await screen.findByRole('heading', { level: 1, name: /^Edit dinner, .*, 18:00$/ })).toBeInTheDocument();
  expect(screen.getByLabelText('Set different seats or admission')).not.toBeChecked();
  fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
  const alert = await screen.findByRole('alert');
  expect(alert).toHaveClass('warning');
  expect(alert).toHaveTextContent('Nothing was saved. Another staff member changed this session while you were editing.');
  expect(within(alert).getByRole('link', { name: 'Seats' })).toBeInTheDocument();
  expect(screen.getByLabelText('Seats')).toHaveValue(130);
  expect(screen.getByText('Changed to 130. It was 250 when you opened this page.')).toBeInTheDocument();
  expect(screen.getByText('Default: 250')).toBeInTheDocument();
});

it('asks for confirmation before it deletes a session', async () => {
  const deletes: string[] = [];
  serve((path, method, body) => {
    if (method === 'POST') { deletes.push(path); expect(body).toMatchObject({ expectedRevision: 1, confirmed: true }); return null; }
    return base()(path, method);
  });
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}?voyage=${voyage.id}`);
  fireEvent.click(await screen.findByRole('button', { name: 'Delete session' }));
  const dialog = screen.getByRole('dialog', { name: 'Delete this session?' });
  expect(dialog).toHaveTextContent('Passengers will no longer see this session. You cannot undo this.');
  expect(within(dialog).getByRole('button', { name: 'Cancel' })).toHaveFocus();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Delete session' }));
  expect(await screen.findByText(/^Session deleted: Dinner/)).toBeInTheDocument();
  expect(deletes).toEqual([`/dining/sessions/${dinner.id}/delete`]);
});

it('locks the schedule of a started session and hides delete', async () => {
  const now = new Date();
  const start = new Date(now.getTime() - 30 * 60_000).toISOString();
  const end = new Date(now.getTime() + 60 * 60_000).toISOString();
  const live = { ...dinner, sessionDate: start.slice(0, 10), localStart: start.slice(11, 16), localEnd: end.slice(11, 16), startsAt: start, endsAt: end };
  serve(path => path.includes('/sessions?') ? { items: [live] } : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}?voyage=${voyage.id}`);
  expect(await screen.findByText(/This session has started\./)).toBeInTheDocument();
  expect(screen.queryByLabelText('Start')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Delete session' })).not.toBeInTheDocument();
  expect(screen.getByLabelText('Set different seats or admission')).toBeEnabled();
});

it('R-03: locks the time while passengers hold places, keeps seats above them, and blocks delete after a reservation', async () => {
  const reserved = { ...dinner, activePlaces: 12, hadReservations: true };
  serve(path => path.includes('/sessions?') ? { items: [reserved] } : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}?voyage=${voyage.id}`);
  expect(await screen.findByText('Passengers have reserved places, so the time cannot change.')).toBeInTheDocument();
  expect(screen.queryByLabelText('Start')).not.toBeInTheDocument();
  expect(screen.getByText('This session has had reservations, so it cannot be deleted.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Delete session' })).not.toBeInTheDocument();
  fireEvent.click(screen.getByLabelText('Set different seats or admission'));
  fireEvent.change(screen.getByLabelText(/^Seats/u), { target: { value: '5' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
  expect((await screen.findAllByText(/Enter 12 or more\. Passengers hold 12 reserved places\./u))[0]).toBeInTheDocument();
});

it('builds booking lists from the default opening time to the session start', () => {
  expect(bookingDates('2026-11-09')).toEqual(['2026-11-07', '2026-11-08', '2026-11-09']);
  const opens = openingTimes('2026-11-09', '2026-11-09', '2026-11-09T17:30');
  expect(opens[0]).toBe('00:00');
  expect(opens.at(-1)).toBe('17:15');
  const closes = closingTimes('2026-11-09', '18:00', '2026-11-07', '2026-11-07T09:00');
  expect(closes[0]).toBe('09:15');
  expect(closes.at(-1)).toBe('23:45');
  expect(closingTimes('2026-11-09', '00:20', '2026-11-08', '2026-11-07T00:00')).toContain('23:50');
});

it('says that passengers cannot book before the voyage starts (Amendment 3)', async () => {
  const planned = { ...voyage, id: '0190f000-0000-7000-8000-0000000000a2', status: 'PLANNED', startDate: tomorrow, endDate: addDays(tomorrow, 4) };
  serve(path => {
    if (path === '/dining/voyages') return { items: [planned] };
    if (path.includes('/sessions?')) return { items: [] };
    return base()(path, 'GET');
  });
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${planned.id}&date=${tomorrow}`);
  fireEvent.change(await screen.findByLabelText('Start'), { target: { value: '18:00' } });
  const note = 'Passengers can book only after the voyage starts and they board.';
  expect(screen.getByText(note)).toBeInTheDocument();
  fireEvent.click(screen.getByLabelText('Set different booking times'));
  expect(screen.getByText(note)).toHaveClass('pre-voyage-hint');
  // Two days after the voyage start, the default opening is on the start date.
  fireEvent.click(screen.getByLabelText('Set different booking times'));
  fireEvent.change(screen.getByLabelText('Date'), { target: { value: addDays(tomorrow, 2) } });
  expect(screen.queryByText(note)).not.toBeInTheDocument();
});

it('R-07: links each session to its read-only reservations when the staff member has reservation access', async () => {
  serve(path => path === '/dining/restaurants' ? { items: [{ ...coral, reservationsAccess: true }, harbor] }
    : path === `/dining/sessions/${dinner.id}/reservations` ? { session: dinner, activePlaces: 3, seatsLeft: 247, items: [{
      id: 'res-1', createdBy: { givenName: 'Ada', surname: 'Fictional' }, manager: { givenName: 'Faye', surname: 'Fictional' }, seats: 3,
      attendees: [{ givenName: 'Ada', surname: 'Fictional', minor: false }, { givenName: 'Faye', surname: 'Fictional', minor: false },
        { givenName: 'Gus', surname: 'Fictional', minor: true }] }] }
      : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${tomorrow}`);
  const link = await screen.findByRole('link', { name: 'Reservations, Dinner, 18:00–19:45' });
  expect(link).toHaveAttribute('href', `#/restaurants/${coral.id}/sessions/${dinner.id}/reservations?voyage=${voyage.id}`);
  cleanup();
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}/reservations?voyage=${voyage.id}`);
  expect(await screen.findByRole('heading', { level: 1, name: 'Dinner, 18:00–19:45' })).toBeInTheDocument();
  expect(screen.getByText(/^(Mon|Tue|Wed|Thu|Fri|Sat|Sun) \d/u)).toHaveClass('venue-sub');
  expect(screen.getByText('Passengers change their own reservations. You can’t change them here.')).toBeInTheDocument();
  const row = screen.getByRole('row', { name: /Faye Fictional/u });
  const attendees = within(row).getAllByRole('listitem').map(item => item.textContent);
  expect(attendees).toEqual(['Ada Fictional', 'Faye Fictional', 'Gus FictionalMinor']);
  expect(row).toHaveTextContent('Created by Ada Fictional');
  expect(screen.getByText('247 of 250')).toBeInTheDocument();
  expect(screen.getByText('Scheduled')).toBeInTheDocument();
});

it('R-07: hides the reservations link without access and explains a denied page', async () => {
  serve(path => path === `/dining/sessions/${dinner.id}/reservations` ? new api.StaffApiError('ACCESS_DENIED', 'No access.', 403) : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${tomorrow}`);
  await screen.findByRole('link', { name: 'Dinner, 18:00–19:45' });
  expect(screen.queryByRole('link', { name: /^Reservations/u })).not.toBeInTheDocument();
  cleanup();
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}/reservations?voyage=${voyage.id}`);
  expect(await screen.findByText('You don’t have access to reservations at this restaurant.', { exact: false })).toBeInTheDocument();
});

it('R-07.1: a staff member with reservation access only reads sessions without edit controls', async () => {
  serve(path => path === '/dining/restaurants' ? { items: [{ ...coral, reservationsAccess: true, sessionsManage: false }] } : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${tomorrow}`);
  expect(await screen.findByRole('link', { name: 'Reservations, Dinner, 18:00–19:45' })).toBeInTheDocument();
  expect(screen.queryByText(/can’t add or change sessions/u)).not.toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'Dinner, 18:00–19:45' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Add session' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Copy this day' })).not.toBeInTheDocument();
  expect(screen.getAllByText('Dinner')).toHaveLength(2);
});

it('R-07.4: staff with reservation access only cannot open the session form or Copy this day', async () => {
  serve(path => path === '/dining/restaurants' ? { items: [{ ...coral, reservationsAccess: true, sessionsManage: false }] } : base()(path, 'GET'));
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${voyage.id}`);
  expect(await screen.findByText('You can’t add or change sessions at this restaurant.', { exact: false })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /save|add session/iu })).not.toBeInTheDocument();
  cleanup();
  show(`#/restaurants/${coral.id}/sessions/${dinner.id}?voyage=${voyage.id}`);
  expect(await screen.findByText('You can’t add or change sessions at this restaurant.', { exact: false })).toBeInTheDocument();
  cleanup();
  show(`#/restaurants/${coral.id}/copy?voyage=${voyage.id}&date=${tomorrow}`);
  expect(await screen.findByText('You can’t copy sessions at this restaurant.', { exact: false })).toBeInTheDocument();
});
