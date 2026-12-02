import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Restaurants } from '../Restaurants';
import * as api from '../../../shared/staffApi';
import type { EntryPage, ScanResult } from './Entry';

/* D-03-D-05: the Entry page shows server results. The backend decides every rule. */
const restaurantId = '0190f000-0000-7000-8000-0000000000c1';
const sessionId = '0190f000-0000-7000-8000-0000000000d1';
const coral = { id: restaurantId, name: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY', defaultAdmissionType: 'RESERVATION_AND_WALK_IN',
  defaultSeats: 250, revision: 1, attendanceScan: true };
const minutes = (count: number) => new Date(Date.now() + count * 60000).toISOString();
const iris = { givenName: 'Iris', surname: 'Sample', minor: false };
const joel = { givenName: 'Joel', surname: 'Sample', minor: false };
const kai = { givenName: 'Kai', surname: 'Sample', minor: true };
const party = { manager: { givenName: 'Iris', surname: 'Sample' }, size: 3, arrivedCount: 1,
  people: [{ ...iris, state: 'ARRIVED' as const }, { ...joel, state: 'NOT_ARRIVED' as const }, { ...kai, state: 'NOT_ARRIVED' as const }] };

function page(startOffset: number, extra: Partial<EntryPage> = {}): EntryPage {
  return {
    session: { id: sessionId, restaurantId, restaurantName: coral.name, priceType: 'COMPLIMENTARY', sessionDate: '2026-11-08', mealPeriod: 'DINNER',
      localStart: '18:00', localEnd: '19:45', timezone: 'UTC', startsAt: minutes(startOffset), endsAt: minutes(startOffset + 105),
      admissionType: 'RESERVATION_AND_WALK_IN', seats: 250 },
    serverNow: new Date().toISOString(), scanOpensAt: minutes(startOffset - 10), graceEndsAt: minutes(startOffset + 15), lateCutoffAt: minutes(startOffset + 30),
    state: 'OPEN', counts: { entries: 126, reservationEntries: 122, walkInEntries: 4, expected: 90, released: 0, seatsLeft: 34 },
    notArrived: [{ attendeeId: 'a1', person: joel, reservation: party }, { attendeeId: 'a2', person: kai, reservation: party }],
    arrived: [{ person: iris, recordedAt: minutes(-2), admission: 'ON_TIME', lateMinutes: null, reason: null }],
    released: [], ...extra,
  };
}
type Handler = (path: string, method: string, body?: Record<string, unknown>) => unknown;
function serve(handler: Handler) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    if (path === '/dining/restaurants') return { items: [coral] };
    const result = handler(path, method, body as Record<string, unknown>);
    if (result instanceof Error) throw result;
    return result;
  });
}
function show() {
  window.history.replaceState(null, '', `/#/restaurants/${restaurantId}/sessions/${sessionId}/entry`);
  render(<Restaurants permissions={[]} onAuthenticationRequired={() => undefined} />);
}
async function scan(value = 'CC-TESTCARD0000001') {
  fireEvent.change(await screen.findByLabelText('Card credential'), { target: { value } });
  fireEvent.click(screen.getByRole('button', { name: 'Scan' }));
}
afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });

it('records a reserved attendee, clears the card field, and never shows the card value', async () => {
  const spy = serve((path, method) => {
    if (path.endsWith('/entry') && method === 'GET') return page(-5);
    if (path.endsWith('/entry/scan')) return { result: 'ADMITTED', person: iris, admission: 'ON_TIME', lateMinutes: null, placeWasReleased: false,
      mealLimitApplies: false, reservation: party, seatsLeft: 34, recordedAt: minutes(0) } satisfies ScanResult;
    return undefined;
  });
  show();
  expect(await screen.findByRole('heading', { level: 1, name: 'Dinner, 18:00–19:45' })).toBeInTheDocument();
  expect(screen.getByLabelText('Card credential')).toHaveAttribute('type', 'password');
  expect(screen.getByLabelText('Card credential')).toHaveAttribute('autocomplete', 'off');
  await scan();
  expect(await screen.findByText('Admitted with reservation')).toBeInTheDocument();
  expect(screen.getByText('Manages a reservation for 3')).toBeInTheDocument();
  expect(screen.getByText('Joel, not arrived')).toBeInTheDocument();
  expect(screen.getByLabelText('Card credential')).toHaveValue('');
  expect(document.body.textContent).not.toContain('CC-TESTCARD0000001');
  expect(spy).toHaveBeenCalledWith(`/dining/sessions/${sessionId}/entry/scan`, 'POST', { credential: 'CC-TESTCARD0000001' });
});

it('shows the numbers panel, the late-admission line, and no Release buttons before the grace period', async () => {
  serve((path, method) => method === 'GET' && path.endsWith('/entry') ? page(-5) : undefined);
  show();
  const numbers = await screen.findByRole('region', { name: 'Session numbers' });
  expect(within(numbers).getByText('126')).toBeInTheDocument();
  expect(numbers).toHaveTextContent('34 of 250 seats left');
  expect(numbers).toHaveTextContent('Late admission for reservations until');
  expect(numbers).toHaveTextContent(/2\d min left/);
  expect(screen.getByText(/Release opens at/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /Release place/ })).not.toBeInTheDocument();
  expect(screen.queryByRole('link', { name: /Released/ })).not.toBeInTheDocument();
});

it('asks before a walk-in and admits it with the scan ID only', async () => {
  const spy = serve((path, method) => {
    if (path.endsWith('/entry') && method === 'GET') return page(-5);
    if (path.endsWith('/entry/scan')) return { result: 'CAN_ADMIT_WALK_IN', person: { givenName: 'Lena', surname: 'Example', minor: false },
      scanId: 'scan-1', seatsLeft: 34, mealLimitApplies: true } satisfies ScanResult;
    if (path.endsWith('/entry/admit')) return { result: 'ADMITTED', person: { givenName: 'Lena', surname: 'Example', minor: false }, admission: 'WALK_IN',
      lateMinutes: null, placeWasReleased: false, mealLimitApplies: true, reservation: null, seatsLeft: 33, recordedAt: minutes(0) } satisfies ScanResult;
    return undefined;
  });
  show();
  await scan();
  expect(await screen.findByText('Can admit as walk-in')).toBeInTheDocument();
  expect(screen.getByText('No reservation for this session')).toBeInTheDocument();
  expect(screen.getByText('No other dinner today')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Admit as walk-in' }));
  expect(await screen.findByText('Admitted as walk-in')).toBeInTheDocument();
  expect(screen.getByText('Counts as Lena’s complimentary dinner today')).toBeInTheDocument();
  expect(spy).toHaveBeenCalledWith(`/dining/sessions/${sessionId}/entry/admit`, 'POST', { scanId: 'scan-1', reason: null });
});

it.each([
  [{ result: 'CANNOT_ADMIT_WALK_IN', person: { givenName: 'Ada', surname: 'Fictional', minor: false }, reason: 'MEAL_LIMIT',
    conflict: { restaurantName: 'Fictional Coral Dining', sessionDate: '2026-11-08', localStart: '20:00', localEnd: '21:45', kind: 'RESERVATION' } },
    ['Cannot admit as walk-in', 'Reserved at Fictional Coral Dining, 20:00–21:45', 'One complimentary dinner per day']],
  [{ result: 'CANNOT_ADMIT_WALK_IN', person: joel, reason: 'RESERVATION_ONLY', conflict: null }, ['Reservations only for this session']],
  [{ result: 'CANNOT_ADMIT_WALK_IN', person: joel, reason: 'NO_SEATS', conflict: null }, ['All 250 seats are taken']],
  [{ result: 'ALREADY_RECORDED', person: iris, recordedAt: minutes(-3), recordedByName: 'Sam Lee' }, ['Already recorded', 'by Sam Lee']],
  [{ result: 'CARD_NOT_RECOGNISED' }, ['Card not recognised', 'No passenger on this voyage', 'Scan the card again']],
  [{ result: 'CARD_NOT_VALID', person: { givenName: 'Cy', surname: 'Fictional', minor: false } }, ['Card not valid', 'Not active on this voyage']],
  [{ result: 'CANNOT_ADMIT_LATE', person: joel, releasedAt: minutes(-4), reservation: party, reason: 'NO_SEATS', conflict: null }, ['Cannot admit late', 'No seats left']],
  [{ result: 'CANNOT_ADMIT_LATE', person: joel, releasedAt: minutes(-4), reservation: party, reason: 'MEAL_LIMIT',
    conflict: { restaurantName: 'Fictional Harbor Grill', sessionDate: '2026-11-08', localStart: '20:00', localEnd: '21:45', kind: 'RESERVATION' } },
    ['Cannot admit late', 'Reserved at Fictional Harbor Grill, 20:00–21:45', 'One complimentary dinner per day']],
  [{ result: 'CANNOT_ADMIT', person: joel, releasedAt: minutes(-20), reservation: party, reason: 'OVERLAP',
    conflict: { restaurantName: 'Fictional Bistro', sessionDate: '2026-11-08', localStart: '18:30', localEnd: '20:00', kind: 'ENTRY' } },
    ['Cannot admit', 'Entered Fictional Bistro, 18:30–20:00', 'Overlaps this session']],
] as [ScanResult, string[]][])('shows the %# refusal or notice without actions', async (result, texts) => {
  serve((path, method) => method === 'GET' ? page(-5) : path.endsWith('/entry/scan') ? result : undefined);
  show();
  await scan();
  for (const text of texts) expect(await screen.findByText(text, { exact: false })).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /Admit/ })).not.toBeInTheDocument();
});

it('releases one place after a confirmation and names the people who keep their places', async () => {
  let released = false;
  const spy = serve((path, method) => {
    if (path.endsWith('/entry') && method === 'GET') return released
      ? page(-22, { notArrived: [{ attendeeId: 'a2', person: kai, reservation: party }], counts: { ...page(-22).counts, released: 1, seatsLeft: 35 } }) : page(-22);
    if (path.endsWith('/entry/release')) { released = true; return { releasedAt: minutes(0) }; }
    return undefined;
  });
  show();
  fireEvent.click(await screen.findByRole('button', { name: 'Release place, Joel Sample' }));
  const dialog = await screen.findByRole('dialog', { name: 'Release Joel Sample’s place?' });
  expect(dialog).toHaveTextContent('Iris and Kai keep their places');
  expect(dialog).toHaveTextContent('Joel and Iris see the release on their reservation');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Release place' }));
  expect(await screen.findByText('Joel Sample’s place released')).toBeInTheDocument();
  const call = spy.mock.calls.find(([path]) => path.endsWith('/entry/release'))!;
  expect(call[2]).toMatchObject({ attendeeId: 'a1', mutationId: expect.any(String) });
  expect(screen.getByRole('link', { name: /Released/ })).toHaveTextContent('1');
});

it('admits as an exception after the cutoff with an optional reason', async () => {
  const spy = serve((path, method) => {
    if (path.endsWith('/entry') && method === 'GET') return page(-41);
    if (path.endsWith('/entry/scan')) return { result: 'CAN_ADMIT_EXCEPTION', person: joel, scanId: 'scan-2', placeHeld: false, releasedAt: minutes(-18),
      seatsLeft: 32, reservation: party } satisfies ScanResult;
    if (path.endsWith('/entry/admit')) return { result: 'ADMITTED', person: joel, admission: 'EXCEPTION', lateMinutes: 41, placeWasReleased: true,
      mealLimitApplies: false, reservation: null, seatsLeft: 31, recordedAt: minutes(0) } satisfies ScanResult;
    return undefined;
  });
  show();
  expect(await screen.findByRole('region', { name: 'Session numbers' })).toHaveTextContent('Late admission closed at');
  await scan();
  fireEvent.click(await screen.findByRole('button', { name: 'Admit as exception' }));
  const dialog = await screen.findByRole('dialog', { name: 'Admit Joel Sample as an exception' });
  expect(dialog).toHaveTextContent('Uses 1 of 32 seats left');
  fireEvent.change(within(dialog).getByLabelText(/Reason/), { target: { value: 'Spa appointment overran' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Admit as exception' }));
  expect(await screen.findByText('Admitted as exception')).toBeInTheDocument();
  expect(spy).toHaveBeenCalledWith(`/dining/sessions/${sessionId}/entry/admit`, 'POST', { scanId: 'scan-2', reason: 'Spa appointment overran' });
});

it('shows a walk-in-only session with the Arrived list and a plain seat meter', async () => {
  const walkIn = page(-10);
  walkIn.session.admissionType = 'WALK_IN_ONLY';
  walkIn.notArrived = [];
  serve((path, method) => method === 'GET' && path.endsWith('/entry') ? walkIn : undefined);
  show();
  const numbers = await screen.findByRole('region', { name: 'Session numbers' });
  expect(numbers).toHaveTextContent('Walk-in only');
  expect(numbers).not.toHaveTextContent('Late admission');
  expect(screen.queryByRole('link', { name: /Not arrived/ })).not.toBeInTheDocument();
  expect(screen.getByRole('link', { name: /Arrived/ })).toHaveAttribute('aria-current', 'page');
});

it('shows Entry history with no scanner after the session ends', async () => {
  serve((path, method) => method === 'GET' && path.endsWith('/entry') ? page(-200, { state: 'CLOSED' }) : undefined);
  show();
  expect(await screen.findByText(/Scanning is closed/)).toBeInTheDocument();
  expect(screen.queryByLabelText('Card credential')).not.toBeInTheDocument();
  expect(screen.getByRole('navigation', { name: 'Breadcrumb' })).toHaveTextContent('Entry history');
});

it('shows a no-access card when the server denies the page', async () => {
  serve(() => new api.StaffApiError('ACCESS_DENIED', 'Access denied', 403));
  show();
  expect(await screen.findByRole('heading', { name: 'You can’t record entry here' })).toBeInTheDocument();
  await waitFor(() => expect(screen.queryByLabelText('Card credential')).not.toBeInTheDocument());
});

it('shows a failed load as one load-error line', async () => {
  serve(() => new api.StaffApiError('SERVICE_UNAVAILABLE', 'The service is unavailable.', 503));
  show();
  const alert = await screen.findByRole('alert');
  expect(alert).toHaveTextContent('The entry page could not load. Try again later.');
  expect(alert.closest('.load-error')?.querySelector('svg.ico')).not.toBeNull();
});
