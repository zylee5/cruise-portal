import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { App } from './App';

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });
it('capitalizes the actual Staff ID while preserving password case and supports visibility', async () => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: false, status: 401 }));
  render(<App />);
  const id = screen.getByLabelText('Staff ID');
  fireEvent.change(id, { target: { value: 'staff-000001' } });
  expect(id).toHaveValue('STAFF-000001');
  const password = screen.getByLabelText('Password');
  fireEvent.change(password, { target: { value: 'MixedCase' } });
  expect(password).toHaveValue('MixedCase');
  fireEvent.click(screen.getByRole('button', { name: 'Show password' }));
  expect(password).toHaveAttribute('type', 'text');
});
it('signs in with CSRF and signs out using fresh CSRF state', async () => {
  const fetch = vi.fn()
    .mockResolvedValueOnce({ ok: false, status: 401 })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'test-csrf' }) })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ staffId: 'STAFF-000001' }) })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'fresh-csrf' }) })
    .mockResolvedValueOnce({ ok: true });
  vi.stubGlobal('fetch', fetch);
  render(<App />);
  fireEvent.change(screen.getByLabelText('Staff ID'), { target: { value: 'staff-000001' } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'MixedCase' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  await screen.findByRole('heading', { name: 'Signed in' });
  expect(fetch).toHaveBeenCalledWith('/api/v1/staff/auth/login', expect.objectContaining({
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': 'test-csrf' },
    body: JSON.stringify({ staffId: 'STAFF-000001', password: 'MixedCase' }),
  }));
  fireEvent.click(screen.getByRole('button', { name: 'Sign out' }));
  await screen.findByRole('button', { name: 'Sign in' });
});

it.each([
  ['DEEDD', 400, 'INVALID_REQUEST', 'Check the supplied information.'],
  ['STAFF-999999', 401, 'INVALID_CREDENTIALS', 'Sign-in failed. Check your Staff ID and password.'],
  ['STAFF-000001', 401, 'INVALID_CREDENTIALS', 'Sign-in failed. Check your Staff ID and password.'],
])('shows the same sign-in failure for rejected credentials: %s', async (staffId, status, code, message) => {
  vi.stubGlobal('fetch', vi.fn()
    .mockResolvedValueOnce({ ok: false, status: 401 })
    .mockResolvedValueOnce({ ok: true, json: async () => ({ token: 'test-csrf' }) })
    .mockResolvedValueOnce({ ok: false, status, json: async () => ({ code, message }) })
    .mockResolvedValueOnce({ ok: false, status: 401 }));
  render(<App />);
  fireEvent.change(screen.getByLabelText('Staff ID'), { target: { value: staffId } });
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
  fireEvent.change(screen.getByLabelText('Staff ID'), { target: { value: 'STAFF-000001' } });
  fireEvent.change(screen.getByLabelText('Password'), { target: { value: 'wrong' } });
  fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
  expect(await screen.findByRole('alert')).toHaveTextContent(message);
});
