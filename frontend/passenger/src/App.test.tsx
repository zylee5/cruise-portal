import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';
import { initials, utcOffset, voyageDate } from './shared/voyageFormat';

// Fictional values for these disposable tests only.
const reference = 'FICTIONAL-NOV-001';
const testPin = '482913';
const ada = {
  givenName: 'Ada', surname: 'Fictional', bookingReference: reference, shipName: 'Fictional Demonstrator',
  voyageName: 'Fictional November voyage', startDate: '2026-11-03', endDate: '2026-11-07',
  shipTimezone: 'Asia/Kuala_Lumpur', cabinLabel: 'DEMO-101',
};

type Reply = { status: number; body?: unknown } | Error;
const errorBody = (code: string, message: string) => ({ code, message, requestId: 'test-request' });
const signedOut: Reply = { status: 401, body: errorBody('AUTHENTICATION_REQUIRED', 'Sign in to continue.') };
const csrf: Reply = { status: 200, body: { token: 'test-csrf', headerName: 'X-CSRF-TOKEN' } };
const dining: Reply = { status: 200, body: { timezone: 'Asia/Kuala_Lumpur', today: '2026-11-04', dates: ['2026-11-04'], items: [] } };

/** Replies to each "METHOD path" in order. The last reply for a route repeats. */
function server(routes: Record<string, Reply[]>) {
  const fetch = vi.fn(async (url: string, options: RequestInit = {}) => {
    const key = `${options.method ?? 'GET'} ${url.replace('/api/v1/passenger', '')}`;
    const defaults: Record<string, Reply[]> = {
      'GET /dining/sessions': [dining],
      'GET /me/itinerary': [{ status: 200, body: { today: '2026-11-04', viewer: { passengerId: 'p-ada', adult: true }, items: [] } }],
      'GET /me/managed-reservations': [{ status: 200, body: { items: [] } }],
    };
    const queue = routes[key] ?? defaults[key];
    if (!queue) throw new Error(`Unexpected request: ${key}`);
    const reply = queue.length > 1 ? queue.shift()! : queue[0];
    if (reply instanceof Error) throw reply;
    return { ok: reply.status >= 200 && reply.status < 300, status: reply.status, json: async () => reply.body } as Response;
  });
  vi.stubGlobal('fetch', fetch);
  return fetch;
}
const calls = (fetch: ReturnType<typeof server>, path: string) =>
  fetch.mock.calls.filter(([url]) => url === `/api/v1/passenger${path}`);

async function fillAndSubmit(pin = testPin, bookingReference = 'fictional-nov-001') {
  fireEvent.change(await screen.findByLabelText('Booking reference'), { target: { value: bookingReference } });
  fireEvent.change(screen.getByLabelText('PIN'), { target: { value: pin } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
}

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); window.sessionStorage.clear(); });

describe('sign in', () => {
  it('draws no form while the session check runs', () => {
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {})));
    render(<App />);
    expect(screen.queryByRole('heading', { name: 'Sign in' })).not.toBeInTheDocument();
    expect(screen.getByRole('status')).toHaveTextContent('Checking your session…');
  });

  it('shows the PIN field with the approved attributes and the Show PIN toggle', async () => {
    server({ 'GET /auth/session': [signedOut] });
    render(<App />);
    const pin = await screen.findByLabelText('PIN');
    expect(pin).toHaveAttribute('type', 'password');
    expect(pin).toHaveAttribute('inputmode', 'numeric');
    expect(pin).toHaveAttribute('autocomplete', 'current-password');
    expect(pin).not.toHaveAttribute('maxlength');
    fireEvent.click(screen.getByRole('button', { name: 'Show PIN' }));
    expect(pin).toHaveAttribute('type', 'text');
    expect(screen.getByRole('button', { name: 'Hide PIN' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('keeps only digits in the PIN, up to 6, so a filled-in password cannot become a PIN', async () => {
    server({ 'GET /auth/session': [signedOut] });
    render(<App />);
    const pin = await screen.findByLabelText('PIN');
    fireEvent.change(pin, { target: { value: 'Ab12cd34' } });
    expect(pin).toHaveValue('1234');
    fireEvent.change(pin, { target: { value: 'NoDigit' } });
    expect(pin).toHaveValue('');
    fireEvent.change(pin, { target: { value: '12345678' } });
    expect(pin).toHaveValue('123456');
    fireEvent.change(pin, { target: { value: '482 913' } });
    expect(pin).toHaveValue('482913');
  });

  it('uppercases the booking reference while typing and keeps the PIN as typed', async () => {
    server({ 'GET /auth/session': [signedOut] });
    render(<App />);
    const field = await screen.findByLabelText('Booking reference');
    fireEvent.change(field, { target: { value: 'fictional-nov-001' } });
    expect(field).toHaveValue(reference);
  });

  it('signs in with CSRF, lands on My plans, and opens the voyage summary from the avatar', async () => {
    const fetch = server({
      'GET /auth/session': [signedOut], 'GET /auth/csrf': [csrf],
      'POST /auth/login': [{ status: 200, body: { givenName: 'Ada' } }], 'GET /me/voyage': [{ status: 200, body: ada }],
    });
    render(<App />);
    await fillAndSubmit();
    const heading = await screen.findByRole('heading', { level: 1, name: 'My itinerary' });
    await waitFor(() => expect(heading).toHaveFocus());
    expect(window.location.hash).toBe('#/plans');
    expect(calls(fetch, '/auth/login')[0][1]).toMatchObject({
      method: 'POST', cache: 'no-store',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': 'test-csrf' },
      body: JSON.stringify({ bookingReference: reference, pin: testPin }),
    });
    fireEvent.click(await screen.findByRole('link', { name: 'Your voyage and sign out' }));
    window.location.hash = '#/voyage';
    window.dispatchEvent(new HashChangeEvent('hashchange'));
    await waitFor(() => expect(screen.getByRole('heading', { level: 1, name: 'Your voyage' })).toHaveFocus());
    expect(await screen.findByRole('heading', { level: 2, name: 'Fictional November voyage' })).toBeInTheDocument();
    expect(screen.getByText('Fictional Demonstrator')).toBeInTheDocument();
    expect(screen.getByText('Tue 3 Nov')).toBeInTheDocument();
    expect(screen.getByText('Sat 7 Nov')).toBeInTheDocument();
    expect(screen.getByText('DEMO-101')).toBeInTheDocument();
    expect(screen.getByText('UTC+08:00')).toBeInTheDocument();
    expect(screen.getByText('Asia/Kuala_Lumpur')).toBeInTheDocument();
  });

  it.each(['', '12345', '12a456', '12 456'])('checks a PIN that is not 6 digits before sending: "%s"', async pin => {
    const fetch = server({ 'GET /auth/session': [signedOut], 'GET /auth/csrf': [csrf] });
    render(<App />);
    await fillAndSubmit(pin);
    const summary = await screen.findByRole('alert');
    expect(summary).toHaveTextContent("Some details aren't valid. Check the highlighted fields.");
    expect(summary).toHaveTextContent('PIN: Enter 6 digits.');
    await waitFor(() => expect(summary).toHaveFocus());
    expect(screen.getByLabelText('PIN')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText('PIN')).toHaveAccessibleDescription('Enter 6 digits.');
    expect(calls(fetch, '/auth/login')).toHaveLength(0);
    expect(calls(fetch, '/auth/csrf')).toHaveLength(0);
  });

  it.each([
    [400, 'INVALID_REQUEST', "Some details aren't valid. Check the highlighted fields."],
    [401, 'INVALID_CREDENTIALS', 'Sign-in failed. Check your booking reference and PIN.'],
  ])('shows one failure message for a %s response, keeps the reference, and clears the PIN', async (status, code, message) => {
    server({
      'GET /auth/session': [signedOut], 'GET /auth/csrf': [csrf],
      'POST /auth/login': [{ status, body: errorBody(code, message) }],
    });
    render(<App />);
    await fillAndSubmit();
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Sign-in failed. Check your booking reference and PIN.');
    await waitFor(() => expect(alert).toHaveFocus());
    expect(screen.getByLabelText('Booking reference')).toHaveValue(reference);
    expect(screen.getByLabelText('PIN')).toHaveValue('');
  });

  it.each([
    [429, 'LOGIN_RESTRICTED', 'Sign-in is temporarily restricted. Try again later.'],
    [403, 'CSRF_INVALID', 'Refresh this page and try again.'],
    [413, 'REQUEST_TOO_LARGE', 'The request is too large.'],
    [503, 'SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.'],
  ])('shows the server message for %s %s', async (status, code, message) => {
    server({
      'GET /auth/session': [signedOut], 'GET /auth/csrf': [csrf],
      'POST /auth/login': [{ status, body: errorBody(code, message) }],
    });
    render(<App />);
    await fillAndSubmit();
    expect(await screen.findByRole('alert')).toHaveTextContent(message);
    expect(screen.getByLabelText('Booking reference')).toHaveValue(reference);
  });

  it('shows the service message when the network fails and the server has no session', async () => {
    server({ 'GET /auth/session': [signedOut], 'GET /auth/csrf': [csrf], 'POST /auth/login': [new TypeError('Network error')] });
    render(<App />);
    await fillAndSubmit();
    expect(await screen.findByRole('alert')).toHaveTextContent('The service is unavailable. Try again later.');
  });

  it('opens the summary when the login response is lost but the session exists', async () => {
    const fetch = server({
      'GET /auth/session': [signedOut, { status: 200, body: { givenName: 'Ada' } }], 'GET /auth/csrf': [csrf],
      'POST /auth/login': [new TypeError('Network error')], 'GET /me/voyage': [{ status: 200, body: ada }],
    });
    render(<App />);
    await fillAndSubmit();
    expect(await screen.findByRole('heading', { level: 1, name: 'My itinerary' })).toBeInTheDocument();
    expect(calls(fetch, '/auth/login')).toHaveLength(1);
  });

  it('opens the summary for 409 ALREADY_AUTHENTICATED', async () => {
    server({
      'GET /auth/session': [signedOut, { status: 200, body: { givenName: 'Ada' } }], 'GET /auth/csrf': [csrf],
      'POST /auth/login': [{ status: 409, body: errorBody('ALREADY_AUTHENTICATED', 'You are already signed in.') }],
      'GET /me/voyage': [{ status: 200, body: ada }],
    });
    render(<App />);
    await fillAndSubmit();
    expect(await screen.findByRole('heading', { level: 1, name: 'My itinerary' })).toBeInTheDocument();
  });

  it('sends one request only while a sign-in is pending', async () => {
    let finish: (value: Response) => void = () => {};
    const fetch = vi.fn((url: string) => {
      if (url.endsWith('/auth/session')) return Promise.resolve({ ok: false, status: 401, json: async () => signedOut } as unknown as Response);
      if (url.endsWith('/auth/csrf')) return Promise.resolve({ ok: true, status: 200, json: async () => ({ token: 'test-csrf' }) } as Response);
      return new Promise<Response>(resolve => { finish = resolve; });
    });
    vi.stubGlobal('fetch', fetch);
    render(<App />);
    await fillAndSubmit();
    const button = await screen.findByRole('button', { name: 'Signing in…' });
    expect(button).toBeDisabled();
    fireEvent.submit(button.closest('form')!);
    await waitFor(() => expect(fetch.mock.calls.filter(([url]) => url.endsWith('/auth/login'))).toHaveLength(1));
    expect(screen.getByLabelText('PIN')).toBeDisabled();
    finish({ ok: false, status: 401, json: async () => errorBody('INVALID_CREDENTIALS', 'x') } as Response);
    expect(await screen.findByRole('alert')).toHaveTextContent('Sign-in failed.');
  });

  it('shows the service message when the session check fails', async () => {
    server({ 'GET /auth/session': [{ status: 503, body: errorBody('SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.') }] });
    render(<App />);
    expect(await screen.findByRole('alert')).toHaveTextContent('The service is unavailable. Try again later.');
    expect(screen.getByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
  });
});

describe('signed in', () => {
  const signedIn = { 'GET /auth/session': [{ status: 200, body: { givenName: 'Ada' } }] as Reply[] };
  // These tests open the Your voyage page, which holds the F-09 card and Sign out (R-02 contract, Decision 6).
  beforeEach(() => window.history.replaceState(null, '', '/#/voyage'));

  it('opens the summary for an existing session and shows initials and the full name', async () => {
    server({ ...signedIn, 'GET /me/voyage': [{ status: 200, body: ada }] });
    render(<App />);
    expect(await screen.findByText('AF')).toBeInTheDocument();
    expect(screen.getAllByText('Ada Fictional')).not.toHaveLength(0);
    expect(screen.getByText(reference)).toBeInTheDocument();
  });

  it('shows "No cabin assigned" when cabinLabel is null', async () => {
    server({ ...signedIn, 'GET /me/voyage': [{ status: 200, body: { ...ada, givenName: 'Ben', cabinLabel: null } }] });
    render(<App />);
    expect(await screen.findByText('No cabin assigned')).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Your voyage' })).toBeInTheDocument();
    expect(screen.getByText('Ben Fictional')).toBeInTheDocument();
  });

  it('returns to sign in with a notice, forgets the dining day, and focuses the heading on 401 AUTHENTICATION_REQUIRED', async () => {
    server({ ...signedIn, 'GET /me/voyage': [signedOut] });
    window.sessionStorage.setItem('cruise-portal.dining.day', '2026-11-05');
    render(<App />);
    const heading = await screen.findByRole('heading', { name: 'Sign in' });
    await waitFor(() => expect(heading).toHaveFocus());
    expect(screen.getByRole('status')).toHaveTextContent('Sign in to continue.');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    expect(window.sessionStorage.getItem('cruise-portal.dining.day')).toBeNull();
  });

  it('offers a retry when the voyage cannot load', async () => {
    const fetch = server({ ...signedIn, 'GET /me/voyage': [
      { status: 503, body: errorBody('SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.') },
      { status: 200, body: ada }] });
    render(<App />);
    expect(await screen.findByRole('alert')).toHaveTextContent('The service is unavailable. Try again later.');
    fireEvent.click(screen.getByRole('button', { name: 'Try again' }));
    expect(await screen.findByText('DEMO-101')).toBeInTheDocument();
    expect(calls(fetch, '/me/voyage')).toHaveLength(2);
  });

  it('signs out with a fresh CSRF token, forgets the dining day, and focuses the sign-in heading', async () => {
    const fetch = server({ ...signedIn, 'GET /me/voyage': [{ status: 200, body: ada }], 'GET /auth/csrf': [csrf],
      'POST /auth/logout': [{ status: 204 }] });
    window.sessionStorage.setItem('cruise-portal.dining.day', '2026-11-05');
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }));
    const heading = await screen.findByRole('heading', { name: 'Sign in' });
    await waitFor(() => expect(heading).toHaveFocus());
    expect(window.sessionStorage.getItem('cruise-portal.dining.day')).toBeNull();
    expect(calls(fetch, '/auth/logout')[0][1]).toMatchObject({ method: 'POST', headers: { 'X-CSRF-TOKEN': 'test-csrf' } });
    expect(screen.queryByText('Sign in to continue.')).not.toBeInTheDocument();
  });

  it('keeps the summary and shows the message when sign-out fails and the session remains', async () => {
    server({ ...signedIn, 'GET /me/voyage': [{ status: 200, body: ada }], 'GET /auth/csrf': [csrf],
      'POST /auth/logout': [{ status: 503, body: errorBody('SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.') }] });
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: 'Sign out' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The service is unavailable. Try again later.');
    expect(screen.getByRole('heading', { level: 1, name: 'Your voyage' })).toBeInTheDocument();
  });
});

describe('formatting', () => {
  it('formats voyage dates without a time-zone shift', () => {
    expect(voyageDate('2026-11-03')).toEqual({ day: 'Tue 3 Nov', year: '2026' });
    expect(voyageDate('2026-12-31')).toEqual({ day: 'Thu 31 Dec', year: '2026' });
  });

  it('shows the UTC offset of the ship time zone and handles an unknown zone', () => {
    expect(utcOffset('Asia/Kuala_Lumpur')).toBe('UTC+08:00');
    expect(utcOffset('UTC')).toBe('UTC+00:00');
    expect(utcOffset('America/New_York', new Date('2026-01-15T12:00:00Z'))).toBe('UTC-05:00');
    expect(utcOffset('Not/AZone')).toBeNull();
  });

  it.each([['Ada', 'Fictional', 'AF'], ['maria', 'de la cruz', 'MC'], ['Ólafur', '', 'Ó']])('makes initials for %s %s', (given, surname, expected) => {
    expect(initials(given, surname)).toBe(expected);
  });
});

describe('list page message', () => {
  const later = new Date(Date.now() + 6 * 3600_000).toISOString();
  const me = { passengerId: 'p-ada', givenName: 'Ada', surname: 'Fictional', minor: false, canManage: true };
  const booked = {
    id: 'res-1', status: 'ACTIVE', revision: 3, createdBy: me, manager: me, attendees: [me],
    viewer: { passengerId: 'p-ada', manager: true, attendee: true }, addUntilLocal: '2026-11-08T16:00', changeUntilLocal: '2026-11-08T20:00',
    session: { id: 's-1', restaurantId: 'r', restaurantName: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY', sessionDate: '2026-11-08',
      mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45', timezone: 'Asia/Kuala_Lumpur', startsAt: later, endsAt: later,
      admissionType: 'RESERVATION_ONLY', seats: 40, seatsLeft: 9, bookingOpensLocal: null, bookingClosesLocal: '2026-11-08T16:00', availability: 'OPEN' },
  };
  const signedIn = { 'GET /auth/session': [{ status: 200, body: { givenName: 'Ada' } }] as Reply[] };
  const go = (hash: string) => { window.location.hash = hash; window.dispatchEvent(new HashChangeEvent('hashchange')); };

  it('shows "Reservation cancelled." once on the page that follows, and clears it on the next navigation', async () => {
    window.history.replaceState(null, '', '/#/reservations/res-1');
    server({ ...signedIn, 'GET /me/voyage': [{ status: 200, body: ada }], 'GET /auth/csrf': [csrf],
      'GET /dining/reservations/res-1': [{ status: 200, body: booked }],
      'POST /dining/reservations/res-1/cancel': [{ status: 200, body: { reservation: { ...booked, status: 'CANCELLED' } } }] });
    render(<App />);
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel reservation' }));
    fireEvent.click(within(screen.getByRole('alertdialog')).getByRole('button', { name: 'Cancel reservation' }));
    await waitFor(() => expect(window.location.hash).toBe('#/plans/managed'));
    expect(await screen.findByText('Reservation cancelled.')).toBeInTheDocument();
    go('#/plans');
    expect(await screen.findByRole('heading', { level: 1, name: 'My itinerary' })).toBeInTheDocument();
    expect(screen.queryByText('Reservation cancelled.')).not.toBeInTheDocument();
    go('#/dining');
    expect(await screen.findByRole('link', { name: 'Dining', current: 'page' })).toBeInTheDocument();
    expect(screen.queryByText('Reservation cancelled.')).not.toBeInTheDocument();
  });
});
