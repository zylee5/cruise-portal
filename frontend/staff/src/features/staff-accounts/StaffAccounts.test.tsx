import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { StaffAccounts } from './StaffAccounts';
import { PasswordChange } from './PasswordChange';
import * as api from '../../shared/staffApi';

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
  // Opening the create form makes no request, because the list already gave the country list and ship date.
  const request = vi.spyOn(api, 'staffApi').mockResolvedValueOnce(page)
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
  expect(request).toHaveBeenCalledTimes(2);
  const first = request.mock.calls[1][2];
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await waitFor(() => expect(request).toHaveBeenCalledTimes(3));
  expect(request.mock.calls[2][2]).toEqual(first);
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
    ? { items: [{ id: 'test-version', version: 1, identity, changedBy: 'STAFF-000001', changedAt: '2026-11-04T00:00:00Z',
      changes: Object.entries(identity).map(([field, after]) => ({ field, before: null, after })) }], nextCursor: null }
    : path === '/accounts' ? page : account);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('link', { name: 'STAFF-000001' }));
  await screen.findByText('Manage staff accounts');
  expect(screen.getByRole('list', { name: 'Administrative permissions' }).children).toHaveLength(2);
  expect(screen.getByText('Malaysia')).toBeInTheDocument();
  expect(screen.getByText('Passport')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'View identity history' }));
  await screen.findByRole('heading', { name: 'Account created' });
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

const activity = (overrides: Record<string, unknown> = {}) => account({ staffId: 'STAFF-000002', signInStatus: 'CAN_SIGN_IN', signedInNow: false,
  temporaryPasswordExpiresAt: null, createdAt: '2026-11-01T08:30:00Z', createdBy: 'STAFF-000001', lastSignInAt: '2026-11-05T09:15:00Z',
  lastStatusChange: null, ...overrides });

it('shows sign-in status, session, creator, last sign-in, and the last status change with its reason', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  const detail = activity({ state: 'DISABLED', signInStatus: 'BLOCKED', signedInNow: false,
    lastStatusChange: { fromState: 'ACTIVE', toState: 'DISABLED', reason: 'Fictional leave of absence', changedBy: 'STAFF-000001', changedAt: '2026-11-06T10:00:00Z' } });
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : detail);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  const group = (await screen.findByRole('heading', { name: 'Sign-in and activity' })).closest('section')!;
  expect(group).toHaveTextContent('Sign-in statusCannot sign in. The account is disabled.');
  expect(group).toHaveTextContent('Current sessionNot signed in now');
  expect(group).toHaveTextContent('Created by' + 'STAFF-000001');
  expect(group).toHaveTextContent('Last sign-in');
  expect(group).toHaveTextContent('Disabled');
  expect(group).toHaveTextContent('Reason: Fictional leave of absence');
  expect(group).not.toHaveTextContent('Temporary password');
});

it('shows temporary password expiry, a signed-in account, and missing values in plain words', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  const detail = activity({ state: 'PENDING_ACTIVATION', signInStatus: 'TEMPORARY_PASSWORD_EXPIRED', signedInNow: true,
    temporaryPasswordExpiresAt: '2026-11-02T08:30:00Z', createdBy: null, lastSignInAt: null });
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : detail);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  const group = (await screen.findByRole('heading', { name: 'Sign-in and activity' })).closest('section')!;
  expect(group).toHaveTextContent('Cannot sign in. The temporary password expired.');
  expect(group).toHaveTextContent('Signed in now');
  expect(group).toHaveTextContent('Temporary passwordExpired 2 Nov 2026');
  expect(group).toHaveTextContent('Created byNot recorded');
  expect(group).toHaveTextContent('Last sign-inNever signed in');
  expect(group).toHaveTextContent('No status change recorded');
});

it('shows when a temporary password will expire for a pending account', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  const detail = activity({ state: 'PENDING_ACTIVATION', signInStatus: 'PASSWORD_CHANGE_REQUIRED', temporaryPasswordExpiresAt: '2099-11-02T08:30:00Z' });
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : detail);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  const group = (await screen.findByRole('heading', { name: 'Sign-in and activity' })).closest('section')!;
  expect(group).toHaveTextContent('Can sign in only to change the password');
  expect(group).toHaveTextContent('Temporary passwordExpires 2 Nov 2099');
});

it('requires a reason to disable, sends it once valid, and clears it on cancel', async () => {
  const request = vi.spyOn(api, 'staffApi').mockImplementation(async (path, method) => path === '/accounts' ? page
    : method === 'POST' ? { staffId: 'STAFF-000002', state: 'DISABLED', revision: 4, expiresAt: null } : activity());
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  fireEvent.click(await screen.findByRole('button', { name: 'Disable account' }));
  const dialog = await screen.findByRole('dialog');
  const submit = () => fireEvent.click(Array.from(dialog.querySelectorAll('button')).find(button => button.textContent === 'Disable account')!);
  expect(screen.getByLabelText('Reason')).toBeRequired();
  expect(dialog).toHaveTextContent('Do not enter personal or medical details.');
  expect(dialog).toHaveTextContent('0 of 500 characters');
  submit();
  expect(await screen.findByLabelText('Reason')).toHaveAttribute('aria-invalid', 'true');
  expect(request.mock.calls.every(call => call[1] !== 'POST')).toBe(true);
  fireEvent.change(screen.getByLabelText('Reason'), { target: { value: '   ' } });
  submit();
  expect(screen.getByLabelText('Reason')).toHaveAttribute('aria-invalid', 'true');
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Disable account' }));
  expect(await screen.findByLabelText('Reason')).toHaveValue('');
  fireEvent.change(screen.getByLabelText('Reason'), { target: { value: 'Fictional leave of absence' } });
  expect(screen.getByRole('dialog')).toHaveTextContent('26 of 500 characters');
  fireEvent.click(Array.from(screen.getByRole('dialog').querySelectorAll('button')).find(button => button.textContent === 'Disable account')!);
  await screen.findByText('Account disabled. All existing sessions ended.');
  const post = request.mock.calls.find(call => call[1] === 'POST');
  expect(post?.[2]).toMatchObject({ state: 'DISABLED', reason: 'Fictional leave of absence', confirmedStaffId: 'STAFF-000002' });
});

it('does not ask for a reason when reactivating', async () => {
  mockAccount({ state: 'DISABLED' });
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  fireEvent.click(await screen.findByRole('button', { name: 'Reactivate account' }));
  await screen.findByRole('dialog');
  expect(screen.queryByLabelText('Reason')).not.toBeInTheDocument();
});

it('shows the identity timeline as changed fields with old and new values and keeps document numbers masked', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002/history');
  const identity = { fullName: 'Fictional Crew Renamed', dateOfBirth: '1990-01-01', documentType: 'NATIONAL_ID', issuingCountry: 'MY',
    documentNumber: 'NEWNUMBER-9876', expirationDate: null };
  const first = { id: 'v1', version: 1, identity: { ...identity, fullName: 'Fictional Crew', documentNumber: 'OLDNUMBER-1234', documentType: 'PASSPORT', expirationDate: '2030-01-01' },
    changedBy: 'STAFF-000001', changedAt: '2026-11-01T08:30:00Z', changes: [
      { field: 'fullName', before: null, after: 'Fictional Crew' }, { field: 'documentNumber', before: null, after: 'OLDNUMBER-1234' }] };
  const second = { id: 'v2', version: 2, identity, changedBy: 'STAFF-000003', changedAt: '2026-11-03T08:30:00Z', changes: [
    { field: 'fullName', before: 'Fictional Crew', after: 'Fictional Crew Renamed' }, { field: 'documentNumber', before: 'OLDNUMBER-1234', after: 'NEWNUMBER-9876' },
    { field: 'expirationDate', before: '2030-01-01', after: null }] };
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : path.endsWith('identity-history') ? { items: [second, first], nextCursor: null } : account({ staffId: 'STAFF-000002' }));
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  const headings = await screen.findAllByRole('heading', { level: 2 });
  expect(headings.map(heading => heading.textContent)).toEqual(['Identity changed', 'Account created']);
  const changed = headings[0].closest('section')!;
  expect(changed).toHaveTextContent('Changed from Fictional Crew → to Fictional Crew Renamed');
  expect(changed).toHaveTextContent('Changed by' + 'STAFF-000003');
  expect(changed).toHaveTextContent('Expiration dateChanged from 1 Jan 2030 → to Does not expire');
  expect(changed).not.toHaveTextContent('Date of birth');
  expect(changed).not.toHaveTextContent('Issuing country');
  expect(document.body).not.toHaveTextContent('OLDNUMBER-1234');
  expect(document.body).not.toHaveTextContent('NEWNUMBER-9876');
  fireEvent.click(within(changed).getAllByRole('button', { name: 'Show document number' })[0]);
  expect(document.body).toHaveTextContent('OLDNUMBER-1234');
});

const attentionItem = { staffId: 'STAFF-000007', name: 'Fictional Alpha', state: 'PENDING_ACTIVATION', revision: 2, activated: false,
  attention: ['TEMPORARY_PASSWORD_EXPIRED', 'DOCUMENT_EXPIRING'], lastSignInAt: '2026-11-05T09:15:00Z' };
const searchPage = { ...page, items: [attentionItem], nextCursor: null };

function mockApi(handler: (path: string, method?: string, body?: unknown) => unknown) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method?: string, body?: unknown) => handler(path, method, body));
}

it('sends the search in the request body, shows the attention icon, and keeps the address free of names', async () => {
  const request = mockApi(path => path === '/accounts/search' ? searchPage : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: '  alpha ' } });
  fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'PENDING_ACTIVATION' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  await screen.findByText('Fictional Alpha');
  expect(request).toHaveBeenLastCalledWith('/accounts/search', 'POST', { q: 'alpha', state: 'PENDING_ACTIVATION' });
  expect(screen.queryByLabelText('Attention')).not.toBeInTheDocument();
  expect(request.mock.calls.map(call => call[0]).filter(path => path.includes('alpha'))).toEqual([]);
  expect(window.location.href).not.toContain('alpha');
  expect(screen.getByRole('img', { name: 'Needs attention: Temporary password expired; Document expires soon' })).toBeInTheDocument();
  expect(screen.getByText('Showing 1 account.')).toBeInTheDocument();
});

it('searches only when the form is submitted', async () => {
  const request = mockApi(() => page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  const before = request.mock.calls.length;
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'fic' } });
  fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'ARCHIVED' } });
  expect(request.mock.calls.length).toBe(before);
  expect(screen.getByRole('option', { name: 'Archived' })).toBeInTheDocument();
});

it('says when nothing matches, loads more with the same filters, and clears back to the full list', async () => {
  const more = { ...searchPage, nextCursor: 'cursor-1' };
  const request = mockApi((path, _method, body) => path === '/accounts/search'
    ? ((body as { before?: string }).before ? { ...searchPage, items: [{ ...attentionItem, staffId: 'STAFF-000006', name: 'Fictional Beta', attention: [] }] }
      : (body as { q?: string }).q === 'nobody' ? { ...searchPage, items: [] } : more) : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'nobody' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  expect(await screen.findByText('No staff accounts match.')).toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'fictional' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  await screen.findByText('Fictional Alpha');
  expect(screen.getByText('Showing 1 account. More are available.')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Load more accounts' }));
  await screen.findByText('Fictional Beta');
  expect(request).toHaveBeenLastCalledWith('/accounts/search', 'POST', { q: 'fictional', before: 'cursor-1' });
  expect(screen.getByText('Fictional Alpha')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
  await screen.findByText('Fictional Administrator');
  expect(request).toHaveBeenLastCalledWith('/accounts');
  expect(screen.getByLabelText('Search by name or Staff ID')).toHaveValue('');
  expect(screen.queryByText('Fictional Alpha')).not.toBeInTheDocument();
  expect(screen.getByText('Search cleared. Showing all accounts.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Clear' })).not.toBeInTheDocument();
  expect(screen.getByLabelText('Search by name or Staff ID')).toHaveFocus();
});

it('shows Clear only when there is something to clear', async () => {
  mockApi(() => page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  expect(screen.queryByRole('button', { name: 'Clear' })).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'ACTIVE' } });
  expect(screen.getByRole('button', { name: 'Clear' })).toBeEnabled();
  fireEvent.change(screen.getByLabelText('Status'), { target: { value: '' } });
  expect(screen.queryByRole('button', { name: 'Clear' })).not.toBeInTheDocument();
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'a' } });
  expect(screen.getByRole('button', { name: 'Clear' })).toBeEnabled();
});

it('rejects overlong or multi-line search text before any request and links the message to the field', async () => {
  const request = mockApi(() => page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  const before = request.mock.calls.length;
  const field = screen.getByLabelText('Search by name or Staff ID');
  fireEvent.change(field, { target: { value: 'x'.repeat(101) } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  const alert = await screen.findByRole('alert');
  expect(within(alert).getByText(/Enter 100 characters or fewer/)).toBeInTheDocument();
  expect(field).toHaveAttribute('aria-invalid', 'true');
  expect(field).toHaveAccessibleDescription(/Enter 100 characters or fewer/);
  expect(request.mock.calls.length).toBe(before);
});

it('keeps the search and filters when the administrator returns from an account', async () => {
  const request = mockApi(path => path === '/accounts/search' ? searchPage : path === '/accounts/STAFF-000007' ? { ...attentionItem, identity: undefined } : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'alpha' } });
  fireEvent.change(screen.getByLabelText('Status'), { target: { value: 'PENDING_ACTIVATION' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  await screen.findByText('Fictional Alpha');
  window.location.hash = '#/accounts/STAFF-000007';
  window.dispatchEvent(new HashChangeEvent('hashchange'));
  await waitFor(() => expect(request).toHaveBeenCalledWith('/accounts/STAFF-000007'));
  window.location.hash = '#/accounts';
  window.dispatchEvent(new HashChangeEvent('hashchange'));
  await screen.findByLabelText('Search by name or Staff ID');
  await waitFor(() => expect(request).toHaveBeenLastCalledWith('/accounts/search', 'POST', { q: 'alpha', state: 'PENDING_ACTIVATION' }));
  expect(screen.getByLabelText('Search by name or Staff ID')).toHaveValue('alpha');
  expect(screen.getByLabelText('Status')).toHaveValue('PENDING_ACTIVATION');
});

it('shows the four columns, the alert icon with its tooltip lines, and the last sign-in time in the plain list', async () => {
  mockApi(() => ({ ...page, items: [attentionItem, { ...attentionItem, staffId: 'STAFF-000006', name: 'Fictional Beta', attention: [], lastSignInAt: null, state: 'ACTIVE' }] }));
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Alpha');
  const table = within(screen.getByRole('table'));
  expect(table.getAllByRole('columnheader').map(header => header.textContent)).toEqual(['Staff ID', 'Name', 'Last sign-in', 'Status']);
  const alpha = table.getByText('Fictional Alpha').closest('tr') as HTMLElement;
  const icon = within(alpha).getByRole('img', { name: 'Needs attention: Temporary password expired; Document expires soon' });
  expect(icon).toHaveAttribute('tabindex', '0');
  expect(icon.querySelector('svg')).toHaveAttribute('aria-hidden', 'true');
  const tip = icon.querySelector('.attention-tip') as HTMLElement;
  expect(tip).toHaveAttribute('aria-hidden', 'true');
  expect([...tip.children].map(line => line.textContent)).toEqual(['Temporary password expired', 'Document expires soon']);
  // The card text lines hold the same words, for narrow screens without hover.
  expect([...alpha.querySelectorAll('.attention-lines li')].map(line => line.textContent)).toEqual(['Temporary password expired', 'Document expires soon']);
  expect(within(alpha).getByText('Pending activation').closest('td')).toHaveTextContent(/^Pending activation$/);
  expect(alpha.querySelector('time')).toHaveAttribute('datetime', '2026-11-05T09:15:00Z');
  expect(alpha).toHaveTextContent('Last sign-in: ');
  const beta = table.getByText('Fictional Beta').closest('tr') as HTMLElement;
  expect(within(beta).queryByRole('img')).not.toBeInTheDocument();
  expect(beta).toHaveTextContent('Never signed in');
});

it('keeps the result caption empty before a search so it takes no space', async () => {
  mockApi(path => path === '/accounts/search' ? searchPage : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  const caption = document.querySelector('.result-caption') as HTMLElement;
  expect(caption).toHaveAttribute('role', 'status');
  expect(caption).toBeEmptyDOMElement();
  expect(caption.compareDocumentPosition(screen.getByRole('table')) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  expect(screen.getByRole('search').compareDocumentPosition(caption) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(done => { resolve = done; });
  return { promise, resolve };
}

it('keeps the list on screen and the page-level line away while a search runs, and shows the toolbar message after a delay', async () => {
  const pending = deferred<unknown>();
  mockApi(path => path === '/accounts/search' ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'alpha' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  expect(screen.queryByText('Loading staff records…')).not.toBeInTheDocument();
  expect(screen.getByText('Fictional Administrator')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Search' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Create account' })).toBeEnabled();
  // A quick request shows nothing. A slow one shows the message and dims the rows.
  expect(document.querySelector('.result-caption')).not.toHaveTextContent('Searching…');
  await waitFor(() => expect(document.querySelector('.result-caption')).toHaveTextContent('Searching…'));
  expect(document.querySelector('.table-scroll')).toHaveAttribute('aria-busy', 'true');
  expect(screen.getByText('Fictional Administrator')).toBeInTheDocument();
  pending.resolve(searchPage);
  await screen.findByText('Fictional Alpha');
  await waitFor(() => expect(screen.getByText('Showing 1 account.')).toBeInTheDocument());
  expect(document.querySelector('.table-scroll')).not.toHaveAttribute('aria-busy');
});

it('does not show the busy message for a quick search, and ignores a second press while one runs', async () => {
  const pending = deferred<unknown>();
  const request = mockApi(path => path === '/accounts/search' ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.change(screen.getByLabelText('Search by name or Staff ID'), { target: { value: 'alpha' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  expect(request.mock.calls.filter(call => call[0] === '/accounts/search')).toHaveLength(1);
  pending.resolve(searchPage);
  await screen.findByText('Showing 1 account.');
  expect(document.querySelector('.result-caption')).not.toHaveTextContent('Searching…');
});

it('keeps the history on screen while more entries load, then announces them and moves focus to the first new one', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002/history');
  const entry = (id: string, version: number) => ({ id, version, identity: { fullName: 'Fictional Crew', dateOfBirth: '1990-01-01', documentType: 'NATIONAL_ID', issuingCountry: 'MY', documentNumber: 'N-1', expirationDate: null },
    changedBy: 'STAFF-000001', changedAt: '2026-11-01T08:30:00Z', changes: [{ field: 'fullName', before: null, after: 'Fictional Crew' }] });
  const more = deferred<unknown>();
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page
    : path.includes('before=') ? more.promise : path.endsWith('identity-history') ? { items: [entry('v2', 2)], nextCursor: 'cursor-h' } : account({ staffId: 'STAFF-000002' }));
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  await screen.findByRole('heading', { level: 2, name: 'Identity changed' });
  fireEvent.click(screen.getByRole('button', { name: 'Load more history' }));
  expect(screen.queryByText('Loading staff records…')).not.toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 2, name: 'Identity changed' })).toBeInTheDocument();
  const busyButton = screen.getByRole('button', { name: 'Loading more…' });
  expect(busyButton).toBeDisabled();
  expect(busyButton).toHaveTextContent('Loading more…');
  more.resolve({ items: [entry('v1', 1)], nextCursor: null });
  await waitFor(() => expect(screen.getAllByRole('heading', { level: 2 })).toHaveLength(2));
  expect(screen.getByText('1 more entry loaded.')).toBeInTheDocument();
  await waitFor(() => expect(document.getElementById('history-v1')).toHaveFocus());
});

it('shows no Saving status box above the form, and keeps the button the same width label', async () => {
  window.history.replaceState(null, '', '#/accounts/new');
  const pending = deferred<unknown>();
  mockApi((path, method) => path === '/accounts' && method === 'POST' ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByLabelText('Full name');
  fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Fictional Person' } });
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-01-01' } });
  fireEvent.change(screen.getByLabelText('Issuing country'), { target: { value: 'MY' } });
  fireEvent.change(screen.getByLabelText('Document number'), { target: { value: 'DOC-12345' } });
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2030-01-01' } });
  const submit = screen.getByRole('button', { name: 'Create account' });
  expect(submit.querySelectorAll('.busy-label > span')).toHaveLength(2);
  fireEvent.click(submit);
  await waitFor(() => expect(screen.getAllByText('Saving…').length).toBeGreaterThan(0));
  expect(document.querySelector('.form-feedback:not(:empty)')).toBeNull();
  const live = [...document.querySelectorAll('[role=status].sr-only')].find(node => node.textContent === 'Saving…');
  expect(live).toBeTruthy();
  pending.resolve({ staffId: 'STAFF-000009', temporaryPassword: 'x', expiresAt: '2026-11-07T00:00:00Z' });
});

it('opens an account with the name from the row as the heading, fetches only that account, and shows placeholders meanwhile', async () => {
  const pending = deferred<unknown>();
  const request = mockApi(path => path === '/accounts/STAFF-000001' ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  request.mockClear();
  fireEvent.click(screen.getByRole('link', { name: 'STAFF-000001' }));
  expect(await screen.findByRole('heading', { level: 1, name: 'Fictional Administrator' })).toBeInTheDocument();
  expect(document.querySelector('.skeleton')).not.toBeNull();
  expect(screen.getByText('Loading staff records…')).toHaveClass('sr-only');
  // The list is fetched only when the administrator returns to it.
  expect(request.mock.calls.map(call => call[0])).toEqual(['/accounts/STAFF-000001']);
  pending.resolve(account({ staffId: 'STAFF-000001', name: 'Fictional Administrator' }));
  await waitFor(() => expect(document.querySelector('.skeleton')).toBeNull());
  expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Fictional Administrator');
});

it('keeps the name in the heading when the administrator moves from an account to its edit form and its history', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  const pending = deferred<unknown>();
  let slow = false;
  const request = mockApi(path => path === '/accounts/STAFF-000002' && slow ? pending.promise
    : path === '/accounts/STAFF-000002' ? account({ staffId: 'STAFF-000002' }) : path.endsWith('identity-history') ? { items: [], nextCursor: null } : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  const name = (await screen.findByRole('heading', { level: 1 })).textContent as string;
  expect(name).not.toBe('Account details');
  request.mockClear();
  slow = true;
  fireEvent.click(screen.getByRole('button', { name: 'Edit identity' }));
  expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent(`Edit identity: ${name}`);
  expect(document.querySelector('.skeleton')).not.toBeNull();
  // Each edit fetches the account again, so it never starts from stale data, and it skips the list.
  expect(request.mock.calls.map(call => call[0])).toEqual(['/accounts/STAFF-000002']);
  pending.resolve(account({ staffId: 'STAFF-000002' }));
  await screen.findByLabelText('Full name');
  expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent(`Edit identity: ${name}`);
});

it('opens the create form with no request and no placeholder', async () => {
  const request = mockApi(() => page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  request.mockClear();
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  expect(screen.getByLabelText('Full name')).toBeInTheDocument();
  expect(document.querySelector('.skeleton')).toBeNull();
  expect(request).not.toHaveBeenCalled();
});

it('keeps the form on screen while the saved account loads, then changes to the account page once', async () => {
  const pending = deferred<unknown>();
  mockApi((path, method) => method === 'POST' && path === '/accounts' ? { staffId: 'STAFF-000009', revision: 1, temporaryPassword: 'Fictional temporary phrase 42', expiresAt: '2026-11-07T00:00:00Z' }
    : path === '/accounts/STAFF-000009' ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  fireEvent.change(await screen.findByLabelText('Full name'), { target: { value: 'Fictional Person' } });
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-01-01' } });
  fireEvent.change(screen.getByLabelText('Issuing country'), { target: { value: 'MY' } });
  fireEvent.change(screen.getByLabelText('Document number'), { target: { value: 'DOC-12345' } });
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2030-01-01' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Saving…' })).toBeDisabled());
  expect(screen.getByLabelText('Full name')).toBeInTheDocument();
  expect(document.querySelector('.skeleton')).toBeNull();
  pending.resolve(account({ staffId: 'STAFF-000009', name: 'Fictional Person' }));
  await screen.findByText('Account STAFF-000009 created.');
  expect(screen.queryByLabelText('Full name')).not.toBeInTheDocument();
});

it('draws the toolbar and keeps Create account enabled while the list loads again after a visit to an account', async () => {
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  const pending = deferred<unknown>();
  let slow = false;
  mockApi(path => path === '/accounts' && slow ? pending.promise : path === '/accounts/STAFF-000002' ? account({ staffId: 'STAFF-000002' }) : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByRole('heading', { level: 1 });
  slow = true;
  fireEvent.click(screen.getByRole('link', { name: 'Staff accounts' }));
  expect(await screen.findByRole('search')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Create account' })).toBeEnabled();
  expect(screen.getByRole('button', { name: 'Search' })).toBeEnabled();
  pending.resolve(page);
  await screen.findByText('Fictional Administrator');
});

it('does not pull the administrator back to the saved account if they left the form while the account loaded', async () => {
  const pending = deferred<unknown>();
  mockApi((path, method) => method === 'POST' && path === '/accounts' ? { staffId: 'STAFF-000009', revision: 1, temporaryPassword: 'Fictional temporary phrase 42', expiresAt: '2026-11-07T00:00:00Z' }
    : path === '/accounts/STAFF-000009' ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  fireEvent.change(await screen.findByLabelText('Full name'), { target: { value: 'Fictional Person' } });
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-01-01' } });
  fireEvent.change(screen.getByLabelText('Issuing country'), { target: { value: 'MY' } });
  fireEvent.change(screen.getByLabelText('Document number'), { target: { value: 'DOC-12345' } });
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2030-01-01' } });
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Saving…' })).toBeDisabled());
  fireEvent.click(screen.getByRole('link', { name: 'Staff accounts' }));
  await screen.findByRole('search');
  pending.resolve(account({ staffId: 'STAFF-000009', name: 'Fictional Person' }));
  await new Promise(done => setTimeout(done, 50));
  expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Staff accounts');
  expect(window.location.hash).toBe('#/accounts');
});

it('lets a search pressed during the page load win over the older load answer', async () => {
  const older = deferred<unknown>();
  let first = true;
  mockApi(path => {
    if (path === '/accounts/search') return searchPage;
    if (first) { first = false; return older.promise; }
    return page;
  });
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  fireEvent.change(await screen.findByLabelText('Search by name or Staff ID'), { target: { value: 'alpha' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  await screen.findByText('Fictional Alpha');
  older.resolve(page);
  await new Promise(done => setTimeout(done, 50));
  expect(screen.getByText('Fictional Alpha')).toBeInTheDocument();
  expect(screen.queryByText('Fictional Administrator')).not.toBeInTheDocument();
  expect(screen.getByText('Showing 1 account.')).toBeInTheDocument();
});

it('never says there are no accounts while a request for the list is still running', async () => {
  const pending = deferred<unknown>();
  let slow = false;
  mockApi(path => path === '/accounts/search' ? { ...page, items: [], nextCursor: null }
    : path === '/accounts' && slow ? pending.promise : page);
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} />);
  fireEvent.change(await screen.findByLabelText('Search by name or Staff ID'), { target: { value: 'nobody' } });
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  expect(await screen.findByText('No staff accounts match.')).toBeInTheDocument();
  // Clear returns to the full list. While that slow request runs, the empty message must stay away.
  slow = true;
  fireEvent.click(screen.getByRole('button', { name: 'Clear' }));
  expect(screen.queryByText(/No staff accounts to display/)).not.toBeInTheDocument();
  expect(document.querySelector('.skeleton')).not.toBeNull();
  pending.resolve(page);
  await screen.findByText('Fictional Administrator');
  expect(screen.queryByText(/No staff accounts to display/)).not.toBeInTheDocument();
});

it('shows venue roles in the reactivation review and a read-only list without assignment permission', async () => {
  mockAccount({ state: 'DISABLED', assignments: [{ venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-host', roleName: 'Restaurant host' }] });
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  const section = await screen.findByRole('region', { name: 'Venue access' });
  expect(within(section).getByText('Restaurant host')).toBeInTheDocument();
  expect(within(section).queryByRole('link')).not.toBeInTheDocument();
  expect(within(section).queryByRole('button')).not.toBeInTheDocument();
  expect(screen.queryByText('No venue assignments configured.')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Reactivate account' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByRole('table', { name: 'Venue access' })).toHaveTextContent('Restaurant host');
});

it('links the role name in the read-only list when the viewer can open roles, but not in the reactivation review', async () => {
  mockAccount({ state: 'DISABLED', assignments: [{ venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-host', roleName: 'Restaurant host' }] });
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" canOpenRoles />);
  const section = await screen.findByRole('region', { name: 'Venue access' });
  expect(within(section).getByRole('link', { name: 'Restaurant host' })).toHaveAttribute('href', '#/roles/role-host');
  fireEvent.click(screen.getByRole('button', { name: 'Reactivate account' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(within(dialog).getByRole('table', { name: 'Venue access' })).queryByRole('link')).not.toBeInTheDocument();
});

it('reads the account again after a revision conflict on the account page, so the review shows current access', async () => {
  let reads = 0;
  vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method?: string) => {
    if (method === 'POST') throw new api.StaffApiError('REVISION_CONFLICT', 'This account changed. Review it again.', 409);
    if (path === '/accounts/STAFF-000002') {
      reads += 1;
      return { ...detailAccount, state: 'DISABLED', revision: reads, assignments: reads === 1 ? []
        : [{ venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-host', roleName: 'Restaurant host' }] };
    }
    return page;
  });
  window.history.replaceState(null, '', '#/accounts/STAFF-000002');
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" />);
  fireEvent.click(await screen.findByRole('button', { name: 'Reactivate account' }));
  const dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('No venue roles.')).toBeInTheDocument();
  fireEvent.click(within(dialog).getByLabelText("I reviewed this account's access."));
  fireEvent.click(Array.from(dialog.querySelectorAll('button')).find(button => button.textContent === 'Reactivate account')!);
  expect(await within(dialog).findByText('This account changed. Review it again.')).toBeInTheDocument();
  await waitFor(() => expect(reads).toBe(2));
  expect(await within(dialog).findByRole('table', { name: 'Venue access' })).toHaveTextContent('Restaurant host');
});

// Decision 12: optional venue access during account creation.
const venueRoles = { items: [
  { id: 'role-host', venueType: 'RESTAURANT', name: 'Restaurant host', permissions: ['dining.reservations.access'], revision: 1, assignedStaffCount: 0, assignedVenueCount: 0 },
  { id: 'role-coordinator', venueType: 'ACTIVITY_VENUE', name: 'Activity coordinator', permissions: ['activity.sessions.manage'], revision: 1, assignedStaffCount: 0, assignedVenueCount: 0 },
] };
const created = { staffId: 'STAFF-000002', state: 'PENDING_ACTIVATION', revision: 0, expiresAt: '2026-11-07T10:00:00Z', warnings: [], temporaryPassword: shownValue };
function serveCreation(onWrite: (path: string, method: string, body: unknown) => unknown, roleList: () => unknown = () => venueRoles) {
  return vi.spyOn(api, 'staffApi').mockImplementation(async (path: string, method = 'GET', body?: unknown) => {
    if (method !== 'GET') {
      const result = onWrite(path, method, body);
      if (result instanceof Error) throw result;
      return result;
    }
    if (path === '/roles') return roleList();
    if (path === '/dining/restaurants') return { items: [{ id: 'r-1', name: 'Aurora Dining Room' }] };
    if (path === '/activity/venues') return { items: [{ id: 'a-1', name: 'Lido Deck Pool' }] };
    if (path === '/accounts/STAFF-000002/assignments') return { items: [], assignmentRevision: 0 };
    if (path === '/accounts/STAFF-000002') return { ...detailAccount, state: 'PENDING_ACTIVATION' };
    return page;
  });
}
async function fillCreateForm(canManageAssignments = true) {
  render(<StaffAccounts onAuthenticationRequired={vi.fn()} currentStaffId="STAFF-000001" canManageAssignments={canManageAssignments} />);
  await screen.findByText('Fictional Administrator');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  await screen.findByLabelText('Full name');
  fireEvent.change(screen.getByLabelText('Full name'), { target: { value: 'Fictional Crew' } });
  fireEvent.change(screen.getByLabelText('Date of birth'), { target: { value: '1990-01-01' } });
  fireEvent.change(screen.getByLabelText('Issuing country'), { target: { value: 'MY' } });
  fireEvent.change(screen.getByLabelText('Document number'), { target: { value: 'FICTIONAL-42' } });
  fireEvent.change(screen.getByLabelText('Expiration date'), { target: { value: '2030-01-01' } });
}
async function chooseRoles(choices: Record<string, string>) {
  const toggle = screen.getByRole('button', { name: /Venue access \(optional\)/ });
  if (toggle.getAttribute('aria-expanded') !== 'true') fireEvent.click(toggle);
  for (const [venue, role] of Object.entries(choices)) {
    const select = await screen.findByLabelText(venue);
    await waitFor(() => expect(within(select).getAllByRole('option').length).toBeGreaterThan(1));
    fireEvent.change(select, { target: { value: role } });
  }
}

it('shows no venue access section to an administrator who cannot manage assignments', async () => {
  serveCreation(() => undefined);
  await fillCreateForm(false);
  expect(screen.queryByRole('button', { name: /Venue access \(optional\)/ })).not.toBeInTheDocument();
});

it('keeps the venue access section closed, counts the chosen venues, and saves them in one request after creation', async () => {
  const request = serveCreation((path, method) => method === 'POST' ? created
    : { items: [{ venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-host', roleName: 'Restaurant host' }], assignmentRevision: 1 });
  await fillCreateForm();
  const toggle = screen.getByRole('button', { name: /Venue access \(optional\)/ });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  expect(toggle).toHaveTextContent('No roles selected');
  expect(screen.queryByLabelText('Aurora Dining Room')).not.toBeVisible();
  await chooseRoles({ 'Aurora Dining Room': 'role-host' });
  expect(screen.getByText(/You can also set venue access later on the staff member's account page/)).toBeInTheDocument();
  expect(toggle).toHaveTextContent('1 venue selected');
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  expect(await screen.findByText('Account STAFF-000002 created. Venue access set at 1 venue.')).toBeInTheDocument();
  expect(screen.getByText(shownValue)).toBeInTheDocument();
  expect(screen.queryByText('Next: set venue access')).not.toBeInTheDocument();
  const writes = request.mock.calls.filter(call => call[1] && call[1] !== 'GET');
  expect(writes.map(call => [call[0], call[1]])).toEqual([['/accounts', 'POST'], ['/accounts/STAFF-000002/assignments', 'PUT']]);
  expect(writes[1][2]).toEqual({ expectedAssignmentRevision: 0, mutationId: expect.any(String),
    assignments: [{ venueType: 'RESTAURANT', venueId: 'r-1', roleId: 'role-host' }] });
});

it('without chosen roles, sends no assignment request and shows the prompt only right after creation', async () => {
  const request = serveCreation(() => created);
  await fillCreateForm();
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  expect(await screen.findByText('Account STAFF-000002 created.')).toBeInTheDocument();
  expect(screen.getByText('Next: set venue access')).toBeInTheDocument();
  expect(screen.getByText('This staff member has no venue roles yet.')).toBeInTheDocument();
  expect(request.mock.calls.some(call => call[1] === 'PUT')).toBe(false);
  const button = screen.getByRole('button', { name: 'Set venue access' });
  await waitFor(() => expect(button).toBeEnabled());
  fireEvent.click(button);
  expect(await screen.findByRole('dialog', { name: 'Edit venue access' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
  window.location.hash = '#/accounts';
  window.dispatchEvent(new HashChangeEvent('hashchange'));
  window.location.hash = '#/accounts/STAFF-000002';
  window.dispatchEvent(new HashChangeEvent('hashchange'));
  await screen.findByRole('button', { name: 'Edit venue access' });
  expect(screen.queryByText('Next: set venue access')).not.toBeInTheDocument();
});

it('after a failed creation, sends no assignment request and keeps the role choices', async () => {
  const request = serveCreation(() => new Error('The service is unavailable. Try again later.'));
  await fillCreateForm();
  await chooseRoles({ 'Aurora Dining Room': 'role-host' });
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('The service is unavailable.');
  expect(request.mock.calls.filter(call => call[1] && call[1] !== 'GET').map(call => call[1])).toEqual(['POST']);
  expect(screen.getByRole('button', { name: /Venue access \(optional\)/ })).toHaveTextContent('1 venue selected');
  expect(screen.getByLabelText('Aurora Dining Room')).toHaveValue('role-host');
});

it('when the roles are not saved, says so, shows the prompt, and opens the editor with the valid choices kept', async () => {
  let rolesRead = 0;
  serveCreation((path, method) => method === 'POST' ? created : new api.StaffApiError('ROLE_NOT_FOUND', 'A selected role no longer exists.', 404),
    () => { rolesRead += 1; return rolesRead === 1 ? venueRoles : { items: [venueRoles.items[1]] }; });
  await fillCreateForm();
  await chooseRoles({ 'Aurora Dining Room': 'role-host', 'Lido Deck Pool': 'role-coordinator' });
  fireEvent.click(screen.getByRole('button', { name: 'Create account' }));
  expect(await screen.findByText('Account STAFF-000002 created.')).toBeInTheDocument();
  expect(screen.getByRole('alert')).toHaveTextContent('Venue access was not saved. A selected role no longer exists.');
  expect(screen.getByText('Check the roles and save again.')).toBeInTheDocument();
  const button = screen.getByRole('button', { name: 'Set venue access' });
  await waitFor(() => expect(button).toBeEnabled());
  fireEvent.click(button);
  const dialog = await screen.findByRole('dialog', { name: 'Edit venue access' });
  expect(within(dialog).getByLabelText('Lido Deck Pool')).toHaveValue('role-coordinator');
  expect(within(dialog).getByLabelText('Aurora Dining Room')).toHaveValue('');
  expect(within(dialog).getByText('1 change')).toBeInTheDocument();
});

it('hides status and recovery buttons for administrative accounts and renders Operator CLI for null status actor', async () => {
  const peerAdmin = account({
    staffId: 'STAFF-000004',
    name: 'Fictional Peer Admin',
    state: 'DISABLED',
    administrativePermissions: ['audit.read'],
    lastStatusChange: {
      fromState: 'ACTIVE',
      toState: 'DISABLED',
      reason: 'Operator security hold',
      changedBy: null,
      changedAt: '2026-12-02T09:00:00Z',
    },
  });
  window.history.replaceState(null, '', '#/accounts/STAFF-000004');
  vi.spyOn(api, 'staffApi').mockImplementation(async path => path === '/accounts' ? page : peerAdmin);
  render(<StaffAccounts currentStaffId="STAFF-000001" onAuthenticationRequired={vi.fn()} />);
  await screen.findByRole('heading', { level: 1, name: 'Fictional Peer Admin' });
  expect(screen.getByText(/by Operator CLI/)).toBeInTheDocument();
  expect(screen.getByText('This account holds administrative permissions. Use the operator CLI to disable, reactivate, or reset its password.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /Disable account|Reactivate account|Reset password/ })).not.toBeInTheDocument();
});
