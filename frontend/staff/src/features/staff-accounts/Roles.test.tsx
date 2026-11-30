import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { Roles } from './Roles';
import * as api from '../../shared/staffApi';

const host = { id: '0190f000-0000-7000-8000-000000000001', venueType: 'RESTAURANT', name: 'Restaurant host',
  permissions: ['dining.attendance.scan', 'dining.reservations.access'], revision: 3, assignedStaffCount: 2, assignedVenueCount: 2 };
const editor = { id: '0190f000-0000-7000-8000-000000000002', venueType: 'RESTAURANT', name: 'Menu editor',
  permissions: ['dining.menus.manage'], revision: 1, assignedStaffCount: 0, assignedVenueCount: 0 };
const coordinator = { id: '0190f000-0000-7000-8000-000000000003', venueType: 'ACTIVITY_VENUE', name: 'Activity coordinator',
  permissions: ['activity.sessions.manage'], revision: 1, assignedStaffCount: 1, assignedVenueCount: 1 };
const restaurants = { items: [{ id: 'r-1', name: 'Aurora Dining Room' }, { id: 'r-2', name: 'Tidewater Grill' }] };
const preview = {
  affected: [
    { staffId: 'STAFF-000014', name: 'Fictional Host One', venues: [{ venueType: 'RESTAURANT', venueId: 'r-1' }] },
    { staffId: 'STAFF-000017', name: 'Fictional Host Two', venues: [{ venueType: 'RESTAURANT', venueId: 'r-1' }, { venueType: 'RESTAURANT', venueId: 'r-2' }] },
  ],
  addedPermissions: ['dining.sessions.manage'], removedPermissions: ['dining.attendance.scan'], revision: 3, impactToken: 'token-1',
};

const hostStaff = { items: [
  { staffId: 'STAFF-000014', name: 'Fictional Host One', accountState: 'ACTIVE',
    venues: [{ venueType: 'RESTAURANT', venueId: 'r-2' }, { venueType: 'RESTAURANT', venueId: 'r-1' }] },
  { staffId: 'STAFF-000017', name: 'Fictional Host Two', accountState: 'DISABLED', venues: [{ venueType: 'RESTAURANT', venueId: 'r-2' }] },
] };

type Handler = (path: string, method: string, body?: unknown) => unknown;
function serve(handler: Handler) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    const result = handler(path, method, body);
    if (result instanceof Error) throw result;
    return result;
  });
}
const base: Handler = path => {
  if (path === '/roles') return { items: [host, editor, coordinator] };
  if (path === '/dining/restaurants') return restaurants;
  if (path === '/activity/venues') return { items: [] };
  if (path === `/roles/${host.id}/assignments`) return hostStaff;
  if (path.endsWith('/assignments')) return { items: [] };
  return undefined;
};

beforeEach(() => { window.history.replaceState(null, '', '/#/roles'); });
afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });

it('groups roles by venue type with permission labels and assignment counts', async () => {
  serve(base);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  const restaurantGroup = await screen.findByRole('region', { name: 'Restaurant roles' });
  const activityGroup = screen.getByRole('region', { name: 'Activity venue roles' });
  expect(within(restaurantGroup).getByText('2 roles')).toBeInTheDocument();
  expect(within(activityGroup).getByText('1 role')).toBeInTheDocument();
  const hostRow = within(restaurantGroup).getByRole('link', { name: 'Restaurant host' }).closest('tr')!;
  // Catalog order, not server order.
  expect(within(hostRow).getAllByRole('listitem').map(item => item.textContent)).toEqual(['Reservation access', 'Attendance scans']);
  expect(within(hostRow).getByText('2 staff · 2 venues')).toBeInTheDocument();
  expect(within(restaurantGroup).getByText('Not assigned')).toBeInTheDocument();
  expect(within(activityGroup).getByRole('link', { name: 'Activity coordinator' })).toHaveAttribute('href', `#/roles/${coordinator.id}`);
});

it('validates a new role locally, resets permissions when the venue type changes, and creates it once valid', async () => {
  const request = serve((path, method, body) => method === 'POST' && path === '/roles'
    ? { ...coordinator, id: '0190f000-0000-7000-8000-000000000009', name: (body as { name: string }).name } : base(path, method, body));
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.click(await screen.findByRole('button', { name: 'Create role' }));
  await screen.findByLabelText('Role name');
  fireEvent.click(screen.getByRole('button', { name: 'Create role' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Check the highlighted fields.');
  expect(screen.getByLabelText('Role name')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByText('This role has no permissions. Select one or more.', { selector: '.field-error' })).toBeInTheDocument();
  expect(request.mock.calls.some(call => call[1] === 'POST')).toBe(false);

  fireEvent.click(screen.getByLabelText(/Reservation access/));
  fireEvent.click(screen.getByLabelText(/^Activity venue/));
  expect(screen.queryByLabelText(/Reservation access/)).not.toBeInTheDocument();
  expect(screen.getAllByRole('checkbox').every(box => !(box as HTMLInputElement).checked)).toBe(true);
  fireEvent.change(screen.getByLabelText('Role name'), { target: { value: '  Pool deck lead  ' } });
  fireEvent.click(screen.getByLabelText(/Actual time confirmation/));
  fireEvent.click(screen.getByLabelText(/^Session management/));
  fireEvent.click(screen.getByRole('button', { name: 'Create role' }));
  await waitFor(() => expect(request).toHaveBeenCalledWith('/roles', 'POST', expect.objectContaining({
    venueType: 'ACTIVITY_VENUE', name: 'Pool deck lead', permissions: ['activity.sessions.manage', 'activity.actual-times.confirm'],
    mutationId: expect.any(String),
  })));
  expect(await screen.findByText('Role "Pool deck lead" created.')).toBeInTheDocument();
  expect(window.location.hash).toBe('#/roles');
});

it('rejects a role name longer than 60 characters before any request', async () => {
  const request = serve(base);
  window.history.replaceState(null, '', '/#/roles/new');
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.change(await screen.findByLabelText('Role name'), { target: { value: 'x'.repeat(61) } });
  fireEvent.click(screen.getByLabelText(/Menu management/));
  fireEvent.click(screen.getByRole('button', { name: 'Create role' }));
  expect(await screen.findByText('Use 60 characters or fewer.')).toBeInTheDocument();
  expect(request.mock.calls.some(call => call[1] === 'POST')).toBe(false);
});

it('shows a taken name next to the name field', async () => {
  serve((path, method, body) => method === 'POST'
    ? new api.StaffApiError('ROLE_NAME_TAKEN', 'A role with this name exists.', 409) : base(path, method, body));
  window.history.replaceState(null, '', '/#/roles/new');
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.change(await screen.findByLabelText('Role name'), { target: { value: 'Restaurant host' } });
  fireEvent.click(screen.getByLabelText(/Menu management/));
  fireEvent.click(screen.getByRole('button', { name: 'Create role' }));
  expect(await screen.findByText('Another role of this venue type has this name. Choose a different name.')).toBeInTheDocument();
  expect(screen.getByLabelText('Role name')).toHaveAttribute('aria-invalid', 'true');
});

it('reviews a change with added and removed permissions and affected staff, then confirms with the preview token', async () => {
  const request = serve((path, method, body) => {
    if (path === `/roles/${host.id}/preview`) return preview;
    if (method === 'PUT') return { ...host, revision: 4 };
    return base(path, method, body);
  });
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  expect(await screen.findByRole('heading', { level: 1, name: 'Restaurant host' })).toBeInTheDocument();
  expect(screen.getByText('Restaurant role', { selector: '.venue-sub' })).toBeInTheDocument();
  const review = screen.getByRole('button', { name: 'Review change' });
  expect(review).toBeDisabled();
  fireEvent.click(screen.getByLabelText(/Attendance scans/));
  fireEvent.click(screen.getByLabelText(/^Session management/));
  fireEvent.click(review);

  const dialog = await screen.findByRole('dialog', { name: 'Review role change' });
  expect(request).toHaveBeenCalledWith(`/roles/${host.id}/preview`, 'POST', { name: 'Restaurant host', permissions: ['dining.reservations.access', 'dining.sessions.manage'] });
  expect(within(dialog).getByText('Session management').closest('li')).toHaveClass('diff-add');
  expect(within(dialog).getByText('Attendance scans').closest('li')).toHaveClass('diff-remove');
  expect(within(dialog).getByText('2 staff at 2 venues affected')).toBeInTheDocument();
  const second = within(dialog).getByRole('row', { name: /Fictional Host Two/ });
  expect(second).toHaveTextContent('STAFF-000017');
  expect(second).toHaveTextContent('Aurora Dining Room, Tidewater Grill');

  fireEvent.click(within(dialog).getByRole('button', { name: 'Confirm change' }));
  await waitFor(() => expect(request).toHaveBeenCalledWith(`/roles/${host.id}`, 'PUT', expect.objectContaining({
    name: 'Restaurant host', permissions: ['dining.reservations.access', 'dining.sessions.manage'],
    expectedRevision: 3, impactToken: 'token-1', confirmed: true, mutationId: expect.any(String),
  })));
  expect(await screen.findByText('Role "Restaurant host" changed. The change applies now.')).toBeInTheDocument();
});

it('shows the updated review when the role or its assignments changed after the preview', async () => {
  let puts = 0;
  const request = serve((path, method, body) => {
    if (path === `/roles/${host.id}/preview`) return puts === 0 ? preview : { ...preview, impactToken: 'token-2',
      affected: [...preview.affected, { staffId: 'STAFF-000021', name: 'Fictional Host Three', venues: [{ venueType: 'RESTAURANT', venueId: 'r-2' }] }] };
    if (method === 'PUT') { puts += 1; return puts === 1 ? new api.StaffApiError('PREVIEW_STALE', 'Stale preview.', 409) : { ...host, revision: 4 }; }
    return base(path, method, body);
  });
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.click(await screen.findByLabelText(/Menu management/));
  fireEvent.click(screen.getByRole('button', { name: 'Review change' }));
  const dialog = await screen.findByRole('dialog', { name: 'Review role change' });
  fireEvent.click(within(dialog).getByRole('button', { name: 'Confirm change' }));
  expect(await within(dialog).findByRole('alert')).toHaveTextContent('changed after you opened the review');
  expect(within(dialog).getByText('3 staff at 2 venues affected')).toBeInTheDocument();
  const firstId = (request.mock.calls.find(call => call[1] === 'PUT')![2] as { mutationId: string }).mutationId;
  fireEvent.click(within(dialog).getByRole('button', { name: 'Confirm change' }));
  await waitFor(() => expect(request.mock.calls.filter(call => call[1] === 'PUT')).toHaveLength(2));
  const retry = request.mock.calls.filter(call => call[1] === 'PUT')[1][2] as { impactToken: string; mutationId: string };
  expect(retry.impactToken).toBe('token-2');
  expect(retry.mutationId).not.toBe(firstId);
});

it('says when no staff are affected and only the name changes', async () => {
  serve((path, method, body) => path.endsWith('/preview')
    ? { affected: [], addedPermissions: [], removedPermissions: [], revision: 1, impactToken: 't' } : base(path, method, body));
  window.history.replaceState(null, '', `/#/roles/${editor.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.change(await screen.findByLabelText('Role name'), { target: { value: 'Menu writer' } });
  fireEvent.click(screen.getByRole('button', { name: 'Review change' }));
  const dialog = await screen.findByRole('dialog', { name: 'Review role change' });
  expect(within(dialog).getByText('No staff affected')).toBeInTheDocument();
  expect(within(dialog).getByText('Only the role name changes.')).toBeInTheDocument();
  expect(within(dialog).queryByRole('table')).not.toBeInTheDocument();
});

it('blocks deleting an assigned role and deletes an unassigned role after confirmation', async () => {
  const request = serve((path, method, body) => method === 'POST' && path.endsWith('/delete') ? null : base(path, method, body));
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  const view = render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  expect(await screen.findByText('You cannot delete this role. It is assigned to 2 staff at 2 venues. Remove these assignments first.')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Delete role' })).toBeDisabled();
  view.unmount();

  window.history.replaceState(null, '', `/#/roles/${editor.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.click(await screen.findByRole('button', { name: 'Delete role' }));
  const dialog = await screen.findByRole('dialog', { name: 'Delete role?' });
  expect(within(dialog).getByRole('button', { name: 'Delete role' })).toHaveClass('danger');
  fireEvent.click(within(dialog).getByRole('button', { name: 'Delete role' }));
  await waitFor(() => expect(request).toHaveBeenCalledWith(`/roles/${editor.id}/delete`, 'POST',
    expect.objectContaining({ expectedRevision: 1, confirmed: true, mutationId: expect.any(String) })));
  expect(await screen.findByText('Role "Menu editor" deleted.')).toBeInTheDocument();
});

it('keeps the review usable without venue names when the administrator cannot read venues', async () => {
  serve((path, method, body) => {
    if (path === '/dining/restaurants' || path === '/activity/venues') return new api.StaffApiError('ACCESS_DENIED', 'Access denied.', 403);
    if (path.endsWith('/preview')) return preview;
    return base(path, method, body);
  });
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  fireEvent.click(await screen.findByLabelText(/Menu management/));
  fireEvent.click(screen.getByRole('button', { name: 'Review change' }));
  const dialog = await screen.findByRole('dialog', { name: 'Review role change' });
  expect(within(dialog).getAllByText('Restaurant (name not available)').length).toBeGreaterThan(0);
});

it('lists the assigned staff with links, status, and venues in name order, below the form', async () => {
  serve(base);
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  const card = await screen.findByRole('region', { name: 'Assigned staff' });
  expect(within(card).getByText('2 staff at 2 venues')).toBeInTheDocument();
  expect(screen.queryByText(/Venue type:/)).not.toBeInTheDocument();
  const one = await within(card).findByRole('row', { name: /Fictional Host One/ });
  expect(within(one).getByRole('link', { name: 'Fictional Host One' })).toHaveAttribute('href', '#/accounts/STAFF-000014');
  expect(within(one).getAllByRole('listitem').map(item => item.textContent)).toEqual(['Aurora Dining Room', 'Tidewater Grill']);
  expect(within(one).getByText('Active')).toHaveClass('status-chip');
  const two = within(card).getByRole('row', { name: /Fictional Host Two/ });
  expect(two).toHaveTextContent('STAFF-000017');
  expect(within(two).getByText('Disabled')).toHaveClass('status-disabled');
  // The card sits between the edit form and Delete role.
  const form = document.querySelector('form.role-form')!;
  const deleteZone = screen.getByRole('region', { name: 'Delete role' });
  expect(form.compareDocumentPosition(card) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  expect(card.compareDocumentPosition(deleteZone) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
});

it('shows names without links when the viewer cannot open accounts, and venue types when names cannot load', async () => {
  serve((path, method, body) => path === '/dining/restaurants' || path === '/activity/venues'
    ? new api.StaffApiError('ACCESS_DENIED', 'Access denied.', 403) : base(path, method, body));
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts={false} />);
  const card = await screen.findByRole('region', { name: 'Assigned staff' });
  const one = await within(card).findByRole('row', { name: /Fictional Host One/ });
  expect(within(card).queryByRole('link')).not.toBeInTheDocument();
  expect(within(card).queryByText('›')).not.toBeInTheDocument();
  expect(within(one).getAllByRole('listitem').map(item => item.textContent))
    .toEqual(['Restaurant (name not available)', 'Restaurant (name not available)']);
});

it('says when no staff have the role, without a count', async () => {
  serve(base);
  window.history.replaceState(null, '', `/#/roles/${editor.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  const card = await screen.findByRole('region', { name: 'Assigned staff' });
  expect(await within(card).findByText('No staff have this role.')).toBeInTheDocument();
  expect(within(card).queryByText(/staff at/)).not.toBeInTheDocument();
});

it('keeps the form and counts usable when the assigned staff cannot load', async () => {
  serve((path, method, body) => path.endsWith('/assignments')
    ? new api.StaffApiError('SERVICE_UNAVAILABLE', 'The service is unavailable.', 503) : base(path, method, body));
  window.history.replaceState(null, '', `/#/roles/${host.id}`);
  render(<Roles onAuthenticationRequired={vi.fn()} canOpenAccounts />);
  const card = await screen.findByRole('region', { name: 'Assigned staff' });
  expect(await within(card).findByRole('alert')).toHaveTextContent('Assigned staff could not load. Try again later.');
  expect(within(card).getByRole('alert').closest('.load-error')).not.toBeNull();
  expect(within(card).getByText('2 staff at 2 venues')).toBeInTheDocument();
  fireEvent.click(screen.getByLabelText(/Menu management/));
  expect(screen.getByRole('button', { name: 'Review change' })).toBeEnabled();
});

it('reports an ended session', async () => {
  const ended = vi.fn();
  serve(() => new api.StaffApiError('AUTHENTICATION_REQUIRED', 'Authentication required.', 401));
  render(<Roles onAuthenticationRequired={ended} canOpenAccounts />);
  await waitFor(() => expect(ended).toHaveBeenCalled());
});
