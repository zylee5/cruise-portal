import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { VenueAccess } from './VenueAccess';
import * as api from '../../shared/staffApi';

const roles = { items: [
  { id: 'role-host', venueType: 'RESTAURANT', name: 'Restaurant host', permissions: ['dining.reservations.access'], revision: 1, assignedStaffCount: 1, assignedVenueCount: 1 },
  { id: 'role-manager', venueType: 'RESTAURANT', name: 'Restaurant manager', permissions: ['dining.sessions.manage'], revision: 1, assignedStaffCount: 0, assignedVenueCount: 0 },
  { id: 'role-coordinator', venueType: 'ACTIVITY_VENUE', name: 'Activity coordinator', permissions: ['activity.sessions.manage'], revision: 1, assignedStaffCount: 0, assignedVenueCount: 0 },
] };
const restaurants = { items: [{ id: 'r-1', name: 'Aurora Dining Room' }, { id: 'r-2', name: 'Tidewater Grill' }] };
const venues = { items: [{ id: 'a-1', name: 'Lido Deck Pool' }, { id: 'a-2', name: 'Starlight Theater' }] };
const current = { items: [
  { venueType: 'ACTIVITY_VENUE', venueId: 'a-2', roleId: 'role-coordinator', roleName: 'Activity coordinator' },
  { venueType: 'RESTAURANT', venueId: 'r-2', roleId: 'role-host', roleName: 'Restaurant host' },
  { venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-host', roleName: 'Restaurant host' },
], assignmentRevision: 7 };

type Handler = (path: string, method: string, body?: unknown) => unknown;
function serve(extra: Handler = () => undefined, assignments: () => unknown = () => current) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    const special = extra(path, method, body);
    if (special instanceof Error) throw special;
    if (special !== undefined) return special;
    if (path === '/accounts/STAFF-000017/assignments' && method === 'GET') return assignments();
    if (path === '/roles') return roles;
    if (path === '/dining/restaurants') return restaurants;
    if (path === '/activity/venues') return venues;
    throw new Error(`Unexpected ${method} ${path}`);
  });
}
const show = (state = 'ACTIVE', onChange = vi.fn(), onSaved = vi.fn(), canOpenRoles = false) => render(<VenueAccess staffId="STAFF-000017" name="Fictional Crew" state={state}
  onAuthenticationRequired={vi.fn()} onChange={onChange} onSaved={onSaved} canOpenRoles={canOpenRoles} />);
async function openEditor() {
  fireEvent.click(await screen.findByRole('button', { name: 'Edit venue access' }));
  return screen.findByRole('dialog', { name: 'Edit venue access' });
}
afterEach(() => { cleanup(); vi.restoreAllMocks(); });

it('lists venue roles read-only, by venue type and name, with one edit button', async () => {
  serve();
  const onChange = vi.fn();
  show('ACTIVE', onChange);
  const table = await screen.findByRole('table', { name: 'Venue access' });
  const rows = within(table).getAllByRole('row').slice(1);
  expect(rows.map(row => within(row).getByRole('rowheader').textContent)).toEqual([
    'Aurora Dining RoomRestaurant', 'Tidewater GrillRestaurant', 'Starlight TheaterActivity venue']);
  expect(within(table).queryByRole('button')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /Change role|Remove/ })).not.toBeInTheDocument();
  expect(screen.queryByText(/One role per venue/)).not.toBeInTheDocument();
  expect(onChange).toHaveBeenCalledWith('STAFF-000017', current.items, expect.objectContaining({ RESTAURANT: restaurants.items }));
});

it('links each role name to its role page only when the viewer can open roles', async () => {
  serve();
  show('ACTIVE', vi.fn(), vi.fn(), true);
  const table = await screen.findByRole('table', { name: 'Venue access' });
  const links = within(table).getAllByRole('link');
  expect(links.map(link => [link.textContent, link.getAttribute('href')])).toEqual([
    ['Restaurant host', '#/roles/role-host'], ['Restaurant host', '#/roles/role-host'], ['Activity coordinator', '#/roles/role-coordinator']]);
  cleanup();
  show();
  const plain = await screen.findByRole('table', { name: 'Venue access' });
  expect(within(plain).getByText('Activity coordinator')).toBeInTheDocument();
  expect(within(plain).queryByRole('link')).not.toBeInTheDocument();
});

it('lists every venue with its own role choices and marks only changed rows, with undo', async () => {
  serve();
  show();
  const dialog = await openEditor();
  expect(within(dialog).getByRole('heading', { name: 'Restaurants' })).toBeInTheDocument();
  expect(within(dialog).getByRole('heading', { name: 'Activity venues' })).toBeInTheDocument();
  const pool = within(dialog).getByLabelText('Lido Deck Pool');
  expect(pool).toHaveValue('');
  expect(within(pool).getAllByRole('option').map(option => option.textContent)).toEqual(['No role', 'Activity coordinator']);
  expect(within(dialog).getByLabelText('Aurora Dining Room')).toHaveValue('role-host');
  expect(within(dialog).queryByText(/Changed from/)).not.toBeInTheDocument();
  expect(within(dialog).queryByText(/^Current:/)).not.toBeInTheDocument();
  expect(within(dialog).getByText('No changes')).toBeInTheDocument();
  expect(within(dialog).getByRole('button', { name: 'Review changes' })).toBeDisabled();

  fireEvent.change(within(dialog).getByLabelText('Aurora Dining Room'), { target: { value: 'role-manager' } });
  const row = within(dialog).getByLabelText('Aurora Dining Room').closest('li')!;
  expect(row).toHaveClass('is-changed');
  expect(row).toHaveTextContent('Changed from Restaurant host');
  expect(within(dialog).getByText('1 change')).toBeInTheDocument();
  expect(within(dialog).getByLabelText('Tidewater Grill').closest('li')).not.toHaveClass('is-changed');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Undo change at Aurora Dining Room' }));
  expect(within(dialog).getByLabelText('Aurora Dining Room')).toHaveValue('role-host');
  expect(within(dialog).getByText('No changes')).toBeInTheDocument();
});

it('reviews added, changed, and removed roles, then saves the complete list once', async () => {
  const request = serve((path, method) => method === 'PUT' ? { items: [
    { venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-manager', roleName: 'Restaurant manager' },
    { venueType: 'ACTIVITY_VENUE', venueId: 'a-1', roleId: 'role-coordinator', roleName: 'Activity coordinator' },
    { venueType: 'ACTIVITY_VENUE', venueId: 'a-2', roleId: 'role-coordinator', roleName: 'Activity coordinator' },
  ], assignmentRevision: 8 } : undefined);
  const onSaved = vi.fn();
  show('ACTIVE', vi.fn(), onSaved);
  const dialog = await openEditor();
  fireEvent.change(within(dialog).getByLabelText('Aurora Dining Room'), { target: { value: 'role-manager' } });
  fireEvent.change(within(dialog).getByLabelText('Tidewater Grill'), { target: { value: '' } });
  fireEvent.change(within(dialog).getByLabelText('Lido Deck Pool'), { target: { value: 'role-coordinator' } });
  expect(within(dialog).getByText('3 changes')).toBeInTheDocument();
  fireEvent.click(within(dialog).getByRole('button', { name: 'Review changes' }));

  const review = await screen.findByRole('dialog', { name: 'Review venue access' });
  expect(within(review).getByRole('region', { name: 'Added' })).toHaveTextContent('Lido Deck PoolActivity coordinator');
  expect(within(review).getByRole('region', { name: 'Changed' })).toHaveTextContent('Aurora Dining RoomRestaurant host → to Restaurant manager');
  const removed = within(review).getByRole('region', { name: 'Removed' });
  expect(removed).toHaveTextContent('Tidewater GrillRestaurant host');
  expect(removed.querySelector('.change-line')).toHaveClass('remove');
  expect(review).not.toHaveTextContent(/none are/i);

  fireEvent.click(within(review).getByRole('button', { name: 'Save changes' }));
  await waitFor(() => expect(request).toHaveBeenCalledWith('/accounts/STAFF-000017/assignments', 'PUT', {
    expectedAssignmentRevision: 7, mutationId: expect.any(String), assignments: expect.arrayContaining([
      { venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-manager' },
      { venueType: 'ACTIVITY_VENUE', venueId: 'a-2', roleId: 'role-coordinator' },
      { venueType: 'ACTIVITY_VENUE', venueId: 'a-1', roleId: 'role-coordinator' },
    ]) }));
  const put = request.mock.calls.filter(call => call[1] === 'PUT');
  expect(put).toHaveLength(1);
  expect((put[0][2] as { assignments: unknown[] }).assignments).toHaveLength(3);
  expect(await screen.findByText('Venue access saved: 1 added, 1 changed, 1 removed.')).toBeInTheDocument();
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  expect(onSaved).toHaveBeenCalledWith('STAFF-000017');
});

it('goes back from the review to the editor with the changes kept', async () => {
  serve();
  show();
  const dialog = await openEditor();
  fireEvent.change(within(dialog).getByLabelText('Lido Deck Pool'), { target: { value: 'role-coordinator' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Review changes' }));
  fireEvent.click(within(await screen.findByRole('dialog', { name: 'Review venue access' })).getByRole('button', { name: 'Back' }));
  expect(within(await screen.findByRole('dialog', { name: 'Edit venue access' })).getByLabelText('Lido Deck Pool')).toHaveValue('role-coordinator');
});

it('after a conflict, saves nothing, explains it in plain words, and shows the current roles', async () => {
  let reads = 0;
  const latest = { items: [{ venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-manager', roleName: 'Restaurant manager' }], assignmentRevision: 9 };
  serve((path, method) => method === 'PUT' ? new api.StaffApiError('REVISION_CONFLICT', 'Revision conflict.', 409) : undefined,
    () => { reads += 1; return reads === 1 ? current : latest; });
  show();
  const dialog = await openEditor();
  fireEvent.change(within(dialog).getByLabelText('Lido Deck Pool'), { target: { value: 'role-coordinator' } });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Review changes' }));
  fireEvent.click(within(await screen.findByRole('dialog', { name: 'Review venue access' })).getByRole('button', { name: 'Save changes' }));
  const editor = await screen.findByRole('dialog', { name: 'Edit venue access' });
  expect(await within(editor).findByText(/Someone else changed this staff member's venue access while you were editing/)).toBeInTheDocument();
  await waitFor(() => expect(within(editor).getByLabelText('Aurora Dining Room')).toHaveValue('role-manager'));
  expect(within(editor).getByLabelText('Lido Deck Pool')).toHaveValue('');
  expect(within(editor).getByText('No changes')).toBeInTheDocument();
});

it('shows an empty state and no edit button for an archived account', async () => {
  serve(undefined, () => ({ items: [], assignmentRevision: 0 }));
  show('ARCHIVED');
  expect(await screen.findByText('No venue roles. This staff member cannot use any venue operation.')).toBeInTheDocument();
  expect(screen.getByText('Archived accounts cannot change venue access.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Edit venue access' })).not.toBeInTheDocument();
});
