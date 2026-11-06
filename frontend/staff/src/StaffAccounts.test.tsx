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
  expect(screen.getByText('This passport expires on 28 Feb 2027, within three months. You can still save this account.')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Create account' })).toBeEnabled();
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2027-03-01' } });
  expect(screen.queryByText(/This passport (expired|expires) on/)).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2026-11-29' } });
  expect(screen.getByText('This passport expired on 29 Nov 2026. You can still save this account.')).toBeInTheDocument();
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
  fireEvent.click(screen.getByRole('link', { name: 'STAFF-000001' }));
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

const account = (overrides: Record<string, unknown> = {}) => ({
  ...page.items[0], administrativePermissions: [],
  identity: { fullName: 'Fictional Administrator', dateOfBirth: '1990-01-01', documentType: 'PASSPORT', issuingCountry: 'MY',
    documentNumber: 'FICTIONAL-12345', expirationDate: '2026-01-31' }, ...overrides });

it('masks document numbers until shown, flags expired documents, and formats dates', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000001');
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : account());
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByRole('heading', { level: 1, name: 'Fictional Administrator' });
  expect(screen.queryByText('FICTIONAL-12345')).not.toBeInTheDocument();
  expect(screen.getByText('2345')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Show document number' }));
  expect(screen.getByText('FICTIONAL-12345')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Hide document number' }));
  expect(screen.queryByText('FICTIONAL-12345')).not.toBeInTheDocument();
  expect(screen.getByText('Expired')).toHaveClass('status-expired');
  expect(screen.getByText('1 Jan 1990')).toBeInTheDocument();
  expect(screen.getByText('31 Jan 2026')).toBeInTheDocument();
  expect(screen.getByRole('navigation', { name: 'Breadcrumb' })).toHaveTextContent('Staff accounts');
  expect(screen.queryByRole('button', { name: /Back to/ })).not.toBeInTheDocument();
});

it('names the person on edit and returns to the account with Cancel', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000001/edit');
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : account());
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByRole('heading', { level: 1, name: 'Edit identity: Fictional Administrator' });
  const crumbs = screen.getByRole('navigation', { name: 'Breadcrumb' });
  expect(crumbs).toHaveTextContent('Staff accountsFictional AdministratorEdit identity');
  expect(screen.getByRole('link', { name: 'Fictional Administrator' })).toHaveAttribute('href', '#/accounts/STAFF-000001');
  fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Discarded draft' } });
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  await screen.findByRole('heading', { level: 1, name: 'Fictional Administrator' });
  expect(window.location.hash).toBe('#/accounts/STAFF-000001');
});

it('names the missing field instead of its length limit and sorts countries by name', async () => {
  vi.spyOn(api, 'staffApi').mockResolvedValue({ ...page, countries: [{ code: 'AD', name: 'Andorra' }, { code: 'AE', name: 'United Arab Emirates' }, { code: 'AF', name: 'Afghanistan' }] });
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByLabelText('Full name');
  const options = Array.from((screen.getByLabelText('Issuing country') as HTMLSelectElement).options).map(option => option.text);
  expect(options).toEqual(['Select country', 'Afghanistan', 'Andorra', 'United Arab Emirates']);
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByRole('alert');
  expect(document.getElementById('full-name-error')).toHaveTextContent('Enter the full name.');
  expect(document.getElementById('birth-date-error')).toHaveTextContent('Enter the date of birth.');
  expect(document.getElementById('document-number-error')).toHaveTextContent('Enter the document number.');
  expect(document.getElementById('expiration-date-error')).toHaveTextContent('Enter the passport expiration date.');
  expect(screen.queryByLabelText('Temporary password')).not.toBeInTheDocument();
});

it('reveals all three password-change fields together', () => {
  render(<PasswordChange onComplete={vi.fn()} />);
  const toggle = screen.getByRole('button', { name: 'Show passwords' });
  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-pressed', 'true');
  for (const label of ['Temporary password', 'New password', 'Confirm new password']) expect(screen.getByLabelText(label)).toHaveAttribute('type', 'text');
  fireEvent.click(screen.getByRole('button', { name: 'Hide passwords' }));
  expect(screen.getByLabelText('New password')).toHaveAttribute('type', 'password');
});

const detailAccount = { staffId: 'STAFF-000002', name: 'Fictional Crew', state: 'ACTIVE', revision: 3, activated: true,
  identity: { fullName: 'Fictional Crew', dateOfBirth: '1990-01-01', documentType: 'PASSPORT', issuingCountry: 'MY', documentNumber: 'FICTIONAL-42', expirationDate: '2030-01-01' },
  administrativePermissions: [] };
const shownValue = 'K7M2P-X9QRT-4WBNC-HD3FZ';
function mockAccount(overrides: Record<string, unknown> = {}, onMutation?: (path: string, body: unknown) => unknown) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method?: string, body?: unknown) => {
    if (method && method !== 'GET') return onMutation?.(path, body);
    return path.startsWith('/accounts/STAFF-') ? { ...detailAccount, ...overrides } : page;
  });
}

it('asks for no password on creation and shows the generated password one time with a copy action', async () => {
  const writeText = vi.fn().mockResolvedValue(undefined);
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
  const request = mockAccount({}, () => ({ staffId: 'STAFF-000002', state: 'PENDING_ACTIVATION', revision: 0, expiresAt: '2026-11-07T10:00:00Z', warnings: [], temporaryPassword: shownValue }));
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByLabelText('Full name');
  expect(screen.queryByLabelText('Temporary password')).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Fictional Crew' } });
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-01-01' } });
  fireEvent.change(screen.getByLabelText('Issuing country'), { target: { value: 'MY' } });
  fireEvent.change(screen.getByLabelText('Document number'), { target: { value: 'FICTIONAL-42' } });
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2030-01-01' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  const field = await screen.findByText(shownValue);
  expect(field.closest('p')).toHaveAttribute('id', 'issued-password');
  expect(document.querySelector('#issued-password input, #issued-password textarea')).toBeNull();
  expect(screen.queryByRole('textbox')).toBeNull();
  expect(screen.getByText(/shown one time/)).toBeInTheDocument();
  const post = request.mock.calls.find(call => call[1] === 'POST');
  expect(JSON.stringify(post?.[2])).not.toMatch(/emporaryPassword/);
  fireEvent.click(screen.getByRole('button', { name: 'Copy password' }));
  await waitFor(() => expect(writeText).toHaveBeenCalledWith(shownValue));
  expect(await screen.findByText('Copied')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Done' }));
  expect(document.body).not.toHaveTextContent(shownValue);
  expect(window.localStorage.length + window.sessionStorage.length).toBe(0);
});

it('explains that a replayed result has no password and offers a new issue', async () => {
  mockAccount({}, () => ({ staffId: 'STAFF-000002', state: 'ACTIVE', revision: 4, expiresAt: '2026-11-07T10:00:00Z' }));
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  fireEvent.click(await screen.findByRole('button', { name: 'Reset password' }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.click(Array.from(dialog.querySelectorAll('button')).find(button => button.textContent === 'Reset password')!);
  expect(await screen.findByText(/This change was saved, but the password cannot be shown again\. Issue a new temporary password\./)).toBeInTheDocument();
  expect(screen.queryByLabelText('Temporary password')).not.toBeInTheDocument();
  expect(await screen.findByRole('button', { name: 'Reset password' })).toBeInTheDocument();
});

it('shows the generated password after a reset and clears it when the screen closes', async () => {
  const request = mockAccount({}, () => ({ staffId: 'STAFF-000002', state: 'ACTIVE', revision: 4, expiresAt: '2026-11-07T10:00:00Z', temporaryPassword: shownValue }));
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  fireEvent.click(await screen.findByRole('button', { name: 'Reset password' }));
  const dialog = await screen.findByRole('dialog');
  expect(dialog.querySelector('input[type="password"], input[type="text"]')).toBeNull();
  fireEvent.click(Array.from(dialog.querySelectorAll('button')).find(button => button.textContent === 'Reset password')!);
  expect(await screen.findByText(shownValue)).toBeInTheDocument();
  const post = request.mock.calls.find(call => call[1] === 'POST');
  expect(post?.[0]).toBe('/accounts/STAFF-000002/recovery');
  expect(JSON.stringify(post?.[2])).not.toMatch(/emporaryPassword/);
  fireEvent.click(screen.getByRole('link', { name: 'Staff accounts' }));
  await waitFor(() => expect(document.body).not.toHaveTextContent(shownValue));
  await screen.findByRole('heading', { level: 1, name: 'Staff accounts' });
});

it('reactivates without any password option', async () => {
  const request = mockAccount({ state: 'DISABLED' }, () => ({ staffId: 'STAFF-000002', state: 'ACTIVE', revision: 4, expiresAt: null }));
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  expect(screen.queryByRole('button', { name: /password/i })).not.toBeInTheDocument();
  fireEvent.click(await screen.findByRole('button', { name: 'Reactivate account' }));
  const dialog = await screen.findByRole('dialog');
  expect(dialog).not.toHaveTextContent(/temporary password/i);
  fireEvent.click(screen.getByLabelText("I reviewed this account's access."));
  fireEvent.click(Array.from(dialog.querySelectorAll('button')).find(button => button.textContent === 'Reactivate account')!);
  await screen.findByText('Account reactivated. The staff member must sign in again.');
  const post = request.mock.calls.find(call => call[1] === 'POST');
  expect(JSON.stringify(post?.[2])).not.toMatch(/emporaryPassword|resetPassword/);
});

it('hides disable and reset on the signed-in administrator\'s own account', async () => {
  mockAccount({ staffId: 'STAFF-000001' });
  window.history.replaceState(null, '', '#/accounts/STAFF-000001');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  await screen.findByText('You cannot disable or reset your own account.');
  expect(screen.queryByRole('button', { name: /disable account|reset password|replace temporary password/i })).not.toBeInTheDocument();
});
