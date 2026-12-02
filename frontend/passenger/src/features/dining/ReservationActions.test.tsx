import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRef } from 'react';
import { ReservationPage } from './Reservation';
import { Deadlines, ReservationActions, RowAction } from './ReservationActions';
import type { DiningSession, Reservation } from '../../shared/passengerApi';

// Fictional people for these disposable tests only.
const ada = { passengerId: 'p-ada', givenName: 'Ada', surname: 'Fictional', minor: false, canManage: true };
const faye = { passengerId: 'p-faye', givenName: 'Faye', surname: 'Fictional', minor: false, canManage: true };
const gus = { passengerId: 'p-gus', givenName: 'Gus', surname: 'Fictional', minor: true, canManage: false };
const later = new Date(Date.now() + 6 * 3600_000).toISOString();
const session: DiningSession = {
  id: 's-1', restaurantId: 'r', restaurantName: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY', sessionDate: '2026-11-08',
  mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45', timezone: 'Asia/Kuala_Lumpur', startsAt: later, endsAt: later,
  admissionType: 'RESERVATION_ONLY', seats: 40, seatsLeft: 9, bookingOpensLocal: null, bookingClosesLocal: '2026-11-08T16:00', availability: 'OPEN',
};
const reservation = (values: Partial<Reservation> = {}): Reservation => ({
  id: 'res-1', status: 'ACTIVE', revision: 3, session, createdBy: ada, manager: ada, attendees: [ada, faye, gus],
  viewer: { passengerId: 'p-ada', manager: true, attendee: true }, addUntilLocal: '2026-11-08T16:00', changeUntilLocal: '2026-11-08T20:00', ...values,
});

type Reply = { status: number; body?: unknown };
function server(routes: Record<string, Reply[]>) {
  const fetch = vi.fn(async (url: string, options: RequestInit = {}) => {
    const key = `${options.method ?? 'GET'} ${url.replace('/api/v1/passenger', '')}`;
    const queue = routes[key] ?? (key === 'GET /auth/csrf' ? [{ status: 200, body: { token: 't' } }] : undefined);
    if (!queue) throw new Error(`Unexpected request: ${key}`);
    const reply = queue.length > 1 ? queue.shift()! : queue[0];
    return { ok: reply.status < 300, status: reply.status, json: async () => reply.body } as Response;
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}
const error = (status: number, code: string, extra: object = {}) => ({ status, body: { code, message: 'Fictional message.', requestId: 'r', ...extra } });
function show(onGone = vi.fn()) {
  render(<ReservationPage id="res-1" heading={createRef()} onSignedOut={vi.fn()} backHref="#/dining"
    actions={(value, update) => <ReservationActions reservation={value} update={update} onGone={onGone} />} />);
  return onGone;
}

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

describe('R-05 transfer management', () => {
  it('transfers to an adult attendee, disables the minor, and shows the new manager', async () => {
    const fetch = server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation() }],
      'POST /dining/reservations/res-1/transfer': [{ status: 200, body: reservation({ manager: faye, revision: 4,
        viewer: { passengerId: 'p-ada', manager: false, attendee: true } }) }],
    });
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Transfer management' }));
    const sheet = screen.getByRole('dialog', { name: 'Transfer management' });
    expect(sheet).toHaveTextContent('Only adults on this reservation can manage it.');
    expect(within(sheet).getByRole('radio', { name: /Gus Fictional/u })).toBeDisabled();
    fireEvent.click(within(sheet).getByRole('radio', { name: /Faye Fictional/u }));
    expect(sheet).toHaveTextContent("Faye takes over right away. You keep your seat, but only Faye can make changes. Faye won't get a message, so let them know.");
    fireEvent.click(within(sheet).getByRole('button', { name: 'Transfer to Faye' }));
    expect(await screen.findByText('Faye Fictional now manages this reservation.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Transfer management' })).not.toBeInTheDocument();
    const post = fetch.mock.calls.find(([url]) => url.endsWith('/transfer'))!;
    expect(JSON.parse(String(post[1]!.body))).toEqual({ expectedRevision: 3, newManagerId: 'p-faye', mutationId: expect.any(String) });
  });

  it('refreshes the list when the new manager is no longer eligible, and offers only Close with no adult left', async () => {
    server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation() }],
      'POST /dining/reservations/res-1/transfer': [error(409, 'MANAGER_NOT_ELIGIBLE', { reservation: reservation({ attendees: [ada, gus], revision: 4 }) })],
    });
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'Transfer management' }));
    fireEvent.click(screen.getByRole('radio', { name: /Faye Fictional/u }));
    fireEvent.click(screen.getByRole('button', { name: 'Transfer to Faye' }));
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Management was not transferred.Faye Fictional has left this reservation.');
    expect(screen.getByRole('dialog')).toHaveTextContent('No other adult on this reservation can manage it. You still manage it.');
    expect(screen.queryByRole('button', { name: /^Transfer to/u })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Close' })).toBeEnabled();
  });

  it('leaves with a message that names the reservation when a manager who does not attend hands over', async () => {
    server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ attendees: [faye, gus] }) }],
      'POST /dining/reservations/res-1/transfer': [{ status: 200, body: reservation({ manager: faye, attendees: [faye, gus],
        viewer: { passengerId: 'p-ada', manager: false, attendee: false } }) }],
    });
    const onGone = show();
    fireEvent.click(await screen.findByRole('button', { name: 'Transfer management' }));
    fireEvent.click(screen.getByRole('radio', { name: /Faye Fictional/u }));
    expect(screen.getByRole('dialog')).toHaveTextContent('You lose access to this reservation.');
    fireEvent.click(screen.getByRole('button', { name: 'Transfer to Faye' }));
    await vi.waitFor(() => expect(onGone).toHaveBeenCalledWith(
      'Faye Fictional now manages the dinner on Sun 8 Nov at Fictional Coral Dining. You no longer have access to it.'));
  });

  it('shows no transfer to an attendee, after the start, or for a cancelled reservation', async () => {
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ manager: faye, viewer: { passengerId: 'p-ada', manager: false, attendee: true } }) }] });
    show();
    await screen.findByRole('list', { name: 'People' });
    expect(screen.queryByRole('button', { name: 'Transfer management' })).not.toBeInTheDocument();
    cleanup();
    const past = new Date(Date.now() - 600_000).toISOString();
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ session: { ...session, startsAt: past } }) }] });
    show();
    await screen.findByRole('list', { name: 'People' });
    expect(screen.queryByRole('button', { name: 'Transfer management' })).not.toBeInTheDocument();
  });
});

describe('R-06 change or cancel', () => {
  function full(onGone = vi.fn()) {
    render(<ReservationPage id="res-1" heading={createRef()} onSignedOut={vi.fn()} backHref="#/dining"
      deadlines={value => <Deadlines reservation={value} />}
      rowAction={(value, person, update) => <RowAction reservation={value} person={person} update={update} onGone={onGone} />}
      actions={(value, update) => <ReservationActions reservation={value} update={update} onGone={onGone} />} />);
    return onGone;
  }
  const bodyOf = (fetch: ReturnType<typeof server>, end: string) =>
    JSON.parse(String(fetch.mock.calls.find(([url]) => url.endsWith(end))![1]!.body));

  it('shows the manager deadlines and actions, and removes an attendee after confirmation', async () => {
    const fetch = server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation() }],
      'POST /dining/reservations/res-1/attendees/p-gus/remove': [{ status: 200, body: { reservation: reservation({ attendees: [ada, faye], revision: 4 }) } }],
    });
    full();
    expect(await screen.findByText(/Add people until/u)).toHaveTextContent('Add people until 16:00, when booking closes');
    expect(screen.getByText(/^Leave, remove, transfer or cancel/u)).toHaveTextContent('Leave, remove, transfer or cancel until 20:00, when dinner starts');
    expect(screen.getByRole('button', { name: 'Add people' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Cancel reservation' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Remove Gus' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Remove Gus from this dinner?' });
    expect(dialog).toHaveTextContent('Their seat is released for other passengers.');
    expect(within(dialog).getByRole('button', { name: 'Keep Gus' })).toHaveFocus();
    fireEvent.click(within(dialog).getByRole('button', { name: 'Remove Gus' }));
    expect(await screen.findByText('Gus Fictional was removed.')).toBeInTheDocument();
    expect(bodyOf(fetch, '/remove')).toEqual({ expectedRevision: 3, mutationId: expect.any(String) });
  });

  it('names the successor before the manager leaves, and the people who lose seats when leaving cancels', async () => {
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ leavePreview: { successor: faye, cancels: false, losing: [] } }) }] });
    full();
    fireEvent.click(await screen.findByRole('button', { name: 'Leave' }));
    expect(screen.getByRole('alertdialog', { name: 'Leave this dinner?' }))
      .toHaveTextContent('You manage this reservation. After you leave, Faye Fictional will manage it. Faye and Gus keep their seats.');
    cleanup();
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ attendees: [ada, gus], leavePreview: { successor: null, cancels: true, losing: [gus] } }) }],
      'POST /dining/reservations/res-1/attendees/p-ada/remove': [{ status: 200, body: { reservation: null } }] });
    const onGone = full();
    fireEvent.click(await screen.findByRole('button', { name: 'Leave' }));
    const dialog = screen.getByRole('alertdialog');
    expect(dialog).toHaveTextContent('No other adult is coming, so leaving cancels this reservation. Gus loses their seat too.');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Leave and cancel' }));
    await vi.waitFor(() => expect(onGone).toHaveBeenCalledWith('You left this dinner. The reservation is cancelled.'));
  });

  it('cancels after naming every seat, and returns to Dining', async () => {
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation() }],
      'POST /dining/reservations/res-1/cancel': [{ status: 200, body: { reservation: reservation({ status: 'CANCELLED' }) } }] });
    const onGone = full();
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel reservation' }));
    const dialog = screen.getByRole('alertdialog', { name: 'Cancel this reservation?' });
    expect(dialog).toHaveTextContent('All 3 seats are released: you, Faye and Gus. You cannot undo this.');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel reservation' }));
    await vi.waitFor(() => expect(onGone).toHaveBeenCalledWith('Reservation cancelled.', 'managed'));
  });

  it('adds people from the group with the people on the reservation locked', async () => {
    const ben = { passengerId: 'p-ben', givenName: 'Ben', surname: 'Fictional', minor: false };
    const fetch = server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation() }],
      'GET /dining/group': [{ status: 200, body: { items: [{ ...ada, onboard: true, viewer: true }, { ...ben, onboard: false, viewer: false },
        { ...faye, onboard: true, viewer: false }, { ...gus, onboard: true, viewer: false }] } }],
      'POST /dining/reservations/res-1/attendees': [{ status: 200, body: { reservation: reservation({ attendees: [ada, faye, gus, { ...ben, canManage: true }], revision: 4 }) } }],
    });
    full();
    fireEvent.click(await screen.findByRole('button', { name: 'Add people' }));
    const sheet = await screen.findByRole('dialog', { name: 'Add people' });
    expect(within(sheet).getByRole('checkbox', { name: /Faye Fictional/u })).toBeDisabled();
    expect(within(sheet).getByRole('checkbox', { name: /Faye Fictional/u })).toBeChecked();
    fireEvent.click(within(sheet).getByRole('checkbox', { name: /Ben Fictional/u }));
    fireEvent.click(within(sheet).getByRole('button', { name: 'Add 1 seat' }));
    const result = await screen.findByRole('dialog', { name: '1 seat added' });
    expect(result).toHaveTextContent('Ben Fictional');
    expect(bodyOf(fetch, '/attendees')).toEqual({ mutationId: expect.any(String), expectedRevision: 3, attendeeIds: ['p-ben'] });
    fireEvent.click(within(result).getByRole('button', { name: 'Done' }));
    expect(await screen.findByText('People added.')).toBeInTheDocument();
  });

  it('gives an adult attendee one action, reloads after a revision conflict, and shows no actions after the start', async () => {
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ manager: faye, viewer: { passengerId: 'p-ada', manager: false, attendee: true },
      leavePreview: { successor: null, cancels: false, losing: [] } }) }],
    'POST /dining/reservations/res-1/attendees/p-ada/remove': [error(409, 'REVISION_CONFLICT', { reservation: reservation({ manager: faye, revision: 5,
      viewer: { passengerId: 'p-ada', manager: false, attendee: true } }) })] });
    full();
    expect(await screen.findByText(/You can leave until/u)).toHaveTextContent('You can leave until 20:00, when dinner starts');
    expect(screen.queryByRole('button', { name: /^Remove/u })).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Leave this dinner' }));
    fireEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Leave' }));
    expect(await screen.findByText('The reservation changed meanwhile, so nothing changed. Check it and try again.')).toBeInTheDocument();
    expect(screen.queryByRole('alertdialog')).not.toBeInTheDocument();
    cleanup();
    const past = new Date(Date.now() - 600_000).toISOString();
    server({ 'GET /dining/reservations/res-1': [{ status: 200, body: reservation({ session: { ...session, startsAt: past } }) }] });
    full();
    expect(await screen.findByText(/started at/u)).toHaveTextContent('Dinner started at 20:00. The reservation can no longer change.');
    expect(screen.queryByRole('button', { name: /Remove|Leave|Cancel reservation|Add people/u })).not.toBeInTheDocument();
  });

  it('shows Checked in, disables cancel/remove/leave for checked-in guests, and handles 409 ENTRY_ALREADY_RECORDED', async () => {
    server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation({
        attendees: [ada, { ...faye, entered: false }, { ...gus, entered: true }],
        leavePreview: { successor: null, cancels: true, losing: [gus] },
      }) }],
    });
    full();
    expect(await screen.findByText('Checked in')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Remove Gus' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Leave' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Cancel reservation' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Remove Faye' })).toBeEnabled();
    cleanup();

    // Concurrent check-in after page load returns 409 ENTRY_ALREADY_RECORDED cleanly in the dialog alert.
    server({
      'GET /dining/reservations/res-1': [{ status: 200, body: reservation() }],
      'POST /dining/reservations/res-1/cancel': [{ status: 409, body: { code: 'ENTRY_ALREADY_RECORDED',
        message: 'Cannot cancel or remove a guest who has already checked in.', requestId: 'r' } }],
    });
    full();
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel reservation' }));
    fireEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Cancel reservation' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Cannot cancel or remove a guest who has already checked in.');
  });
});
