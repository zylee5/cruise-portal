import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { StaffAccounts } from './StaffAccounts';
import { PasswordChange } from './PasswordChange';
import * as api from './staffApi';

afterEach(() => { cleanup(); vi.restoreAllMocks(); window.history.replaceState(null, '', '/'); });
const page = { items: [{ staffId: 'STAFF-000001', name: 'Fictional Administrator', state: 'ACTIVE', revision: 1, activated: true }],
  nextCursor: null, countries: [{ code: 'MY', name: 'Malaysia' }], shipLocalDate: '2026-11-30' };

it('lists staff without archive or delete controls and warns without blocking an expired passport', async () => {
  vi.spyOn(api, 'staffApi').mockResolvedValue(page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  expect(screen.queryByRole('button', { name: /archive|delete/i })).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByLabelText('Expiration date');
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2027-02-28' } });
  expect(screen.getByText(/This passport is expired or expires within three months/)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Create account' })).toBeEnabled();
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2027-03-01' } });
  expect(screen.queryByText(/This passport is expired or expires within three months/)).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Document type'), { target: { value: 'NATIONAL_ID' } });
  expect(screen.getByLabelText(/Expiration date/)).not.toBeRequired();
});

it('keeps the mutation identifier when explicitly retrying an uncertain account creation', async () => {
  const request = vi.spyOn(api, 'staffApi').mockResolvedValueOnce(page).mockResolvedValueOnce(page)
    .mockRejectedValue(new Error('The change could not be confirmed. Try again.'));
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByLabelText('Full name');
  fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Fictional Crew' } });
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-01-01' } });
  fireEvent.change(screen.getByLabelText('Issuing country'), { target: { value: 'MY' } });
  fireEvent.change(screen.getByLabelText('Document number'), { target: { value: 'FICTIONAL-42' } });
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2030-01-01' } });
  fireEvent.change(screen.getByLabelText('Temporary password'), { target: { value: 'Fictional temporary phrase 42' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByRole('alert');
  const first = request.mock.calls[2][2];
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await waitFor(() => expect(request).toHaveBeenCalledTimes(4));
  expect(request.mock.calls[3][2]).toEqual(first);
});

it('shows a separate staff password-change form and clears rejected credentials', async () => {
  vi.spyOn(api, 'staffApi').mockRejectedValueOnce(new api.StaffApiError('INVALID_CREDENTIALS', 'Sign-in failed. Check your Staff ID and password.', 401))
    .mockResolvedValueOnce({ staffId: 'STAFF-000002', passwordChangeRequired: true });
  render(<PasswordChange onComplete={vi.fn()} />);
  fireEvent.change(screen.getByLabelText('Temporary password'), { target: { value: 'Fictional temporary phrase 42' } });
  fireEvent.change(screen.getByLabelText('New password'), { target: { value: 'Fictional permanent phrase 42' } });
  fireEvent.change(screen.getByLabelText('Confirm new password'), { target: { value: 'Fictional permanent phrase 42' } });
  fireEvent.click(screen.getByRole('button', { name: 'Change password' }));
  await screen.findByRole('alert');
  expect(screen.getByLabelText('Temporary password')).toHaveValue('');
  expect(screen.getByLabelText('New password')).toHaveValue('');
  expect(screen.getByLabelText('Confirm new password')).toHaveValue('');
});

it('links validation feedback to invalid fields without changing the account route', async () => {
  const request = vi.spyOn(api, 'staffApi').mockResolvedValue(page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByLabelText('Full name');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Check the highlighted fields.');
  expect(screen.getByLabelText('Full name')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByLabelText('Full name')).toHaveAttribute('aria-describedby', 'full-name-error');
  fireEvent.click(screen.getByRole('link', { name: /Full name:/ }));
  expect(screen.getByLabelText('Full name')).toHaveFocus();
  expect(window.location.hash).toBe('#/accounts/new');
  expect(request.mock.calls.every(call => call[1] !== 'POST')).toBe(true);
});

it('translates country, document, and permission identifiers consistently', async () => {
  const identity = { fullName: 'Fictional Administrator', dateOfBirth: '1990-01-01', documentType: 'PASSPORT', issuingCountry: 'MY',
    documentNumber: 'FICTIONAL-42', expirationDate: '2030-01-01' };
  const account = { ...page.items[0], identity, administrativePermissions: ['audit.read', 'staff.accounts.manage'] };
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path.endsWith('identity-history')
    ? { items: [{ id: 'test-version', version: 1, identity, changedBy: 'STAFF-000001', changedAt: '2026-11-04T00:00:00Z' }], nextCursor: null }
    : path === '/accounts' ? page : account);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'View details for STAFF-000001' }));
  await screen.findByText('Manage staff accounts');
  expect(screen.getByRole('list', { name: 'Administrative permissions' }).children).toHaveLength(2);
  expect(screen.getByText('Malaysia')).toBeInTheDocument();
  expect(screen.getByText('Passport')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'View identity history' }));
  await screen.findByRole('heading', { name: 'Version 1' });
  expect(screen.getByText('Malaysia')).toBeInTheDocument();
  expect(screen.getByText('Passport')).toBeInTheDocument();
  expect(screen.queryByText('PASSPORT')).not.toBeInTheDocument();
});

it('identifies a password mismatch locally and retains the required credential clearing', async () => {
  const request = vi.spyOn(api, 'staffApi');
  render(<PasswordChange onComplete={vi.fn()} />);
  fireEvent.change(screen.getByLabelText('Temporary password'), { target: { value: 'Fictional temporary phrase 42' } });
  fireEvent.change(screen.getByLabelText('New password'), { target: { value: 'Fictional permanent phrase 42' } });
  fireEvent.change(screen.getByLabelText('Confirm new password'), { target: { value: 'Different fictional phrase 98' } });
  fireEvent.click(screen.getByRole('button', { name: 'Change password' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Confirm new password');
  expect(screen.getByLabelText('Confirm new password')).toHaveAttribute('aria-invalid', 'true');
  expect(screen.getByLabelText('Temporary password')).toHaveValue('');
  expect(screen.getByLabelText('New password')).toHaveValue('');
  expect(screen.getByLabelText('Confirm new password')).toHaveValue('');
  expect(request).not.toHaveBeenCalled();
});
