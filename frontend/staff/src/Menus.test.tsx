import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Restaurants } from './Restaurants';
import * as api from './staffApi';
import { addDays, formatDay, shipToday } from './diningModel';
import type { Cell, Menu, MenuSummary, Plan, SessionMenu } from './menuModel';

/* D-01-D-02: menu pages call the contract routes and show server results. */
const rid = '0190f000-0000-7000-8000-0000000000c1';
const coral = { id: rid, name: 'Fictional Coral Dining', priceType: 'COMPLIMENTARY', defaultAdmissionType: 'RESERVATION_AND_WALK_IN',
  defaultSeats: 250, revision: 1, menusManage: true, reservationsAccess: true, attendanceScan: true, sessionsManage: false };
const today = shipToday('UTC');
const voyage = { id: '0190f000-0000-7000-8000-0000000000a1', name: 'Fictional November voyage', startDate: addDays(today, -1),
  endDate: addDays(today, 3), status: 'ACTIVE', shipTimezone: 'UTC' };
const italianId = '0190f000-0000-7000-8000-0000000000e1';
const streetId = '0190f000-0000-7000-8000-0000000000e2';
const summary = (id: string, name: string, mealPeriod: MenuSummary['mealPeriod'], extra: Partial<MenuSummary> = {}): MenuSummary => ({
  id, name, mealPeriod, format: 'DISHES', dishCount: 12, file: null, hasNote: false, plannedDates: [], otherVoyageDateCount: 0,
  updatedAt: new Date().toISOString(), updatedByName: 'Sam Lee', deletable: true, revision: 1, ...extra });
const italian = summary(italianId, 'Italian night', 'DINNER', { plannedDates: [today], otherVoyageDateCount: 1, deletable: false, dishCount: 18 });
const street = summary(streetId, 'Street food', 'LUNCH');
const empty = (extra: Partial<Cell> = {}): Cell => ({ menu: null, note: null, editable: true, served: false, hasSessions: true, sessionsWithChanges: [], revision: null, ...extra });
const set = (menu: MenuSummary, extra: Partial<Cell> = {}): Cell => ({ ...empty({ revision: 3, ...extra }),
  menu: { id: menu.id, name: menu.name, format: menu.format, dishCount: menu.dishCount, fileType: null, hasNote: menu.hasNote } });
const plan: Plan = { voyage: voyage as Plan['voyage'], today, windowEnd: addDays(today, 2), rows: [
  { date: addDays(today, -1), meals: { BREAKFAST: empty({ editable: false, served: true }), LUNCH: empty({ editable: false, served: true }), DINNER: set(italian, { editable: false, served: true }) } },
  { date: today, meals: { BREAKFAST: empty(), LUNCH: set(street, { note: 'Grill closes early' }), DINNER: set(italian, { sessionsWithChanges: [{ sessionId: '0190f000-0000-7000-8000-0000000000d2', localStart: '20:00' }] }) } },
  { date: addDays(today, 1), meals: { BREAKFAST: empty({ hasSessions: false }), LUNCH: empty(), DINNER: empty() } },
  { date: addDays(today, 2), meals: { BREAKFAST: empty(), LUNCH: empty(), DINNER: empty() } },
  { date: addDays(today, 3), meals: { BREAKFAST: empty(), LUNCH: empty(), DINNER: empty() } },
] };
const permanent = { sections: [{ id: 's1', name: 'Every evening', meals: ['DINNER'], dishes: [{ id: 'p1', name: 'Sirloin steak', description: 'Peppercorn sauce.' }] }],
  revision: 4, updatedAt: null, updatedByName: null };
type Handler = (path: string, method: string, body?: Record<string, unknown>) => unknown;
function serve(handler: Handler = () => undefined) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    const own = handler(path, method, body as Record<string, unknown>);
    if (own instanceof Error) throw own;
    if (own !== undefined) return own;
    if (path === '/dining/restaurants') return { items: [coral] };
    if (path === '/dining/voyages') return { items: [voyage] };
    if (path.startsWith(`/dining/restaurants/${rid}/menu-plan?`)) return plan;
    if (path.startsWith(`/dining/restaurants/${rid}/menus`)) return { items: [italian, street] };
    if (path === `/dining/restaurants/${rid}/permanent-menu`) return permanent;
    if (path.startsWith(`/dining/restaurants/${rid}/sessions?`)) return { items: [] };
    return undefined;
  });
}
function show(hash: string) {
  window.history.replaceState(null, '', `/${hash}`);
  render(<Restaurants permissions={[]} onAuthenticationRequired={() => undefined} />);
}
afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });

it('shows Sessions and Menus tabs only with menu management', async () => {
  serve();
  show(`#/restaurants/${rid}`);
  const tabs = await screen.findByRole('navigation', { name: 'Restaurant' });
  expect(within(tabs).getByRole('link', { name: 'Menus' })).toHaveAttribute('href', `#/restaurants/${rid}/menus/plan?voyage=${voyage.id}`);
  cleanup();
  serve(path => path === '/dining/restaurants' ? { items: [{ ...coral, menusManage: false }] } : undefined);
  show(`#/restaurants/${rid}`);
  expect(await screen.findByRole('heading', { level: 1, name: 'Fictional Coral Dining' })).toBeInTheDocument();
  expect(screen.queryByRole('navigation', { name: 'Restaurant' })).not.toBeInTheDocument();
});

it('shows the plan with the passenger window, served cells, notes, and session changes', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/plan`);
  const table = await screen.findByRole('table');
  const rows = within(table).getAllByRole('row');
  expect(rows[1]).toHaveTextContent('Past');
  expect(within(rows[1]).queryByRole('link')).not.toBeInTheDocument();
  expect(rows[2]).toHaveTextContent('Today');
  expect(rows[2]).toHaveTextContent('Passengers see');
  expect(rows[2]).toHaveTextContent('13 dishes · note'.replace('13', '12'));
  expect(within(rows[2]).getByRole('link', { name: 'Dinner 20:00 has changes' })).toHaveAttribute('href', expect.stringContaining('/menu'));
  expect(rows[3]).toHaveTextContent('No sessions');
  expect(rows[5]).toHaveTextContent('Passengers see from');
  expect(screen.getByRole('link', { name: /Menu library/ })).toHaveTextContent('2');
});

it('sets and removes the menu of one date with the cell revision', async () => {
  const spy = serve((path, method) => method !== 'GET' ? { ...empty() } : undefined);
  show(`#/restaurants/${rid}/menus/plan`);
  fireEvent.click(await screen.findByRole('link', { name: new RegExp(`Lunch, ${formatDay(addDays(today, 1))}, choose a menu`) }));
  let dialog = await screen.findByRole('dialog', { name: /Lunch menu for/ });
  fireEvent.click(within(dialog).getByRole('radio', { name: /Street food/ }));
  fireEvent.change(within(dialog).getByLabelText(/Menu note/), { target: { value: 'Pasta station only' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Set menu' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/cells`, 'PUT', expect.objectContaining({
    voyageId: voyage.id, date: addDays(today, 1), mealPeriod: 'LUNCH', menuId: streetId, note: 'Pasta station only', expectedRevision: null, mutationId: expect.any(String) })));
  expect(await screen.findByText(/Street food set for lunch/)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('link', { name: /Lunch, .*Street food, change the menu/ }));
  dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /Remove from/ }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/cells/remove`, 'POST', expect.objectContaining({ mealPeriod: 'LUNCH', expectedRevision: 3 })));
});

it('groups the library by meal and shows other-voyage use on a second line', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/library`);
  expect(await screen.findByText('Lunch · 1 menu, 1 not planned')).toBeInTheDocument();
  const row = screen.getByRole('row', { name: /Italian night/ });
  expect(row).toHaveTextContent('18 dishes');
  expect(row).toHaveTextContent('1 date on other voyages');
  expect(row).toHaveTextContent('by Sam Lee');
});

it('checks a new dish menu before saving and sends sections without empty ids', async () => {
  const spy = serve((path, method) => method === 'POST' && path === `/dining/restaurants/${rid}/menus` ? { ...street, id: 'new', name: 'Bistro lunch' } : undefined);
  show(`#/restaurants/${rid}/menus/new?meal=LUNCH`);
  fireEvent.click(await screen.findByRole('button', { name: 'Save to library' }));
  expect(await screen.findByText('Enter a menu name.')).toBeInTheDocument();
  expect(screen.getByText('Enter a section name.')).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Menu name'), { target: { value: ' Bistro lunch ' } });
  fireEvent.change(screen.getByLabelText('Section name'), { target: { value: 'Mains' } });
  fireEvent.change(screen.getByLabelText('Dish name'), { target: { value: 'Fish tacos' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save to library' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menus`, 'POST', expect.objectContaining({
    name: 'Bistro lunch', mealPeriod: 'LUNCH', format: 'DISHES', note: null,
    sections: [{ name: 'Mains', dishes: [{ name: 'Fish tacos', description: '' }] }] })));
});

it('confirms the dates of a menu in use before publishing, and cannot delete it', async () => {
  const menu: Menu = { ...italian, sections: [{ id: 'sec', name: 'Mains', dishes: [{ id: 'd1', name: 'Osso buco', description: 'Saffron risotto.' }] }],
    note: null, usage: [{ voyageId: voyage.id, voyageName: voyage.name, date: today, mealPeriod: 'DINNER' }, { voyageId: 'other', voyageName: 'Fictional December voyage', date: addDays(today, 30), mealPeriod: 'DINNER' }],
    sessionsWithChanges: [{ sessionId: 'x', date: today, localStart: '20:00', localEnd: '21:45' }], pendingFile: null, lastFailedFile: null };
  const spy = serve((path, method) => path.startsWith(`/dining/menus/${italianId}`) ? (method === 'PUT' ? menu : menu) : undefined);
  show(`#/restaurants/${rid}/menus/${italianId}`);
  expect(await screen.findByText(/Used on .* and 1 date on other voyages/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'In use, cannot delete' })).toHaveAttribute('aria-disabled', 'true');
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  const dialog = await screen.findByRole('dialog', { name: 'Publish changes to Italian night?' });
  expect(dialog).toHaveTextContent('this voyage');
  expect(dialog).toHaveTextContent('Fictional December voyage');
  expect(dialog).toHaveTextContent('Dinner 20:00 keeps its own changes');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Publish changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/menus/${italianId}`, 'PUT', expect.objectContaining({ expectedRevision: 1, name: 'Italian night' })));
});

it('shows a failed replacement file and keeps the published file', async () => {
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000f9', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file }), sections: [], note: 'Waffles closed', usage: [],
    sessionsWithChanges: [], pendingFile: null,
    lastFailedFile: { ...file, id: 'f2', status: 'FAILED', failureReason: 'MALWARE_FOUND', originalName: 'full-breakfast-v2.pdf' } };
  serve(path => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000f9') ? menu : undefined);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000f9`);
  expect(await screen.findByText('full-breakfast.pdf')).toBeInTheDocument();
  expect(screen.getByText('PDF, 1.2 MB, 2 pages')).toBeInTheDocument();
  expect(screen.getByText('The file did not pass the security check.')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: /Open/ })).toHaveAttribute('href', '/api/v1/staff/dining/menu-files/f1');
  expect(screen.getByRole('button', { name: 'Publish note' })).toBeInTheDocument();
});

it('reviews a rotation before applying it and returns to the plan', async () => {
  const items = [{ date: addDays(today, -1), menuId: italianId, menuName: 'Italian night', result: 'SKIPPED', reason: 'The date has passed.' },
    { date: today, menuId: italianId, menuName: 'Italian night', result: 'SET', reason: null }];
  const spy = serve(path => path.includes('/rotation') ? { items } : undefined);
  show(`#/restaurants/${rid}/menus/rotation?voyage=${voyage.id}`);
  // Wait for the library to load: the option exists only after the menus request answers.
  await screen.findByRole('option', { name: 'Italian night' }, { timeout: 4000 });
  fireEvent.change(screen.getByLabelText('Dinner menu to add'), { target: { value: italianId } });
  fireEvent.click(screen.getByRole('button', { name: 'Add a dinner menu from the library' }));
  fireEvent.click(screen.getByRole('button', { name: 'Review' }));
  expect(await screen.findByText('1 date is skipped. See the reasons in the list.', {}, { timeout: 4000 })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Apply to 1 date' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/rotation`, 'POST', expect.objectContaining({
    voyageId: voyage.id, mealPeriod: 'DINNER', startDate: voyage.startDate, menuIds: [italianId], mutationId: expect.any(String) })));
  expect(await screen.findByText(/Rotation applied/)).toBeInTheDocument();
});

it('replaces and removes dishes for one session and sends the changes', async () => {
  const data: SessionMenu = { session: { id: '0190f000-0000-7000-8000-0000000000d9', restaurantId: rid, voyageId: voyage.id, sessionDate: today, mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45' },
    base: { kind: 'PLANNED', menu: { id: italianId, name: 'Italian night', format: 'DISHES', fileType: null,
      sections: [{ id: 'sec', name: 'Mains', dishes: [{ id: 'd1', name: 'Grilled sea bass', description: 'Herb butter.' }, { id: 'd2', name: 'Wild mushroom risotto', description: '' }] }] } },
    mode: 'PLANNED', menuId: null, changes: [], note: null, editable: true, revision: 0 };
  const spy = serve((path, method) => path === '/dining/sessions/0190f000-0000-7000-8000-0000000000d9/menu' ? (method === 'PUT' ? data : data) : undefined);
  show(`#/restaurants/${rid}/sessions/0190f000-0000-7000-8000-0000000000d9/menu`);
  fireEvent.click(await screen.findByRole('radio', { name: 'Italian night with changes' }));
  fireEvent.click(screen.getByRole('button', { name: /Replace\s+Grilled sea bass/ }));
  fireEvent.change(screen.getByLabelText('Dish'), { target: { value: 'Seared snapper' } });
  fireEvent.click(screen.getByRole('button', { name: 'Done' }));
  fireEvent.click(screen.getByRole('button', { name: /Remove\s+Wild mushroom risotto/ }));
  expect(screen.getByText('2 changes')).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Menu note'), { target: { value: 'Tasting course at 20:30.' } });
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith('/dining/sessions/0190f000-0000-7000-8000-0000000000d9/menu', 'PUT', expect.objectContaining({
    mode: 'CHANGED', menuId: null, note: 'Tasting course at 20:30.', expectedRevision: 0,
    changes: [{ type: 'REPLACE', dishId: 'd1', name: 'Seared snapper', description: 'Herb butter.' }, { type: 'REMOVE', dishId: 'd2' }] })));
});
