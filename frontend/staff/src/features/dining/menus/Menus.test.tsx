import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { Restaurants } from '../Restaurants';
import * as api from '../../../shared/staffApi';
import { addDays, formatDay, shipToday } from '../diningModel';
import type { Cell, Menu, MenuSummary, Plan, SessionMenu } from './menuModel';
import { sessionMenuText } from './menuModel';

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

it('previews the dishes of the selected menu in the picker, and only that menu', async () => {
  const dishes = Array.from({ length: 7 }, (_, n) => ({ id: `d${n}`, name: `Dish ${n + 1}`, description: '' }));
  serve(path => path === `/dining/menus/${streetId}` ? { ...street, sections: [{ id: 'sx', name: 'From the kitchen', dishes }], note: 'Spicy dishes are marked.',
    usage: [], sessionsWithChanges: [], pendingFile: null, lastFailedFile: null } : undefined);
  show(`#/restaurants/${rid}/menus/plan`);
  fireEvent.click(await screen.findByRole('link', { name: new RegExp(`Lunch, ${formatDay(addDays(today, 1))}, choose a menu`) }));
  const dialog = await screen.findByRole('dialog', { name: /Lunch menu for/ });
  expect(dialog.querySelector('.pick-preview')).toBeNull();
  fireEvent.click(within(dialog).getByRole('radio', { name: /Street food/ }));
  const preview = await within(dialog).findByLabelText('Street food preview');
  expect(preview).toHaveTextContent('From the kitchen: Dish 1, Dish 2, Dish 3, Dish 4, Dish 5, and 2 more');
  expect(preview).not.toHaveTextContent('Dish 6');
  expect(preview).toHaveTextContent('Menu note: Spicy dishes are marked.');
});

it('sets and removes the menu of one date with the cell revision', async () => {
  const spy = serve((path, method) => method !== 'GET' ? { ...empty() } : undefined);
  show(`#/restaurants/${rid}/menus/plan`);
  fireEvent.click(await screen.findByRole('link', { name: new RegExp(`Lunch, ${formatDay(addDays(today, 1))}, choose a menu`) }));
  let dialog = await screen.findByRole('dialog', { name: /Lunch menu for/ });
  fireEvent.click(within(dialog).getByRole('radio', { name: /Street food/ }));
  fireEvent.change(within(dialog).getByLabelText(/^Note for /), { target: { value: 'Pasta station only' } });
  expect(within(dialog).getByText('Shows with this lunch only.')).toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Set menu' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/cells`, 'PUT', expect.objectContaining({
    voyageId: voyage.id, date: addDays(today, 1), mealPeriod: 'LUNCH', menuId: streetId, note: 'Pasta station only', expectedRevision: null, mutationId: expect.any(String) })));
  expect(await screen.findByText(/Street food set for lunch/)).toBeInTheDocument();
  fireEvent.click(screen.getByRole('link', { name: /Lunch, .*Street food, change the menu/ }));
  dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /Remove from/ }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/cells/remove`, 'POST', expect.objectContaining({ mealPeriod: 'LUNCH', expectedRevision: 3 })));
  // A removal names what passengers see instead, and does not mark the emptied cell as new.
  expect(await screen.findByText(/Passengers see the permanent menu\.|Passengers see “No menu yet”\./)).toBeInTheDocument();
  expect(document.querySelector('.mc.new')).toBeNull();
});

it('chooses the voyage in the same voyage bar as the Sessions tab', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/plan`);
  expect(await screen.findByLabelText('Voyage')).toHaveDisplayValue('Fictional November voyage (active)');
  expect(screen.getByText('Dates')).toBeInTheDocument();
  expect(screen.getByText('Ship time')).toBeInTheDocument();
  expect(screen.queryByRole('heading', { level: 2, name: 'Fictional November voyage' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Apply a rotation' })).toBeInTheDocument();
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
  // The permanent menu's name is reserved, in any letter case.
  fireEvent.change(screen.getByLabelText('Menu name'), { target: { value: ' permanent  MENU ' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save to library' }));
  expect(await screen.findByText('“Permanent menu” is the restaurant’s permanent menu. Use another name.')).toBeInTheDocument();
  expect(spy).not.toHaveBeenCalledWith(`/dining/restaurants/${rid}/menus`, 'POST', expect.anything());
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
  // With no changes, Publish changes says so and sends nothing.
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  expect(await screen.findByText('Nothing was published. There are no changes.')).toBeInTheDocument();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  await waitFor(() => expect(document.activeElement).toHaveTextContent('Nothing was published. There are no changes.'));
  expect(spy).not.toHaveBeenCalledWith(`/dining/menus/${italianId}`, 'PUT', expect.anything());
  fireEvent.change(screen.getByLabelText(/Menu note/), { target: { value: 'Tiramisu tonight' } });
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  const dialog = await screen.findByRole('dialog', { name: 'Publish changes to Italian night?' });
  expect(dialog).toHaveTextContent('this voyage');
  expect(dialog).toHaveTextContent('Fictional December voyage');
  expect(dialog).toHaveTextContent('Dinner 20:00 keeps its own changes');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Publish changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/menus/${italianId}`, 'PUT', expect.objectContaining({ expectedRevision: 1, name: 'Italian night' })));
});

it('shows a replacement that fails during this visit as one error line under the published file, and the × closes it', async () => {
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const earlier = { ...file, id: 'f0', status: 'FAILED' as const, failureReason: 'UNREADABLE', originalName: 'old-try.pdf' };
  const checking = { ...file, id: 'f2', status: 'CHECKING' as const, detectedType: null, pages: null, originalName: 'full-breakfast-v2.pdf' };
  const failed = { ...checking, status: 'FAILED' as const, failureReason: 'MALWARE_FOUND' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000f9', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file }), sections: [], note: 'Waffles closed', usage: [],
    sessionsWithChanges: [], pendingFile: checking, lastFailedFile: earlier };
  let polls = 0;
  const spy = serve(path => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000f9')
    ? (polls++ === 0 ? menu : { ...menu, pendingFile: null, lastFailedFile: failed }) : undefined);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000f9`);
  expect(await screen.findByText('full-breakfast.pdf')).toBeInTheDocument();
  // A failure from an earlier visit is not kept: it changed nothing that passengers see.
  expect(screen.queryByText(/old-try\.pdf/)).not.toBeInTheDocument();
  const alert = await screen.findByText('full-breakfast-v2.pdf can’t be used.', {}, { timeout: 3000 });
  const row = alert.closest('.file-result') as HTMLElement;
  expect(row).toHaveTextContent('full-breakfast-v2.pdf can’t be used. The file did not pass the security check.');
  expect(row).not.toHaveTextContent(/Uploaded/);
  expect(screen.queryByText('Replacement')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Replace file' })).toHaveAccessibleDescription(/PDF, PNG, or JPEG, up to 5 MB/);
  // The × only closes the message.
  fireEvent.click(within(row).getByRole('button', { name: 'Dismiss the message about full-breakfast-v2.pdf' }));
  expect(screen.queryByText(/can’t be used/)).not.toBeInTheDocument();
  expect(spy).not.toHaveBeenCalledWith(expect.stringContaining('/dismiss'), 'POST', expect.anything());
  // A file refused before upload shows the same line.
  fireEvent.change(document.getElementById('menu-file') as HTMLInputElement, { target: { files: [new File([new Uint8Array(5 * 1024 * 1024 + 1)], 'big.pdf', { type: 'application/pdf' })] } });
  expect((await screen.findByText('big.pdf can’t be used.')).closest('.file-result')).toHaveTextContent('The file is larger than 5 MB.');
});

it('does not publish a file menu while its replacement file is checking', async () => {
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000f8', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file }), sections: [], note: null, usage: [],
    sessionsWithChanges: [], pendingFile: { ...file, id: 'f2', status: 'CHECKING', originalName: 'next.pdf' }, lastFailedFile: null };
  const spy = serve(path => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000f8') ? menu : undefined);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000f8`);
  fireEvent.change(await screen.findByLabelText(/Menu note/), { target: { value: 'Waffles closed' } });
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  expect(await screen.findByText('Nothing was published. Wait for the file check to finish.')).toBeInTheDocument();
  expect(screen.getByText('Wait for the file check to finish.', { selector: '.field-error' })).toBeInTheDocument();
  expect(spy).not.toHaveBeenCalledWith(expect.stringContaining('/dining/menus/'), 'PUT', expect.anything());
});

it('says there is nothing to publish on an unchanged permanent menu', async () => {
  const spy = serve();
  show(`#/restaurants/${rid}/menus/permanent`);
  await screen.findByDisplayValue('Sirloin steak');
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  expect(await screen.findByText('Nothing was published. There are no changes.')).toBeInTheDocument();
  // The page brings the banner into view and focuses it.
  await waitFor(() => expect(document.activeElement).toHaveTextContent('Nothing was published. There are no changes.'));
  expect(spy).not.toHaveBeenCalledWith(expect.stringContaining('/permanent-menu'), 'PUT', expect.anything());
});

it('shows one file area, with no passenger slot, while no file is published', async () => {
  const failed = { id: 'f3', status: 'FAILED' as const, failureReason: 'UNREADABLE', detectedType: 'PDF' as const, sizeBytes: 900, pages: null,
    originalName: 'menu-encrypted.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000fa', 'Garden lunch', 'LUNCH', { format: 'FILE', file: null }), sections: [], note: null, usage: [],
    sessionsWithChanges: [], pendingFile: null, lastFailedFile: failed };
  serve(path => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000fa') ? menu : undefined);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000fa`);
  expect(await screen.findByRole('button', { name: 'Choose file' })).toBeInTheDocument();
  expect(screen.queryByText('What passengers see')).not.toBeInTheDocument();
  expect(screen.queryByText('menu-encrypted.pdf')).not.toBeInTheDocument();
});

it('reviews a rotation before applying it and returns to the plan', async () => {
  const items = [{ date: addDays(today, -1), menuId: italianId, menuName: 'Italian night', result: 'SKIPPED', reason: 'The date has passed.' },
    { date: today, menuId: italianId, menuName: 'Italian night', result: 'SET', reason: null }];
  const spy = serve(path => path.includes('/rotation') ? { items } : undefined);
  show(`#/restaurants/${rid}/menus/rotation?voyage=${voyage.id}`);
  fireEvent.change(await screen.findByLabelText('Meal'), { target: { value: 'DINNER' } });
  // The voyage line under the title uses the shared page subtitle, with the year.
  expect(screen.getByText(/^Fictional November voyage · .* \d{4}$/)).toHaveClass('venue-sub');
  // One click on a library menu adds it. The button exists only after the menus request answers.
  fireEvent.click(await screen.findByRole('button', { name: 'Add Italian night' }, { timeout: 4000 }));
  fireEvent.click(screen.getByRole('button', { name: 'Review' }));
  expect(await screen.findByText('1 date is skipped. See the reasons in the list.', {}, { timeout: 4000 })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Apply to 1 date' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/rotation`, 'POST', expect.objectContaining({
    voyageId: voyage.id, mealPeriod: 'DINNER', startDate: today, menuIds: [italianId], mutationId: expect.any(String) })));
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
  fireEvent.change(screen.getByLabelText(/Note for this session/), { target: { value: 'Tasting course at 20:30.' } });
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith('/dining/sessions/0190f000-0000-7000-8000-0000000000d9/menu', 'PUT', expect.objectContaining({
    mode: 'CHANGED', menuId: null, note: 'Tasting course at 20:30.', expectedRevision: 0,
    changes: [{ type: 'REPLACE', dishId: 'd1', name: 'Seared snapper', description: 'Herb butter.' }, { type: 'REMOVE', dishId: 'd2' }] })));
});

it('keeps Review available and names what is missing when no meal or menu is chosen', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/rotation?voyage=${voyage.id}`);
  // No meal is preselected.
  expect(await screen.findByLabelText('Meal')).toHaveValue('');
  expect(screen.getByText('Choose a meal to add its menus.')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Review' }));
  expect(await screen.findByText('Choose a meal.')).toBeInTheDocument();
  // Start on is today during the voyage, not the voyage's first day.
  expect(screen.getByLabelText('Start on')).toHaveValue(today);
  fireEvent.change(screen.getByLabelText('Meal'), { target: { value: 'DINNER' } });
  fireEvent.click(screen.getByRole('button', { name: 'Review' }));
  expect(await screen.findByText('Nothing to review. Add at least one dinner menu.')).toBeInTheDocument();
  expect(screen.queryByText(/order repeats|No menus yet/)).not.toBeInTheDocument();
});

it('reorders the rotation with the keyboard on the drag handle and announces the move', async () => {
  const second = summary('0190f000-0000-7000-8000-0000000000e3', 'Seafood and grill', 'DINNER');
  serve(path => path.startsWith(`/dining/restaurants/${rid}/menus`) ? { items: [italian, street, second] } : undefined);
  show(`#/restaurants/${rid}/menus/rotation?voyage=${voyage.id}`);
  fireEvent.change(await screen.findByLabelText('Meal'), { target: { value: 'DINNER' } });
  fireEvent.click(await screen.findByRole('button', { name: 'Add Italian night' }));
  fireEvent.click(screen.getByRole('button', { name: 'Add Seafood and grill' }));
  expect(screen.queryByRole('button', { name: 'Add Street food' })).not.toBeInTheDocument();
  fireEvent.keyDown(screen.getByRole('button', { name: 'Reorder Seafood and grill, day 2 of 2' }), { key: 'ArrowUp' });
  const rows = [...document.querySelectorAll('.rot li')];
  expect(rows[0]).toHaveTextContent('Day 1Seafood and grill');
  expect(rows[1]).toHaveTextContent('Day 2Italian night');
  expect(screen.getByText('Seafood and grill moved to day 1.')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Reorder Seafood and grill, day 1 of 2' })).toHaveAttribute('draggable', 'true');
});

it('links a session’s own changes from an empty cell, and shows no-plan status as a notice, not a card', async () => {
  const changed = { sessionId: '0190f000-0000-7000-8000-0000000000d7', localStart: '18:30', mode: 'CHANGED' as const, menuName: null, hasNote: true };
  const empty: Plan = { ...plan, rows: plan.rows.map(row => ({ ...row, meals: { BREAKFAST: { ...row.meals.BREAKFAST, menu: null },
    LUNCH: { ...row.meals.LUNCH, menu: null }, DINNER: { ...row.meals.DINNER, menu: null, sessionsWithChanges: row.date === addDays(today, 1) ? [changed] : [] } } })) };
  serve(path => path.startsWith(`/dining/restaurants/${rid}/menu-plan?`) ? empty : undefined);
  show(`#/restaurants/${rid}/menus/plan`);
  expect(await screen.findByRole('link', { name: 'Dinner 18:30 uses the permanent menu with changes' })).toHaveAttribute('href', expect.stringContaining(`/sessions/${changed.sessionId}/menu`));
  expect(screen.getByRole('note')).toHaveTextContent('No daily menus planned. Every session uses the permanent menu: 1 section, 1 dish.');
  expect(document.querySelector('.empty-card')).toBeNull();
});

it('names what a session uses in the plan cell link', () => {
  const base = { sessionId: 's', localStart: '20:00' };
  expect(sessionMenuText('Dinner', { ...base, mode: 'CHANGED', hasNote: false }, true)).toBe('Dinner 20:00 has changes');
  expect(sessionMenuText('Dinner', { ...base, mode: 'CHANGED', hasNote: false }, false)).toBe('Dinner 20:00 uses the permanent menu with changes');
  expect(sessionMenuText('Dinner', { ...base, mode: 'DIFFERENT', menuName: 'Asian-inspired', hasNote: true }, true)).toBe('Dinner 20:00 uses Asian-inspired');
  expect(sessionMenuText('Dinner', { ...base, mode: 'PLANNED', hasNote: true }, false)).toBe('Dinner 20:00 has a note');
});

it('expands and collapses a section of the permanent menu', async () => {
  const sections = ['To start', 'From the grill', 'On the side'].map((name, index) => ({ id: `s${index}`, name, meals: ['DINNER'],
    dishes: [{ id: `d${index}`, name: `Dish ${index}`, description: '' }] }));
  serve(path => path === `/dining/restaurants/${rid}/permanent-menu` ? { ...permanent, sections } : undefined);
  show(`#/restaurants/${rid}/menus/permanent`);
  fireEvent.click(await screen.findByRole('button', { name: 'Expand From the grill' }));
  expect(screen.getByDisplayValue('From the grill')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Collapse From the grill' }));
  expect(screen.queryByDisplayValue('From the grill')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Expand From the grill' })).toHaveAttribute('aria-expanded', 'false');
});

it('starts a new menu from the library with no meal, and asks for one before saving', async () => {
  const spy = serve();
  show(`#/restaurants/${rid}/menus/new`);
  expect(await screen.findByLabelText('Meal')).toHaveValue('');
  expect(screen.getByRole('option', { name: 'Choose a meal' })).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Menu name'), { target: { value: 'Bistro brunch' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save to library' }));
  expect(await screen.findByText('Choose a meal.')).toBeInTheDocument();
  expect(spy).not.toHaveBeenCalledWith(`/dining/restaurants/${rid}/menus`, 'POST', expect.anything());
});

it('shows the dishes available every day under a file menu too, as passengers see them', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/new?meal=DINNER`);
  fireEvent.click(await screen.findByRole('radio', { name: 'PDF or image file' }));
  const box = screen.getByRole('heading', { name: 'Available every day' }).closest('.msec') as HTMLElement;
  expect(box.closest('.panel')).toHaveTextContent('Menu file');
  // The permanent menu loads on its own request.
  expect(await within(box).findByText('Sirloin steak')).toBeInTheDocument();
  expect(within(box).getByRole('link', { name: 'Edit permanent menu' })).toBeInTheDocument();
  // One limit on each line (One-Fact Line Rule). Images up to 6000 px fit a common phone photo.
  for (const line of ['PDF, PNG, or JPEG, up to 5 MB', 'A PDF can have up to 10 pages', 'An image can be up to 6000 px on its long side'])
    expect(screen.getByText(line)).toBeInTheDocument();
});

const fileId = '0190f000-0000-7000-8000-0000000000fb';
const stagedFile = (status: 'CHECKING' | 'PASSED' | 'FAILED', extra: Record<string, unknown> = {}) => ({ id: fileId, status, failureReason: null,
  detectedType: status === 'PASSED' ? 'PDF' : null, sizeBytes: 900, pages: status === 'PASSED' ? 2 : null, originalName: 'bakery.pdf',
  createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee', ...extra });
const uploadReturns = (body: unknown, status = 202) => vi.spyOn(globalThis, 'fetch').mockImplementation(async input =>
  String(input).endsWith('/csrf') ? new Response(JSON.stringify({ token: 't' })) : new Response(JSON.stringify(body), { status }));
async function chooseBakeryFile() {
  show(`#/restaurants/${rid}/menus/new?meal=BREAKFAST`);
  fireEvent.change(await screen.findByLabelText('Menu name'), { target: { value: 'Bakery breakfast' } });
  fireEvent.click(screen.getByRole('radio', { name: 'PDF or image file' }));
  fireEvent.change(document.getElementById('menu-file') as HTMLInputElement, { target: { files: [new File(['%PDF-1.7'], 'bakery.pdf', { type: 'application/pdf' })] } });
}

it('checks a new menu file as soon as it is chosen, and saves the menu with the file that passed', async () => {
  let status: 'CHECKING' | 'PASSED' = 'CHECKING';
  const spy = serve((path, method) => {
    if (path === `/dining/menu-files/${fileId}/status`) return stagedFile(status);
    if (path === `/dining/restaurants/${rid}/menus` && method === 'POST') return { ...summary('0190f000-0000-7000-8000-0000000000fc', 'Bakery breakfast', 'BREAKFAST') };
    return undefined;
  });
  const upload = uploadReturns(stagedFile('CHECKING'));
  await chooseBakeryFile();
  // The check starts at once, before the menu exists.
  await waitFor(() => expect(upload).toHaveBeenCalledWith(`/api/v1/staff/dining/restaurants/${rid}/menu-files`, expect.objectContaining({ method: 'POST' })));
  expect(await screen.findByText('Checking the file')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Save to library' }));
  expect(await screen.findByText('Wait for the file check to finish.')).toBeInTheDocument();
  expect(spy).not.toHaveBeenCalledWith(`/dining/restaurants/${rid}/menus`, 'POST', expect.anything());
  status = 'PASSED';
  expect(await screen.findByText('Passed the checks', {}, { timeout: 3000 })).toBeInTheDocument();
  expect(screen.queryByText('Wait for the file check to finish.')).not.toBeInTheDocument();
  expect(screen.getByText('PDF, 1 KB, 2 pages')).toBeInTheDocument();
  expect(screen.getByRole('link', { name: /^Open bakery.pdf/ })).toHaveAttribute('href', `/api/v1/staff/dining/menu-files/${fileId}`);
  fireEvent.click(screen.getByRole('button', { name: 'Save to library' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menus`, 'POST', expect.objectContaining({ format: 'FILE', fileId })));
  await waitFor(() => expect(window.location.hash).toMatch(new RegExp(`^#/restaurants/${rid}/menus/library`)));
});

it('removes a checked file, or cancels a running check, of a new file menu', async () => {
  const spy = serve(path => path === `/dining/menu-files/${fileId}/status` ? stagedFile('CHECKING') : undefined);
  uploadReturns(stagedFile('PASSED'));
  await chooseBakeryFile();
  fireEvent.click(await screen.findByRole('button', { name: 'Remove bakery.pdf' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/menu-files/${fileId}/dismiss`, 'POST', expect.anything()));
  expect(screen.queryByText('bakery.pdf', { selector: '.fn' })).not.toBeInTheDocument();
  vi.mocked(globalThis.fetch).mockRestore();
  uploadReturns(stagedFile('CHECKING'));
  fireEvent.change(document.getElementById('menu-file') as HTMLInputElement, { target: { files: [new File(['%PDF-1.7'], 'bakery.pdf', { type: 'application/pdf' })] } });
  fireEvent.click(await screen.findByRole('button', { name: 'Cancel check' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/menu-files/${fileId}/cancel`, 'POST', expect.anything()));
  expect(await screen.findByRole('button', { name: 'Choose file' })).toBeInTheDocument();
});

it('shows why a new menu file failed its check, or its upload, in the file card', async () => {
  serve(path => path === `/dining/menu-files/${fileId}/status` ? stagedFile('FAILED', { failureReason: 'TOO_MANY_PAGES' }) : undefined);
  uploadReturns(stagedFile('CHECKING'));
  await chooseBakeryFile();
  let card = (await screen.findByText('The PDF has more than 10 pages.', { selector: '.fm' }, { timeout: 3000 })).closest('.file-card') as HTMLElement;
  expect(within(card).getByText('bakery.pdf')).toBeInTheDocument();
  expect(within(card).getByRole('button', { name: 'Choose another file' })).toBeInTheDocument();
  vi.mocked(globalThis.fetch).mockRestore();
  uploadReturns({ code: 'SERVICE_UNAVAILABLE', message: 'The service is unavailable. Try again later.' }, 503);
  fireEvent.change(document.getElementById('menu-file') as HTMLInputElement, { target: { files: [new File(['%PDF-1.7'], 'bakery.pdf', { type: 'application/pdf' })] } });
  card = (await screen.findByText('The service is unavailable. Try again later.', { selector: '.fm' })).closest('.file-card') as HTMLElement;
  expect(within(card).getByText('bakery.pdf')).toBeInTheDocument();
  expect(document.querySelector('.panel .field-error')).toBeNull();
});

it('says where the permanent menu also shows: in the meal column header and in empty cells', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/plan`);
  const headers = await screen.findAllByRole('columnheader');
  expect(headers.find(cell => cell.textContent?.startsWith('Dinner'))).toHaveTextContent('Dinner+ permanent menu');
  expect(headers.find(cell => cell.textContent?.startsWith('Lunch'))).toHaveTextContent(/^Lunch$/);
  const tomorrow = within(screen.getAllByRole('row')[3]);
  expect(tomorrow.getByRole('link', { name: /Dinner, .*choose a menu/ })).toHaveTextContent('Not setPermanent menu only');
  expect(tomorrow.getByRole('link', { name: /Lunch, .*choose a menu/ })).not.toHaveTextContent('Permanent menu only');
});

it('shows the same section panels with and without changes, and one edit link for the base menu', async () => {
  const data: SessionMenu = { session: { id: '0190f000-0000-7000-8000-0000000000d9', restaurantId: rid, voyageId: voyage.id, sessionDate: today, mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45' },
    base: { kind: 'PERMANENT', menu: { id: null, name: null, format: 'DISHES', fileType: null,
      sections: [{ id: 'sec', name: 'Mains', dishes: [{ id: 'd1', name: 'Osso buco', description: 'Saffron risotto.' }] }] } },
    mode: 'PLANNED', menuId: null, changes: [], note: null, editable: true, revision: 1 };
  serve(path => path === '/dining/sessions/0190f000-0000-7000-8000-0000000000d9/menu' ? data : undefined);
  show(`#/restaurants/${rid}/sessions/0190f000-0000-7000-8000-0000000000d9/menu`);
  expect(await screen.findByRole('heading', { level: 2, name: 'Mains' })).toBeInTheDocument();
  expect(screen.queryByRole('heading', { name: 'Permanent menu' })).not.toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Edit permanent menu' })).toHaveAttribute('href', expect.stringContaining('/menus/permanent'));
  expect(screen.getByText('Osso buco')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /^Replace/ })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('radio', { name: 'Permanent menu with changes' }));
  expect(screen.getByRole('heading', { level: 2, name: 'Mains' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Replace Osso buco' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('radio', { name: 'A different menu' }));
  expect(screen.queryByRole('link', { name: 'Edit permanent menu' })).not.toBeInTheDocument();
});

it('cancels a new dish for one session without adding it', async () => {
  const data: SessionMenu = { session: { id: '0190f000-0000-7000-8000-0000000000d9', restaurantId: rid, voyageId: voyage.id, sessionDate: today, mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45' },
    base: { kind: 'PLANNED', menu: { id: italianId, name: 'Italian night', format: 'DISHES', fileType: null,
      sections: [{ id: 'sec', name: 'Mains', dishes: [{ id: 'd1', name: 'Osso buco', description: '' }] }] } },
    mode: 'CHANGED', menuId: null, changes: [], note: null, editable: true, revision: 1 };
  serve(path => path === '/dining/sessions/0190f000-0000-7000-8000-0000000000d9/menu' ? data : undefined);
  show(`#/restaurants/${rid}/sessions/0190f000-0000-7000-8000-0000000000d9/menu`);
  fireEvent.click(await screen.findByRole('button', { name: 'Add a dish to Mains' }));
  fireEvent.change(screen.getByLabelText('Dish'), { target: { value: 'Seared snapper' } });
  fireEvent.click(screen.getByRole('button', { name: 'Cancel new dish' }));
  expect(screen.queryByText('Seared snapper')).not.toBeInTheDocument();
  expect(screen.queryByLabelText('Dish')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Add a dish to Mains' })).toBeInTheDocument();
});

it('previews the different menu chosen for one session', async () => {
  const sid = '0190f000-0000-7000-8000-0000000000d8';
  const data: SessionMenu = { session: { id: sid, restaurantId: rid, voyageId: voyage.id, sessionDate: today, mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45' },
    base: { kind: 'PLANNED', menu: { id: 'welcome', name: 'Welcome dinner', format: 'DISHES', fileType: null, sections: [] } },
    mode: 'PLANNED', menuId: null, changes: [], note: null, editable: true, revision: 1 };
  const chosen: Menu = { ...italian, sections: [{ id: 's1', name: 'Mains', dishes: [{ id: 'd1', name: 'Osso buco', description: 'Saffron risotto.' }] }],
    note: null, usage: [], sessionsWithChanges: [], pendingFile: null, lastFailedFile: null };
  serve(path => path === `/dining/sessions/${sid}/menu` ? data : path.startsWith(`/dining/menus/${italianId}`) ? chosen : undefined);
  show(`#/restaurants/${rid}/sessions/${sid}/menu`);
  fireEvent.click(await screen.findByRole('radio', { name: 'A different menu' }));
  fireEvent.change(screen.getByLabelText('Dinner menu'), { target: { value: italianId } });
  expect(await screen.findByText('Osso buco')).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 2, name: 'Italian night' })).toBeInTheDocument();
  expect(screen.getByRole('link', { name: 'Edit in library' })).toHaveAttribute('href', expect.stringContaining(`/menus/${italianId}`));
});

it('asks in a dialog before another menu deletes session changes, and says so after the removal', async () => {
  const changed = { sessionId: '0190f000-0000-7000-8000-0000000000d2', localStart: '20:00', mode: 'CHANGED' as const };
  const noted = { sessionId: '0190f000-0000-7000-8000-0000000000d3', localStart: '21:00', mode: 'PLANNED' as const, hasNote: true };
  const own = { ...plan, rows: plan.rows.map(row => row.date !== today ? row : { ...row, meals: { ...row.meals, DINNER: set(italian, { sessionsWithChanges: [changed, noted] }) } }) };
  const spy = serve((path, method) => path.startsWith(`/dining/restaurants/${rid}/menu-plan?`) ? own : method !== 'GET' ? { ...empty() } : undefined);
  show(`#/restaurants/${rid}/menus/plan`);
  fireEvent.click(await screen.findByRole('link', { name: /Dinner, .*Italian night, change the menu/ }));
  const dialog = await screen.findByRole('dialog', { name: /Dinner menu for/ });
  expect(within(dialog).queryByText(/has its own changes/)).not.toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: /Remove from/ }));
  // Remove asks first in its own dialog. A session with only a note keeps it, so the dialog names the changed session only.
  let confirm = await screen.findByRole('dialog', { name: `Remove the menu from ${formatDay(today)}?` });
  expect(confirm).toHaveTextContent('The 20:00 session has its own changes to Italian night. They will be deleted, and the session will use the permanent menu.');
  expect(spy).not.toHaveBeenCalledWith(expect.stringContaining('/cells/remove'), 'POST', expect.anything());
  // Back returns to the picker with nothing saved.
  fireEvent.click(within(confirm).getByRole('button', { name: 'Back' }));
  expect(await screen.findByRole('dialog', { name: /Dinner menu for/ })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: /Remove from/ }));
  confirm = await screen.findByRole('dialog', { name: /Remove the menu from/ });
  fireEvent.click(within(confirm).getByRole('button', { name: 'Remove and delete changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/cells/remove`, 'POST', expect.anything()));
  expect(await screen.findByText(/The session changes at 20:00 were removed\./)).toBeInTheDocument();
});

it('says a session that already uses the chosen menu will follow the plan, without a danger action', async () => {
  const same = { sessionId: '0190f000-0000-7000-8000-0000000000d4', localStart: '12:00', mode: 'DIFFERENT' as const, menuId: streetId, menuName: 'Street food' };
  const tomorrow = addDays(today, 1);
  const own = { ...plan, rows: plan.rows.map(row => row.date !== tomorrow ? row : { ...row, meals: { ...row.meals, LUNCH: empty({ sessionsWithChanges: [same] }) } }) };
  const spy = serve((path, method) => path.startsWith(`/dining/restaurants/${rid}/menu-plan?`) ? own : method !== 'GET' ? { ...empty() } : undefined);
  show(`#/restaurants/${rid}/menus/plan`);
  fireEvent.click(await screen.findByRole('link', { name: new RegExp(`Lunch, ${formatDay(tomorrow)}, choose a menu`) }));
  const dialog = await screen.findByRole('dialog', { name: /Lunch menu for/ });
  fireEvent.click(within(dialog).getByRole('radio', { name: /Street food/ }));
  fireEvent.click(within(dialog).getByRole('button', { name: 'Set menu' }));
  const confirm = await screen.findByRole('dialog', { name: `Set Street food for ${formatDay(tomorrow)}?` });
  expect(confirm).toHaveTextContent('The 12:00 session already uses Street food. It will follow the plan from now on.');
  expect(confirm).not.toHaveTextContent(/deleted/);
  // Passengers see the same menu either way, so the action is not a danger action.
  const setButton = within(confirm).getByRole('button', { name: 'Set menu' });
  expect(setButton).not.toHaveClass('danger');
  expect(spy).not.toHaveBeenCalledWith(expect.stringContaining('/menu-plan/cells'), 'PUT', expect.anything());
  fireEvent.click(setButton);
  await waitFor(() => expect(spy).toHaveBeenCalledWith(`/dining/restaurants/${rid}/menu-plan/cells`, 'PUT', expect.objectContaining({ menuId: streetId })));
  expect(await screen.findByText(/The 12:00 session now follows the plan\./)).toBeInTheDocument();
});

it('names the session changes a rotation deletes, and the sessions that will follow the plan, in its review', async () => {
  const items = [{ date: today, menuId: italianId, menuName: 'Italian night', result: 'SET', reason: null, removesChangesAt: ['19:00', '20:30'] },
    { date: addDays(today, 1), menuId: italianId, menuName: 'Italian night', result: 'SET', reason: null, removesChangesAt: [], followsPlanAt: ['18:00'] }];
  serve(path => path.includes('/rotation') ? { items } : undefined);
  show(`#/restaurants/${rid}/menus/rotation?voyage=${voyage.id}`);
  fireEvent.change(await screen.findByLabelText('Meal'), { target: { value: 'DINNER' } });
  fireEvent.click(await screen.findByRole('button', { name: 'Add Italian night' }, { timeout: 4000 }));
  fireEvent.click(screen.getByRole('button', { name: 'Review' }));
  expect(await screen.findByText('Deletes the session changes at 19:00 and 20:30', {}, { timeout: 4000 })).toBeInTheDocument();
  expect(screen.getAllByText(/Deletes the session changes/)).toHaveLength(1);
  expect(screen.getByText('18:00 will follow the plan')).toBeInTheDocument();
});

it('puts Replace file next to Open, with the limits under the published file and no upload area', async () => {
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000fb', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file }), sections: [], note: null, usage: [],
    sessionsWithChanges: [], pendingFile: null, lastFailedFile: null };
  serve(path => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000fb') ? menu : undefined);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000fb`);
  const name = await screen.findByText('full-breakfast.pdf');
  const card = name.closest('.file-card') as HTMLElement;
  expect(within(card).getByRole('link', { name: /Open/ })).toBeInTheDocument();
  expect(within(card).getByRole('button', { name: 'Replace file' })).toHaveAccessibleDescription(/A PDF can have up to 10 pages/);
  expect(card.nextElementSibling).toHaveTextContent('An image can be up to 6000 px on its long side');
  expect(screen.queryByText('Replacement')).not.toBeInTheDocument();
  expect(screen.queryByText('Replace with a new file')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Choose file' })).not.toBeInTheDocument();
  expect(document.querySelector('.drop')).toBeNull();
});

it('publishes the name, meal, and note of a file menu with one Publish changes', async () => {
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000fc', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file, revision: 4 }), sections: [], note: 'Waffles closed',
    usage: [], sessionsWithChanges: [], pendingFile: null, lastFailedFile: null };
  const spy = serve((path, method) => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000fc')
    ? (method === 'PUT' ? { ...menu, name: 'Harbour breakfast' } : menu) : undefined);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000fc`);
  fireEvent.change(await screen.findByLabelText(/^Menu name/), { target: { value: 'Harbour breakfast' } });
  fireEvent.change(screen.getByLabelText(/^Menu note/), { target: { value: '' } });
  expect(screen.queryByRole('button', { name: 'Remove note' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Cancel' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith('/dining/menus/0190f000-0000-7000-8000-0000000000fc', 'PUT', expect.objectContaining({
    expectedRevision: 4, name: 'Harbour breakfast', mealPeriod: 'BREAKFAST', note: null })));
  const sent = spy.mock.calls.find(call => call[1] === 'PUT')?.[2] as Record<string, unknown>;
  expect(sent).not.toHaveProperty('sections');
  expect(await screen.findByText(/Harbour breakfast published/)).toBeInTheDocument();
  // A link to another page, then back to the library, does not show the notice again.
  for (const [tab, name] of [['plan', /^Menu plan/], ['library', /^Menu library/]] as const) {
    window.history.pushState(null, '', `/#/restaurants/${rid}/menus/${tab}`);
    window.dispatchEvent(new HashChangeEvent('hashchange'));
    await waitFor(() => expect(screen.getByRole('link', { name })).toHaveAttribute('aria-current', 'page'));
    expect(screen.queryByText(/Harbour breakfast published/)).not.toBeInTheDocument();
  }
});

it('keeps a passed replacement ready until Publish changes, and can remove it', async () => {
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const ready = { ...file, id: 'f5', originalName: 'full-breakfast-v2.pdf', pages: 3 };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000fd', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file, revision: 6 }), sections: [], note: null,
    usage: [], sessionsWithChanges: [], pendingFile: null, lastFailedFile: null, readyFile: ready };
  let removed = false;
  const spy = serve(path => {
    if (path === '/dining/menu-files/f5/dismiss') { removed = true; return ready; }
    return path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000fd') ? { ...menu, readyFile: removed ? null : ready } : undefined;
  });
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000fd`);
  const name = await screen.findByText('full-breakfast-v2.pdf', { selector: '.fn' });
  const card = name.closest('.file-card') as HTMLElement;
  expect(screen.getByText('Ready to publish')).toBeInTheDocument();
  expect(within(card).getByText('Passengers see it after you publish changes')).toBeInTheDocument();
  expect(within(card).getByRole('link', { name: /Open/ })).toHaveAttribute('href', '/api/v1/staff/dining/menu-files/f5');
  // Publish changes sends the ready file with the menu fields.
  fireEvent.click(screen.getByRole('button', { name: 'Publish changes' }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith('/dining/menus/0190f000-0000-7000-8000-0000000000fd', 'PUT', expect.objectContaining({ expectedRevision: 6, fileId: 'f5' })));
  cleanup(); spy.mockClear();
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000fd`);
  fireEvent.click(await screen.findByRole('button', { name: /^Remove full-breakfast-v2\.pdf/ }));
  await waitFor(() => expect(spy).toHaveBeenCalledWith('/dining/menu-files/f5/dismiss', 'POST', { mutationId: expect.any(String) }));
  await waitFor(() => expect(screen.queryByText('Ready to publish')).not.toBeInTheDocument());
});

it('asks before Cancel leaves unpublished changes, and leaves at once without changes', async () => {
  const menu: Menu = { ...street, sections: [{ id: 's1', name: 'Mains', dishes: [{ id: 'd1', name: 'Laksa', description: '' }] }], note: null,
    usage: [], sessionsWithChanges: [], pendingFile: null, lastFailedFile: null };
  serve(path => path.startsWith(`/dining/menus/${streetId}`) ? menu : undefined);
  show(`#/restaurants/${rid}/menus/${streetId}`);
  const field = await screen.findByLabelText(/^Menu name/);
  await waitFor(() => expect(field).toHaveValue('Street food'));
  fireEvent.change(field, { target: { value: 'Street food night' } });
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  const dialog = await screen.findByRole('dialog', { name: 'Leave without publishing?' });
  expect(dialog).toHaveTextContent('Your changes are not published. Passengers still see the published menu.');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
  expect(screen.getByLabelText(/^Menu name/)).toHaveValue('Street food night');
  // Back to the saved name: nothing to lose, so Cancel leaves without asking.
  fireEvent.change(screen.getByLabelText(/^Menu name/), { target: { value: 'Street food' } });
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  await waitFor(() => expect(window.location.hash).toContain('/menus/library'));
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
});

it('checks a chosen file at once on a new menu and shows the problem in its file card', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/new?meal=DINNER`);
  fireEvent.click(await screen.findByRole('radio', { name: 'PDF or image file' }));
  fireEvent.change(document.getElementById('menu-file') as HTMLInputElement, { target: { files: [new File([new Uint8Array(5 * 1024 * 1024 + 1)], 'huge.pdf', { type: 'application/pdf' })] } });
  const card = (await screen.findByText('huge.pdf', { selector: '.fn' })).closest('.file-card') as HTMLElement;
  expect(card).toHaveClass('bad');
  expect(within(card).getByText('The file is larger than 5 MB.')).toBeInTheDocument();
  expect(within(card).getByRole('button', { name: 'Choose another file' })).toBeInTheDocument();
  expect(document.querySelector('.field-error')).toBeNull();
});

it('asks before a link, Back, or closing the tab leaves unpublished changes', async () => {
  const menu: Menu = { ...street, sections: [{ id: 's1', name: 'Mains', dishes: [{ id: 'd1', name: 'Laksa', description: '' }] }], note: null,
    usage: [], sessionsWithChanges: [], pendingFile: null, lastFailedFile: null };
  serve(path => path.startsWith(`/dining/menus/${streetId}`) ? menu : undefined);
  show(`#/restaurants/${rid}/menus/${streetId}`);
  const field = await screen.findByLabelText(/^Menu name/);
  await waitFor(() => expect(field).toHaveValue('Street food'));
  const unload = () => { const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event); return event.defaultPrevented; };
  expect(unload()).toBe(false);
  fireEvent.change(field, { target: { value: 'Street food night' } });
  // Closing or reloading the tab gets the browser prompt.
  expect(unload()).toBe(true);
  const editor = window.location.hash;
  // A breadcrumb link stays on the page and asks.
  fireEvent.click(screen.getByRole('link', { name: 'Fictional Coral Dining' }));
  expect(await screen.findByRole('dialog', { name: 'Leave without publishing?' })).toBeInTheDocument();
  expect(window.location.hash).toBe(editor);
  fireEvent.click(screen.getByRole('button', { name: 'Keep editing' }));
  // Back changes the address first. The page puts itself back and asks.
  window.history.pushState(null, '', `/#/restaurants/${rid}/menus/library`);
  window.dispatchEvent(new PopStateEvent('popstate'));
  expect(await screen.findByRole('dialog', { name: 'Leave without publishing?' })).toBeInTheDocument();
  expect(window.location.hash).toBe(editor);
  expect(screen.getByLabelText(/^Menu name/)).toHaveValue('Street food night');
  // Leave goes where staff pointed.
  fireEvent.click(screen.getByRole('button', { name: 'Leave without publishing' }));
  await waitFor(() => expect(window.location.hash).toBe(`#/restaurants/${rid}/menus/library`));
});

it('has no Cancel on the permanent menu, and asks before a tab leaves unpublished changes', async () => {
  serve();
  show(`#/restaurants/${rid}/menus/permanent`);
  fireEvent.change(await screen.findByDisplayValue('Sirloin steak'), { target: { value: 'Ribeye steak' } });
  expect(screen.queryByRole('button', { name: 'Cancel' })).not.toBeInTheDocument();
  // A tab link keeps the page and asks.
  const here = window.location.hash;
  fireEvent.click(screen.getByRole('link', { name: /Menu library/ }));
  let dialog = await screen.findByRole('dialog', { name: 'Leave without publishing?' });
  expect(dialog).toHaveTextContent('Your changes to the permanent menu are not published. Passengers still see the published permanent menu.');
  expect(window.location.hash).toBe(here);
  fireEvent.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
  expect(screen.getByDisplayValue('Ribeye steak')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('link', { name: /Menu library/ }));
  dialog = await screen.findByRole('dialog', { name: 'Leave without publishing?' });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Leave without publishing' }));
  await waitFor(() => expect(window.location.hash).toMatch(new RegExp(`^#/restaurants/${rid}/menus/library`)));
});

it('asks before Cancel or Back leaves unpublished session menu changes', async () => {
  const data: SessionMenu = { session: { id: '0190f000-0000-7000-8000-0000000000da', restaurantId: rid, voyageId: voyage.id, sessionDate: today, mealPeriod: 'DINNER', localStart: '20:00', localEnd: '21:45' },
    base: { kind: 'PLANNED', menu: { id: italianId, name: 'Italian night', format: 'DISHES', fileType: null,
      sections: [{ id: 'sec', name: 'Mains', dishes: [{ id: 'd1', name: 'Grilled sea bass', description: 'Herb butter.' }] }] } },
    mode: 'PLANNED', menuId: null, changes: [], note: null, editable: true, revision: 0 };
  serve(path => path === '/dining/sessions/0190f000-0000-7000-8000-0000000000da/menu' ? data : undefined);
  show(`#/restaurants/${rid}/sessions/0190f000-0000-7000-8000-0000000000da/menu?voyage=${voyage.id}`);
  const field = await screen.findByLabelText(/Note for this session/);
  fireEvent.change(field, { target: { value: 'Tasting course at 20:30.' } });
  const here = window.location.hash;
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  let dialog = await screen.findByRole('dialog', { name: 'Leave without publishing?' });
  expect(dialog).toHaveTextContent('Your changes to this session menu are not published. Passengers still see the published menu.');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Keep editing' }));
  window.history.pushState(null, '', `/#/restaurants/${rid}/menus/plan?voyage=${voyage.id}`);
  window.dispatchEvent(new PopStateEvent('popstate'));
  dialog = await screen.findByRole('dialog', { name: 'Leave without publishing?' });
  expect(window.location.hash).toBe(here);
  expect(screen.getByLabelText(/Note for this session/)).toHaveValue('Tasting course at 20:30.');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Leave without publishing' }));
  await waitFor(() => expect(window.location.hash).toBe(`#/restaurants/${rid}/menus/plan?voyage=${voyage.id}`));
});

it('shows the public demo upload refusal message in the existing rejection banner', async () => {
  const demoMessage = 'File uploads are blocked in the public demo. The seeded menus stay available.';
  const file = { id: 'f1', status: 'PASSED' as const, failureReason: null, detectedType: 'PDF' as const, sizeBytes: 1258291, pages: 2,
    originalName: 'full-breakfast.pdf', createdAt: `${today}T03:00:00Z`, createdByName: 'Sam Lee' };
  const menu: Menu = { ...summary('0190f000-0000-7000-8000-0000000000fe', 'Full breakfast', 'BREAKFAST', { format: 'FILE', file }), sections: [], note: null, usage: [],
    sessionsWithChanges: [], pendingFile: null, lastFailedFile: null };
  serve(path => path.startsWith('/dining/menus/0190f000-0000-7000-8000-0000000000fe') ? menu : undefined);
  uploadReturns({ code: 'DEMO_ACCOUNT_PROTECTED', message: demoMessage }, 403);
  show(`#/restaurants/${rid}/menus/0190f000-0000-7000-8000-0000000000fe`);
  await screen.findByText('full-breakfast.pdf');
  fireEvent.change(document.getElementById('menu-file') as HTMLInputElement, {
    target: { files: [new File(['%PDF-1.7'], 'next.pdf', { type: 'application/pdf' })] },
  });
  const alert = await screen.findByText('next.pdf can’t be used.');
  expect(alert.closest('.file-result')).toHaveTextContent(demoMessage);
});
