import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Restaurants } from '../Restaurants';
import * as api from '../../../shared/staffApi';
import { addDays, defaultCloses, formatDay, shipToday } from '../diningModel';
import type { Session } from '../diningModel';
import { copyNotice, itemsForDates, listText, relativeBooking, repeatNotice, shiftBooking } from './diningBatch';
import type { BatchItem, BatchResult } from './diningBatch';

// R-01.1. The voyage uses UTC so the test dates match the browser calculations.
const auth = () => undefined;
const coral = { id: '0190f000-0000-7000-8000-0000000000c1', name: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY',
  defaultAdmissionType: 'RESERVATION_AND_WALK_IN', defaultSeats: 250, revision: 2 };
const today = shipToday('UTC');
const tomorrow = addDays(today, 1);
const voyage = { id: '0190f000-0000-7000-8000-0000000000a1', name: 'Fictional November voyage', startDate: addDays(today, -1),
  endDate: addDays(today, 3), status: 'ACTIVE', shipTimezone: 'UTC' };
const completed = { ...voyage, id: '0190f000-0000-7000-8000-0000000000a0', name: 'Fictional October voyage', status: 'COMPLETED',
  startDate: addDays(today, -30), endDate: addDays(today, -26) };
function session(id: string, date: string, mealPeriod: Session['mealPeriod'], localStart: string, localEnd: string, extra: Partial<Session> = {}): Session {
  return { id, restaurantId: coral.id, voyageId: voyage.id, sessionDate: date, mealPeriod, localStart, localEnd, timezone: 'UTC',
    startsAt: `${date}T${localStart}:00Z`, endsAt: `${date}T${localEnd}:00Z`, seats: 250, admissionType: 'RESERVATION_AND_WALK_IN',
    bookingOpensLocal: null, bookingClosesLocal: null, effectiveBookingOpensLocal: `${addDays(date, -2)}T00:00`,
    effectiveBookingClosesLocal: defaultCloses(date, localStart), editable: true, revision: 1, activePlaces: 0, hadReservations: false, ...extra };
}
const lunch = session('0190f000-0000-7000-8000-0000000000d1', tomorrow, 'LUNCH', '12:00', '14:00');
const dinner = session('0190f000-0000-7000-8000-0000000000d2', tomorrow, 'DINNER', '20:00', '21:45', {
  seats: 120, admissionType: 'RESERVATION_ONLY', bookingOpensLocal: `${today}T10:00`, bookingClosesLocal: `${tomorrow}T16:00`,
  effectiveBookingOpensLocal: `${today}T10:00`, effectiveBookingClosesLocal: `${tomorrow}T16:00` });

type Call = { path: string; method: string; body?: Record<string, unknown> };
function serve(handler: (call: Call) => unknown, sessions: Session[] = [lunch, dinner]) {
  const calls: Call[] = [];
  vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    const call = { path, method, body: body as Record<string, unknown> };
    calls.push(call);
    const custom = handler(call);
    if (custom instanceof Error) throw custom;
    if (custom !== undefined) return custom;
    if (path === '/dining/restaurants') return { items: [coral] };
    if (path === '/dining/voyages') return { items: [voyage, completed] };
    if (path.includes(`voyageId=${voyage.id}`)) return { items: sessions };
    if (path.includes(`voyageId=${completed.id}`)) return { items: [{ ...lunch, voyageId: completed.id, sessionDate: completed.startDate, editable: false }] };
    return undefined;
  });
  return calls;
}
/** A preview or create answer: every item is added, except the indexes in `skip`. */
const answer = (items: unknown[], outcome: 'ADD' | 'ADDED', skip: number[] = []) => ({
  items: items.map((item, index) => skip.includes(index)
    ? { index, outcome: 'SKIPPED', reason: 'SESSION_OVERLAP', conflict: { mealPeriod: 'DINNER', localStart: '18:30', localEnd: '20:00' }, session: null }
    : { index, outcome, reason: null, conflict: null,
      session: outcome === 'ADDED' ? session(`0190f000-0000-7000-8000-00000000e00${index}`, (item as BatchItem).sessionDate, 'DINNER', '18:00', '19:45') : null }),
});
function show(hash: string) {
  window.history.replaceState(null, '', `/${hash}`);
  render(<Restaurants permissions={[]} onAuthenticationRequired={auth} />);
}
afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });

it('moves custom booking times with each date and builds the result messages', () => {
  expect(shiftBooking('2026-11-07T10:00', '2026-11-08', '2026-11-10')).toBe('2026-11-09T10:00');
  expect(shiftBooking(null, '2026-11-08', '2026-11-10')).toBeNull();
  expect(relativeBooking({ sessionDate: '2026-11-08', bookingOpensLocal: '2026-11-07T10:00', bookingClosesLocal: '2026-11-08T16:00' }))
    .toBe('opens 1 day before at 10:00, closes on the session date at 16:00');
  expect(listText(['A', 'B', 'C'])).toBe('A, B, and C');
  const source: BatchItem = { sessionDate: '2026-11-09', mealPeriod: 'DINNER', localStart: '18:00', localEnd: '19:45', seats: 250,
    admissionType: 'RESERVATION_ONLY', bookingOpensLocal: null, bookingClosesLocal: '2026-11-09T16:00' };
  const items = itemsForDates(source, ['2026-11-08', '2026-11-09', '2026-11-10']);
  expect(items.map(item => item.bookingClosesLocal)).toEqual(['2026-11-08T16:00', '2026-11-09T16:00', '2026-11-10T16:00']);
  const results = answer(items, 'ADDED', [0]).items as BatchResult[];
  const notice = repeatNotice(items, results);
  expect(notice.message).toBe(`2 dinner sessions added: ${formatDay('2026-11-09')} and ${formatDay('2026-11-10')}.`);
  expect(notice.details).toEqual([`Skipped ${formatDay('2026-11-08')}: overlaps dinner 18:30–20:00.`]);
  expect(notice.added).toHaveLength(2);
  expect(copyNotice('2026-11-07', items, results).details).toEqual([`Skipped on ${formatDay('2026-11-08')}: Dinner 18:00–19:45 overlaps a session that exists.`]);
  const started = [{ ...results[0], reason: 'SESSION_STARTED' }, { ...results[0], index: 1, outcome: 'SKIPPED', reason: 'SESSION_OVERLAP' }] as BatchResult[];
  const sameDay = [items[0], { ...items[0], mealPeriod: 'LUNCH', localStart: '12:00', localEnd: '14:00' }] as BatchItem[];
  expect(copyNotice('2026-11-07', sameDay, started).details).toEqual([`Skipped on ${formatDay('2026-11-08')}: Lunch 12:00–14:00 `
    + '(overlaps dinner 18:30–20:00) and Dinner 18:00–19:45 (the start time has passed).']);
});

it('repeats a new session on other dates after a review, and marks the added rows', async () => {
  const calls = serve(({ path, body }) => {
    if (path.endsWith('/batch-preview')) return answer(body!.items as unknown[], 'ADD', [0]);
    if (path.endsWith('/sessions/batch')) return answer(body!.items as unknown[], 'ADDED', [0]);
    return undefined;
  }, []);
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${voyage.id}&date=${tomorrow}`);
  fireEvent.change(await screen.findByLabelText('Start'), { target: { value: '18:00' } });
  fireEvent.change(screen.getByLabelText('End'), { target: { value: '19:45' } });
  fireEvent.click(screen.getByLabelText('Dinner'));
  fireEvent.click(screen.getByLabelText('Also add this session on other dates'));
  const cards = within(screen.getByRole('list', { name: 'Other dates' }));
  // The main date is a locked card labelled "Included". Past dates are not listed.
  const main = cards.getByLabelText(new RegExp(`${formatDay(tomorrow)}Included`));
  expect(main).toBeChecked();
  expect(main).toBeDisabled();
  expect(cards.getByLabelText(new RegExp(`${formatDay(today)}Today`))).not.toBeChecked();
  expect(cards.queryByLabelText(new RegExp(formatDay(voyage.startDate)))).toBeNull();
  expect(screen.getByRole('button', { name: 'Add session' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Select all' }));
  expect(screen.getByText('4 sessions in total')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Review 4 sessions' }));

  const dialog = await screen.findByRole('dialog', { name: 'Review dinner, 18:00–19:45' });
  const preview = calls.find(call => call.path.endsWith('/batch-preview'))!;
  expect((preview.body!.items as BatchItem[]).map(item => item.sessionDate)).toEqual([today, tomorrow, addDays(today, 2), addDays(today, 3)]);
  expect(preview.body).toMatchObject({ voyageId: voyage.id });
  expect(preview.body).not.toHaveProperty('mutationId');
  expect(within(dialog).getByText('Seats').nextElementSibling).toHaveTextContent('250');
  expect(within(dialog).getByText('1 date is skipped. See the reason in the list.')).toBeInTheDocument();
  expect(within(dialog).getByText('Overlaps Dinner 18:30–20:00')).toBeInTheDocument();
  expect(within(dialog).queryByRole('columnheader', { name: 'Session' })).toBeNull();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Add 3 sessions' }));

  expect(await screen.findByText(new RegExp(`^3 dinner sessions added: ${formatDay(tomorrow)}`))).toBeInTheDocument();
  const skipLine = screen.getByText(`Skipped ${formatDay(today)}:`).closest('p');
  expect(skipLine).toHaveClass('skips');
  expect(skipLine).toHaveTextContent(`Skipped ${formatDay(today)}: overlaps dinner 18:30–20:00.`);
  const create = calls.find(call => call.path.endsWith('/sessions/batch'))!;
  expect(create.body!.mutationId).toEqual(expect.any(String));
  expect(window.location.hash).toBe(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${tomorrow}`);
});

it('disables the add button when the review skips every date', async () => {
  serve(({ path, body }) => path.endsWith('/batch-preview')
    ? answer(body!.items as unknown[], 'ADD', (body!.items as unknown[]).map((_, index) => index)) : undefined, []);
  show(`#/restaurants/${coral.id}/sessions/new?voyage=${voyage.id}&date=${tomorrow}`);
  fireEvent.change(await screen.findByLabelText('Start'), { target: { value: '18:00' } });
  fireEvent.change(screen.getByLabelText('End'), { target: { value: '19:45' } });
  fireEvent.click(screen.getByLabelText('Dinner'));
  fireEvent.click(screen.getByLabelText('Also add this session on other dates'));
  fireEvent.click(within(screen.getByRole('list', { name: 'Other dates' })).getByLabelText(formatDay(addDays(today, 2))));
  fireEvent.click(screen.getByRole('button', { name: 'Review 2 sessions' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByRole('button', { name: 'Nothing to add' })).toBeDisabled();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Back' }));
  expect(screen.queryByRole('dialog')).toBeNull();
});

it('does not offer other dates on the Edit session page', async () => {
  serve(() => undefined);
  show(`#/restaurants/${coral.id}/sessions/${lunch.id}?voyage=${voyage.id}`);
  expect(await screen.findByRole('heading', { level: 1, name: /^Edit lunch/ })).toBeInTheDocument();
  expect(screen.queryByText('Also add this session on other dates')).toBeNull();
});

it('shows Copy this day only for a date with sessions on a voyage that can take copies', async () => {
  serve(() => undefined);
  show(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${tomorrow}`);
  expect(await screen.findByRole('button', { name: 'Copy this day' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Go to today' }));
  expect(screen.queryByRole('button', { name: 'Copy this day' })).toBeNull();
  fireEvent.change(screen.getByLabelText('Voyage'), { target: { value: completed.id } });
  expect(await screen.findByText('This voyage is completed. Its sessions are read-only.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Copy this day' })).toBeNull();
});

it('copies the selected sessions of one date to other dates after a review', async () => {
  const calls = serve(({ path, body }) => {
    if (path.endsWith('/batch-preview')) return answer(body!.items as unknown[], 'ADD', [1]);
    if (path.endsWith('/sessions/batch')) return answer(body!.items as unknown[], 'ADDED', [1]);
    return undefined;
  });
  show(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${tomorrow}`);
  fireEvent.click(await screen.findByRole('button', { name: 'Copy this day' }));
  expect(await screen.findByRole('heading', { level: 1, name: `Copy sessions from ${formatDay(tomorrow)}` })).toBeInTheDocument();
  // Sessions and target dates start selected. The source date is not a target.
  expect(screen.getByLabelText(/^Lunch, 12:00–14:00/)).toBeChecked();
  expect(screen.getByText(/Custom booking times: opens 1 day before at 10:00, closes on the session date at 16:00/)).toBeInTheDocument();
  const targets = within(screen.getByRole('list', { name: 'Copy to' }));
  expect(targets.queryByLabelText(formatDay(tomorrow))).toBeNull();
  expect(screen.getByText('6 copies')).toBeInTheDocument();
  fireEvent.click(targets.getByLabelText(new RegExp(`${formatDay(today)}Today`)));
  expect(screen.getByText('4 copies')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
  expect(screen.getByRole('button', { name: 'Review 0 copies' })).toBeDisabled();
  fireEvent.click(screen.getByRole('button', { name: 'Select all' }));
  fireEvent.click(screen.getByLabelText(/^Lunch, 12:00–14:00/));
  fireEvent.click(screen.getByRole('button', { name: 'Review 3 copies' }));

  const dialog = await screen.findByRole('dialog', { name: `Review copies from ${formatDay(tomorrow)}` });
  const items = calls.find(call => call.path.endsWith('/batch-preview'))!.body!.items as BatchItem[];
  expect(items.map(item => item.sessionDate)).toEqual([today, addDays(today, 2), addDays(today, 3)]);
  expect(items[1]).toMatchObject({ mealPeriod: 'DINNER', seats: 120, admissionType: 'RESERVATION_ONLY',
    bookingOpensLocal: `${tomorrow}T10:00`, bookingClosesLocal: `${addDays(today, 2)}T16:00` });
  expect(within(dialog).getByRole('columnheader', { name: 'Session' })).toBeInTheDocument();
  expect(within(dialog).getByText('1 session is skipped. See the reason in the list.')).toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Add 2 sessions' }));
  expect(await screen.findByText(new RegExp(`^2 sessions copied from ${formatDay(tomorrow)}`))).toBeInTheDocument();
  await waitFor(() => expect(window.location.hash).toBe(`#/restaurants/${coral.id}?voyage=${voyage.id}&date=${today}`));
});
