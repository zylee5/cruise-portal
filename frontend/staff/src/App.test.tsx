import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { App } from './App';
import { initials } from './shell/PortalFrame';
import * as api from './shared/staffApi';

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });
it('capitalizes the actual Staff ID while preserving password case and supports visibility', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: false, status: 401 }));
  render(<App />);
  const id = await screen.findByLabelText('Staff ID');
  fireEvent.change(id, { target: { value: 'staff-000001' } });
  expect(id).toHaveValue('STAFF-000001');
  const password = screen.getByLabelText('Password');
  fireEvent.change(password, { target: { value: 'MixedCase' } });
  expect(password).toHaveValue('MixedCase');
  fireEvent.click(screen.getByRole('button', { name: 'Show password' }));
  expect(password).toHaveAttribute('type', 'text');
  expect(screen.getByRole('button', { name: 'Hide password' })).toHaveAttribute('aria-pressed', 'true');
});
it('names the portal in the brand panel and reports empty fields in an error summary without a request', async () => {
  const fetch = vi.fn().mockResolvedValue({ ok: false, status: 401 });
  vi.stubGlobal('fetch', fetch);
  render(<App />);
  expect(await screen.findByRole('heading', { level: 1, name: 'Sign in' })).toBeInTheDocument();
  expect(within(screen.getByRole('banner')).getByText('Staff portal')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  const summary = await screen.findByRole('alert');
  expect(summary).toHaveTextContent("Some details aren't valid. Check the highlighted fields.");
  await waitFor(() => expect(summary).toHaveFocus());
  expect(within(summary).getByRole('link', { name: 'Staff ID: Enter your Staff ID.' })).toBeInTheDocument();
  expect(within(summary).getByRole('link', { name: 'Password: Enter your password.' })).toBeInTheDocument();
  expect(screen.getByLabelText('Staff ID')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByLabelText('Password')).toHaveAccessibleDescription('Enter your password.');
  expect(fetch).toHaveBeenCalledTimes(1);
});
it('signs in with CSRF and signs out using fresh CSRF state', async () => {
  const fetch = vi.fn()
    .mockResolvedValueOnce({ ok: false, status: 401 })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'test-csrf' }) })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ staffId: 'STAFF-000001' }) })
    // R-01: staff without administrative permissions check whether they can see a restaurant.
    .mockResolvedValueOnce({ ok: true, status: 200, json: async () => ({ items: [] }) })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'fresh-csrf' }) })
    .mockResolvedValueOnce({ ok: true });
  vi.stubGlobal('fetch', fetch);
  render(<App />);
  fireEvent.change(await screen.findByLabelText('Staff ID'), { target: { value: 'staff-000001' } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'MixedCase' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  await screen.findByRole('button', { name: 'Sign out' });
  await screen.findByText("You are signed in. Your account doesn't have access to any portal functions yet.");
  expect(fetch).toHaveBeenCalledWith('/api/v1/staff/dining/restaurants', expect.anything());
  expect(fetch).toHaveBeenCalledWith('/api/v1/staff/auth/login', expect.objectContaining({
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': 'test-csrf' },
    body: JSON.stringify({ staffId: 'STAFF-000001', password: 'MixedCase' }),
  }));
  fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
  await screen.findByRole('button', { name: 'Sign in' });
});

it.each([
  ['DEEDD', 400, 'INVALID_REQUEST', 'Some details aren\'t valid. Check the highlighted fields.'],
  ['STAFF-999999', 401, 'INVALID_CREDENTIALS', 'Sign-in failed. Check your Staff ID and password.'],
  ['STAFF-000001', 401, 'INVALID_CREDENTIALS', 'Sign-in failed. Check your Staff ID and password.'],
])('shows the same sign-in failure for rejected credentials: %s', async (staffId, status, code, message) => {
  vi.stubGlobal('fetch', vi.fn()
    .mockResolvedValueOnce({ ok: false, status: 401 })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'test-csrf' }) })
    .mockResolvedValueOnce({ ok: false, status, json: async () => ({ code, message }) })
    .mockResolvedValueOnce({ ok: false, status: 401 }));
  render(<App />);
  fireEvent.change(await screen.findByLabelText('Staff ID'), { target: { value: staffId } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Sign-in failed. Check your Staff ID and password.');
  expect(screen.getByLabelText('Staff ID')).toHaveValue(staffId);
  expect(screen.getByLabelText('Password')).toHaveValue('');
});

it.each([
  [429, 'LOGIN_RESTRICTED', 'Sign-in is temporarily restricted. Try again later.'],
  [403, 'CSRF_INVALID', 'Refresh this page and try again.'],
  [503, 'SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.'],
])('preserves other login error messages: %s', async (status, code, message) => {
  vi.stubGlobal('fetch', vi.fn()
    .mockResolvedValueOnce({ ok: false, status: 401 })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'test-csrf' }) })
    .mockResolvedValueOnce({ ok: false, status, json: async () => ({ code, message }) })
    .mockResolvedValueOnce({ ok: false, status: 401 }));
  render(<App />);
  fireEvent.change(await screen.findByLabelText('Staff ID'), { target: { value: 'STAFF-000001' } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  expect(await screen.findByRole('alert')).toHaveTextContent(message);
});

it.each([
  ['Alex Lee', 'AL'],
  ['  maria   de la cruz ', 'MC'],
  ['Ólafur', 'Ó'],
  ['', ''],
])('derives user-area initials from the first and last words: %s', (name, expected) => {
  expect(initials(name)).toBe(expected);
});

function signedIn(body: Record<string, unknown>) {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: true, status: 200, json: async () => ({ passwordChangeRequired: false, ...body }) }));
  render(<App />);
}

it('shows the signed-in user name and Staff ID and hides navigation without permission', async () => {
  signedIn({ staffId: 'STAFF-000007', fullName: 'Fictional Deck Officer', administrativePermissions: [] });
  await screen.findByRole('button', { name: 'Menu' });
  const banner = screen.getByRole('banner');
  expect(within(banner).getByText('Fictional Deck Officer')).toBeInTheDocument();
  expect(within(banner).getByText(/STAFF-000007/)).toHaveTextContent('Staff ID: STAFF-000007');
  expect(within(banner).getByText('FO')).toHaveAttribute('aria-hidden', 'true');
  // The restaurant list has no items for this staff member, so no Dining navigation shows.
  expect(await screen.findByRole('heading', { level: 1 })).toHaveTextContent('Staff portal');
  expect(screen.queryByRole('navigation')).not.toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'Staff accounts' })).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Sign out' })).toBeInTheDocument();
});

it('shows only the Staff ID when the session has no name', async () => {
  signedIn({ staffId: 'STAFF-000008', fullName: null, administrativePermissions: [] });
  await screen.findByRole('button', { name: 'Menu' });
  const banner = screen.getByRole('banner');
  expect(within(banner).getByText(/STAFF-000008/)).toBeInTheDocument();
  expect(banner.querySelector('.avatar')).toBeNull();
});

it('keeps the forced password change outside the shell with Staff ID and Sign out', async () => {
  signedIn({ staffId: 'STAFF-000009', passwordChangeRequired: true });
  expect(await screen.findByRole('heading', { name: 'Change password' })).toBeInTheDocument();
  expect(screen.queryByRole('complementary')).not.toBeInTheDocument();
  expect(screen.getByText('STAFF-000009')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Sign out' })).toBeInTheDocument();
});

it('opens the navigation drawer, closes it with Escape, and returns focus to the menu button', async () => {
  vi.stubGlobal('fetch', vi.fn(async (url: string) => url.endsWith('/auth/session')
    ? { ok: true, status: 200, json: async () => ({ staffId: 'STAFF-000001', fullName: 'Fictional Administrator', passwordChangeRequired: false, administrativePermissions: ['staff.accounts.manage'] }) }
    : { ok: false, status: 503, json: async () => ({ code: 'SERVICE_UNAVAILABLE', message: 'The service is unavailable. Try again later.' }) }));
  render(<App />);
  const link = await screen.findByRole('link', { name: 'Staff accounts' });
  expect(link).toHaveAttribute('aria-current', 'page');
  const menu = screen.getByRole('button', { name: 'Menu' });
  expect(menu).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(menu);
  expect(menu).toHaveAttribute('aria-expanded', 'true');
  await waitFor(() => expect(screen.getByRole('button', { name: 'Close menu' })).toHaveFocus());
  expect(document.querySelector('.shell-body')).toHaveAttribute('inert');
  fireEvent.keyDown(document.body, { key: 'Escape' });
  expect(menu).toHaveAttribute('aria-expanded', 'false');
  await waitFor(() => expect(menu).toHaveFocus());
  expect(document.querySelector('.shell-body')).not.toHaveAttribute('inert');
});

it('does not draw the sign-in form while the session check runs, then shows the portal for a signed-in user', async () => {
  let answer!: (value: unknown) => void;
  vi.stubGlobal('fetch', vi.fn(() => new Promise(resolve => { answer = resolve; })));
  render(<App />);
  expect(screen.queryByLabelText('Staff ID')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Sign in' })).not.toBeInTheDocument();
  // The frame of the sign-in page (brand panel and card) must not show either.
  expect(document.querySelector('.auth-frame')).toBeNull();
  expect(screen.queryByRole('heading', { name: 'Sign in' })).not.toBeInTheDocument();
  expect(screen.getByText('Checking your session…')).toBeInTheDocument();
  answer({ ok: true, status: 200, json: async () => ({ staffId: 'STAFF-000001', fullName: 'Fictional Administrator', passwordChangeRequired: false, administrativePermissions: [] }) });
  await screen.findByRole('button', { name: 'Menu' });
  expect(screen.queryByLabelText('Staff ID')).not.toBeInTheDocument();
});

it('shows the sign-in form once the session check says nobody is signed in', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: false, status: 401 }));
  render(<App />);
  expect(await screen.findByLabelText('Staff ID')).toBeInTheDocument();
  expect(screen.queryByText('Checking your session…')).not.toBeInTheDocument();
});

it('shows the role label on the second line and keeps the Staff ID in the accessible text and tooltip', async () => {
  signedIn({ staffId: 'STAFF-000017', fullName: 'Fictional Host', administrativePermissions: [], roleLabel: 'Multiple venue roles' });
  await screen.findByRole('button', { name: 'Menu' });
  const banner = screen.getByRole('banner');
  const line = within(banner).getByText(/Multiple venue roles/);
  expect(line).toHaveTextContent('Role: Multiple venue roles. Staff ID: STAFF-000017');
  expect(line.querySelectorAll('.sr-only')).toHaveLength(2);
  expect(banner.querySelector('.user-area')).toHaveAttribute('title', 'Staff ID: STAFF-000017');
});

it('opens the first permitted area after sign-out and sign-in, not the area opened before sign-out', async () => {
  vi.spyOn(api, 'staffApi').mockResolvedValue({ items: [] });
  const admin = { staffId: 'STAFF-000001', fullName: 'Fictional Administrator', passwordChangeRequired: false,
    administrativePermissions: ['staff.roles.manage', 'staff.accounts.manage'] };
  vi.stubGlobal('fetch', vi.fn(async (url: string) => url.endsWith('/csrf') ? { ok: true, json: async () => ({ token: 'test-csrf' }) }
    : url.endsWith('/logout') ? { ok: true } : { ok: true, status: 200, json: async () => admin }));
  render(<App />);
  expect(await screen.findByRole('heading', { level: 1, name: 'Staff accounts' })).toBeInTheDocument();
  window.history.pushState(null, '', '/#/roles');
  window.dispatchEvent(new HashChangeEvent('hashchange'));
  expect(await screen.findByRole('heading', { level: 1, name: 'Roles' })).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
  fireEvent.change(await screen.findByLabelText('Staff ID'), { target: { value: 'staff-000001' } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'MixedCase' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  expect(await screen.findByRole('heading', { level: 1, name: 'Staff accounts' })).toBeInTheDocument();
  expect(window.location.hash).toBe('');
});

it('shows Roles in the navigation only with role permission and opens it from the address', async () => {
  vi.spyOn(api, 'staffApi').mockResolvedValue({ items: [] });
  window.history.replaceState(null, '', '/#/roles');
  signedIn({ staffId: 'STAFF-000001', fullName: 'Fictional Administrator', roleLabel: 'Administrator',
    administrativePermissions: ['staff.roles.manage', 'staff.accounts.manage'] });
  expect(await screen.findByRole('heading', { level: 1, name: 'Roles' })).toBeInTheDocument();
  const navigation = screen.getByRole('navigation', { name: 'Administration' });
  expect(within(navigation).getByRole('link', { name: 'Roles' })).toHaveAttribute('aria-current', 'page');
  expect(within(navigation).getByRole('link', { name: 'Staff accounts' })).not.toHaveAttribute('aria-current');
  cleanup();

  window.history.replaceState(null, '', '/#/roles');
  signedIn({ staffId: 'STAFF-000002', fullName: 'Fictional Clerk', administrativePermissions: ['staff.accounts.manage'] });
  expect(await screen.findByRole('heading', { level: 1, name: 'Staff accounts' })).toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'Roles' })).not.toBeInTheDocument();
});
