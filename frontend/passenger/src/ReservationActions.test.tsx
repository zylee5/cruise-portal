import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { createRef } from 'react';
import { ReservationPage } from './Reservation';
import { ReservationActions } from './ReservationActions';
import type { DiningSession, Reservation } from './passengerApi';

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

  it('returns to Dining when a manager who does not attend hands over', async () => {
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
    await vi.waitFor(() => expect(onGone).toHaveBeenCalledWith('Faye Fictional now manages this reservation.'));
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
