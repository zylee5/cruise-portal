import { useCallback, useEffect, useRef, useState } from 'react';
import { staffApi, StaffApiError } from './staffApi';
import { FieldError, FormFeedback, fieldAttributes, identityErrors, identityFields, passwordError, serverFieldErrors } from './FormValidation';
import type { FieldErrors, FieldInfo, IdentityInput } from './FormValidation';
import { AccountActionDialog } from './AccountActionDialog';

type Identity = IdentityInput;
type View = 'list' | 'create' | 'detail' | 'edit' | 'history';
type Route = { view: View; staffId?: string };
function readRoute(): Route {
  if (window.location.hash === '#/accounts/new') return { view: 'create' };
  const match = window.location.hash.match(/^#\/accounts\/(STAFF-[0-9]{6,19})(?:\/(edit|history))?$/);
  return match ? { view: match[2] === 'edit' ? 'edit' : match[2] === 'history' ? 'history' : 'detail', staffId: match[1] } : { view: 'list' };
}
const permissionLabel = (permission: string) => ({ 'audit.read': 'View audit records', 'staff.accounts.manage': 'Manage staff accounts' }[permission] ?? 'Other administrative access');
const documentLabel = (type: string) => type === 'PASSPORT' ? 'Passport' : type === 'NATIONAL_ID' ? 'National identity document' : 'Identity document';
type Account = { staffId: string; name: string; state: string; revision: number; activated: boolean; identity?: Identity; administrativePermissions?: string[] };
type History = { id: string; version: number; identity: Identity & { duplicateJustification?: string }; changedBy: string; changedAt: string };
type Country = { code: string; name: string };
const emptyIdentity: Identity = { fullName: '', dateOfBirth: '', documentType: 'PASSPORT', issuingCountry: '', documentNumber: '', expirationDate: null };
const stateLabel = (state: string) => ({ PENDING_ACTIVATION: 'Pending activation', ACTIVE: 'Active', DISABLED: 'Disabled', ARCHIVED: 'Archived' }[state] ?? state);
function StatusChip({ state }: { state: string }) {
  return <span className={`status-chip status-${state.toLowerCase()}`}>{stateLabel(state)}</span>;
}

export function StaffAccounts({ onAuthenticationRequired }: { onAuthenticationRequired: () => void }) {
  const [items, setItems] = useState<Account[]>([]);
  const [countries, setCountries] = useState<Country[]>([]);
  const [shipDate, setShipDate] = useState('');
  const [cursor, setCursor] = useState<string | null>(null);
  const [account, setAccount] = useState<Account | null>(null);
  const [route, setRoute] = useState<Route>(readRoute);
  const [reload, setReload] = useState(0);
  const view = route.view;
  const [identity, setIdentity] = useState<Identity>(emptyIdentity);
  const [password, setPassword] = useState('');
  const [pending, setPending] = useState(false);
  const [loading, setLoading] = useState(true);
  const [message, setMessage] = useState('');
  const [success, setSuccess] = useState('');
  const [duplicate, setDuplicate] = useState(false);
  const [verified, setVerified] = useState(false);
  const [justification, setJustification] = useState('');
  const [confirmation, setConfirmation] = useState<'disable' | 'reactivate' | 'recovery' | null>(null);
  const [reviewed, setReviewed] = useState(false);
  const [resetPassword, setResetPassword] = useState(false);
  const [history, setHistory] = useState<History[]>([]);
  const [historyCursor, setHistoryCursor] = useState<string | null>(null);
  const feedback = useRef<HTMLDivElement>(null);
  const dialogFeedback = useRef<HTMLDivElement>(null);
  const [errors, setErrors] = useState<FieldErrors>({});
  const title = useRef<HTMLHeadingElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  const identityDrafts = useRef(new Map<string, Identity>());
  const focusFeedback = useCallback(() => {
    window.setTimeout(() => (dialogFeedback.current ?? feedback.current)?.focus(), 0);
  }, []);

  const fail = useCallback((error: unknown) => {
    if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
    if (error instanceof StaffApiError && error.code === 'DUPLICATE_REVIEW_REQUIRED') setDuplicate(true);
    setErrors(serverFieldErrors(error));
    setMessage(error instanceof Error ? error.message : 'The service is unavailable. Try again later.');
    focusFeedback();
  }, [onAuthenticationRequired, focusFeedback]);

  const list = useCallback(async (before?: string) => {
    try {
      const page = await staffApi(`/accounts${before ? `?before=${encodeURIComponent(before)}` : ''}`);
      setItems(previous => before ? [...previous, ...page.items] : page.items);
      setCursor(page.nextCursor);
      setCountries(page.countries);
      setShipDate(page.shipLocalDate);
    } catch (error) { fail(error); }
    finally { setLoading(false); }
  }, [fail]);
  useEffect(() => {
    function restoreRoute() {
      const next = readRoute();
      setRoute(next);
      setAccount(null);
      setLoading(true);
      setMessage('');
      setSuccess('');
      setErrors({});
      setConfirmation(null);
      setPassword('');
      setDuplicate(false);
      setVerified(false);
      setJustification('');
    }
    window.addEventListener('popstate', restoreRoute);
    window.addEventListener('hashchange', restoreRoute);
    return () => {
      window.removeEventListener('popstate', restoreRoute);
      window.removeEventListener('hashchange', restoreRoute);
    };
  }, []);
  useEffect(() => {
    let active = true;
    void Promise.all([
      staffApi('/accounts'),
      route.staffId ? staffApi(`/accounts/${route.staffId}`) : Promise.resolve(null),
      route.view === 'history' && route.staffId ? staffApi(`/accounts/${route.staffId}/identity-history`) : Promise.resolve(null),
    ]).then(([page, selected, versions]) => {
      if (!active) return;
      setItems(page.items);
      setCursor(page.nextCursor);
      setCountries(page.countries);
      setShipDate(page.shipLocalDate);
      setAccount(selected);
      if (route.view === 'edit') setIdentity(identityDrafts.current.get(route.staffId ?? '') ?? selected?.identity ?? emptyIdentity);
      if (route.view === 'create') setIdentity(identityDrafts.current.get('create') ?? emptyIdentity);
      if (versions) {
        setHistory(versions.items);
        setHistoryCursor(versions.nextCursor);
      }
      window.setTimeout(() => title.current?.focus(), 0);
    }).catch(error => { if (active) fail(error); }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [route, reload, fail]);

  function navigate(next: View, staffId = account?.staffId, replace = false) {
    const hash = next === 'list' ? '#/accounts' : next === 'create' ? '#/accounts/new'
      : `#/accounts/${staffId}${next === 'edit' ? '/edit' : next === 'history' ? '/history' : ''}`;
    if (hash !== window.location.hash) window.history[replace ? 'replaceState' : 'pushState'](null, '', hash);
    setAccount(null);
    setRoute({ view: next, staffId: next === 'list' || next === 'create' ? undefined : staffId });
    setReload(value => value + 1);
    setLoading(true);
    setMessage('');
    setSuccess('');
    setErrors({});
    setConfirmation(null);
    setPassword('');
    setDuplicate(false);
    setVerified(false);
    setJustification('');
  }
  async function detail(staffId: string, replace = false) {
    navigate('detail', staffId, replace);
    return true;
  }
  function changeIdentity(next: Identity) {
    setIdentity(next);
    identityDrafts.current.set(view === 'create' ? 'create' : route.staffId ?? '', next);
  }
  async function mutate(path: string, method: string, body: Record<string, unknown>) {
    const serialized = JSON.stringify({ path, method, body });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    return staffApi(path, method, { ...body, mutationId: mutation.current.id });
  }
  async function saveIdentity() {
    if (pending) return;
    const invalid = identityErrors(identity, shipDate);
    if (view === 'create') {
      const issue = passwordError(password);
      if (issue) invalid.temporaryPassword = issue;
    }
    if (duplicate && !verified) invalid.identityVerified = 'Confirm that you verified this is a different person.';
    if (duplicate && !justification.trim()) invalid.duplicateJustification = 'Explain how you verified that this is a different person.';
    setErrors(invalid);
    if (Object.keys(invalid).length) {
      setMessage('Check the highlighted fields.');
      window.setTimeout(() => feedback.current?.focus(), 0);
      return;
    }
    const submittedHash = window.location.hash;
    setPending(true);
    setMessage('');
    try {
      const result = await mutate(view === 'create' ? '/accounts' : `/accounts/${account!.staffId}/identity`, view === 'create' ? 'POST' : 'PUT', {
        identity, ...(view === 'create' ? { temporaryPassword: password } : { expectedRevision: account!.revision }),
        ...(duplicate ? { identityVerified: verified, duplicateJustification: justification } : {}),
      });
      const created = view === 'create';
      identityDrafts.current.delete(created ? 'create' : route.staffId ?? '');
      if (window.location.hash !== submittedHash) return;
      await detail(result.staffId, true);
      setSuccess(created ? `Account ${result.staffId} created. Give the temporary password to the staff member securely. It expires in 24 hours.`
        : result.revision === account!.revision ? 'No identity changes to save.' : 'Identity details saved. The previous version remains in identity history.');
      mutation.current = null;
    } catch (error) { fail(error); }
    finally { setPending(false); }
  }
  async function statusOrRecovery() {
    if (pending || !account || !confirmation) return;
    const invalid: FieldErrors = {};
    if (confirmation === 'recovery' || (confirmation === 'reactivate' && resetPassword)) {
      const issue = passwordError(password);
      if (issue) invalid.temporaryPassword = issue;
    }
    if (confirmation === 'reactivate' && !reviewed) invalid.accessReviewed = 'Confirm that you reviewed the permissions and assignments.';
    setErrors(invalid);
    if (Object.keys(invalid).length) {
      setMessage('Check the highlighted fields.');
      focusFeedback();
      return;
    }
    const submittedHash = window.location.hash;
    setPending(true);
    setMessage('');
    try {
      const result = await mutate(`/accounts/${account.staffId}/${confirmation === 'recovery' ? 'recovery' : 'status'}`, 'POST', {
        expectedRevision: account.revision, confirmedStaffId: account.staffId,
        ...(confirmation === 'recovery' ? { temporaryPassword: password } : {
          state: confirmation === 'disable' ? 'DISABLED' : account.activated ? 'ACTIVE' : 'PENDING_ACTIVATION', accessReviewed: reviewed,
          ...(confirmation === 'reactivate' ? { resetPassword, ...(resetPassword ? { temporaryPassword: password } : {}) } : {}),
        }),
      });
      const action = confirmation;
      if (window.location.hash !== submittedHash) return;
      await detail(account.staffId, true);
      setSuccess(action === 'recovery' ? `Temporary password issued. Expires ${new Date(result.expiresAt).toLocaleString()}. All existing sessions ended.`
        : action === 'disable' ? 'Account disabled. All existing sessions ended.'
          : result.expiresAt ? `Account reactivated with a temporary password. Expires ${new Date(result.expiresAt).toLocaleString()}. The staff member must set a permanent password at next sign-in.`
            : 'Account reactivated. The staff member must sign in again.');
      mutation.current = null;
    } catch (error) { fail(error); }
    finally { setPending(false); }
  }
  function openConfirmation(action: 'disable' | 'reactivate' | 'recovery') {
    setConfirmation(action);
    setReviewed(false);
    setResetPassword(false);
    setPassword('');
    setMessage('');
    setSuccess('');
    setErrors({});
  }
  function closeConfirmation() {
    if (pending) return;
    setConfirmation(null);
    setReviewed(false);
    setResetPassword(false);
    setPassword('');
    setMessage('');
    setErrors({});
  }
  async function readHistory(before?: string) {
    if (!account) return;
    if (!before) { navigate('history'); return; }
    setLoading(true);
    try {
      const page = await staffApi(`/accounts/${account.staffId}/identity-history${before ? `?before=${encodeURIComponent(before)}` : ''}`);
      setHistory(previous => before ? [...previous, ...page.items] : page.items);
      setHistoryCursor(page.nextCursor);
    } catch (error) { fail(error); }
    finally { setLoading(false); }
  }
  function passportWarning() {
    if (identity.documentType !== 'PASSPORT' || !identity.expirationDate || !shipDate) return false;
    const [year, month, day] = shipDate.split('-').map(Number);
    const lastDay = new Date(Date.UTC(year, month + 3, 0)).getUTCDate();
    const cutoff = new Date(Date.UTC(year, month + 2, Math.min(day, lastDay))).toISOString().slice(0, 10);
    return identity.expirationDate <= cutoff;
  }
  const formFields: FieldInfo = { ...identityFields, temporaryPassword: { id: confirmation === 'recovery' || confirmation === 'reactivate' ? 'recovery-password' : 'initial-password', label: 'Temporary password' },
    accessReviewed: { id: 'access-reviewed', label: 'Access review' } };
  const countryLabel = (code: string) => countries.find(country => country.code === code)?.name ?? code;
  const heading = view === 'list' ? 'Staff Accounts' : view === 'create' ? 'Create Staff Account' : view === 'edit' ? 'Edit Identity'
    : view === 'history' ? 'Identity History' : account?.name ?? 'Account Details';

  const recoveryLabel = account?.state === 'PENDING_ACTIVATION' ? 'Replace temporary password' : 'Reset password';
  const recoveryTitle = account?.state === 'PENDING_ACTIVATION' ? 'Replace Temporary Password' : 'Reset Password';
  const actionLabel = confirmation === 'disable' ? 'Disable account' : confirmation === 'reactivate' ? 'Reactivate account' : recoveryLabel;
  const pendingLabel = confirmation === 'disable' ? 'Disabling account…' : confirmation === 'reactivate' ? 'Reactivating account…'
    : account?.state === 'PENDING_ACTIVATION' ? 'Replacing temporary password…' : 'Resetting password…';
  return <section aria-busy={loading || (pending && !confirmation)} className="account-workspace">
    <div className="section-heading">
      <div className="task-heading"><h1 ref={title} tabIndex={-1}>{heading}</h1></div>
      {view === 'list' ? <button className="compact" disabled={pending || loading} onClick={() => { navigate('create'); }}>Create account</button>
        : <button className="secondary compact" disabled={pending} onClick={() => { navigate('list'); }}>Back to staff accounts</button>}
    </div>
    {!confirmation && <FormFeedback message={message} status={success || (pending ? 'Saving…' : undefined)} errors={errors} fields={formFields} summaryRef={feedback} />}
    {loading && <p role="status">Loading staff records…</p>}
    {view === 'list' && <>
      {items.length === 0 && !loading ? <p>No staff accounts to display. Create an account to begin.</p> : <div className="table-scroll">
        <table><caption className="sr-only">Staff accounts</caption><thead><tr><th scope="col">Staff ID</th><th scope="col">Name</th><th scope="col">Status</th><th scope="col">Account</th></tr></thead>
          <tbody>{items.map(item => <tr key={item.staffId}><th scope="row">{item.staffId}</th><td>{item.name}</td><td><StatusChip state={item.state} /></td>
            <td><button className="secondary compact" disabled={loading} onClick={() => void detail(item.staffId)} aria-label={`View details for ${item.staffId}`}>View details</button></td></tr>)}</tbody></table>
      </div>}
      {cursor && <button className="secondary compact" disabled={loading} onClick={() => { setLoading(true); void list(cursor); }}>Load more accounts</button>}
      {message && <button className="secondary compact" onClick={() => { setLoading(true); void list(); }}>Refresh accounts</button>}
    </>}
    {(view === 'create' || view === 'edit') && !loading && <form noValidate className="identity-form" onSubmit={event => { event.preventDefault(); void saveIdentity(); }}>
      <fieldset disabled={pending}><legend>Identity details</legend>
        <div className="field-grid">
          <div><label htmlFor="full-name">Full name</label><input id="full-name" {...fieldAttributes('fullName', 'full-name', errors)} autoComplete="off" required maxLength={400} value={identity.fullName} onChange={event => changeIdentity({ ...identity, fullName: event.target.value })} /><FieldError field="fullName" id="full-name" errors={errors} /></div>
          <div><label htmlFor="birth-date">Date of birth</label><input id="birth-date" {...fieldAttributes('dateOfBirth', 'birth-date', errors)} type="date" required max={shipDate} value={identity.dateOfBirth} onChange={event => changeIdentity({ ...identity, dateOfBirth: event.target.value })} /><FieldError field="dateOfBirth" id="birth-date" errors={errors} /></div>
          <div><label htmlFor="document-type">Document type</label><select id="document-type" {...fieldAttributes('documentType', 'document-type', errors)} value={identity.documentType} onChange={event => changeIdentity({ ...identity, documentType: event.target.value })}><option value="PASSPORT">Passport</option><option value="NATIONAL_ID">National identity document</option></select><FieldError field="documentType" id="document-type" errors={errors} /></div>
          <div><label htmlFor="issuing-country">Issuing country</label><select id="issuing-country" {...fieldAttributes('issuingCountry', 'issuing-country', errors)} required value={identity.issuingCountry} onChange={event => changeIdentity({ ...identity, issuingCountry: event.target.value })}><option value="">Select country</option>{countries.map(country => <option key={country.code} value={country.code}>{country.name}</option>)}</select><FieldError field="issuingCountry" id="issuing-country" errors={errors} /></div>
          <div><label htmlFor="document-number">Document number</label><input id="document-number" {...fieldAttributes('documentNumber', 'document-number', errors)} required autoComplete="off" maxLength={128} value={identity.documentNumber} onChange={event => changeIdentity({ ...identity, documentNumber: event.target.value })} /><FieldError field="documentNumber" id="document-number" errors={errors} /></div>
          <div><label htmlFor="expiration-date">Expiration date {identity.documentType === 'NATIONAL_ID' && '(if applicable)'}</label><input id="expiration-date" {...fieldAttributes('expirationDate', 'expiration-date', errors)} type="date" required={identity.documentType === 'PASSPORT'} value={identity.expirationDate ?? ''} onChange={event => changeIdentity({ ...identity, expirationDate: event.target.value || null })} /><FieldError field="expirationDate" id="expiration-date" errors={errors} /></div>
        </div>
        {passportWarning() && <p className="notice" role="status">This passport is expired or expires within three months. You can still create or update this account.</p>}
      </fieldset>
      {view === 'create' && <fieldset disabled={pending}><legend>Initial access</legend>
        <p>The account stays pending until the staff member changes this temporary password. It expires after 24 hours.</p>
        <label htmlFor="initial-password">Temporary password</label><input id="initial-password" {...fieldAttributes('temporaryPassword', 'initial-password', errors, 'initial-password-rules')} required type="password" autoComplete="new-password" value={password} onChange={event => setPassword(event.target.value)} /><FieldError field="temporaryPassword" id="initial-password" errors={errors} />
        <p id="initial-password-rules" className="hint">Use at least 15 characters. Share it securely with the staff member.</p>
      </fieldset>}
      {duplicate && <fieldset disabled={pending}><legend>Possible duplicate</legend>
        <p>The name and date of birth match an existing identity. Verify that this is a different person before proceeding.</p>
        <label className="check-label"><input id="identity-verified" {...fieldAttributes('identityVerified', 'identity-verified', errors)} type="checkbox" required checked={verified} onChange={event => setVerified(event.target.checked)} />I verified this is a different person.</label><FieldError field="identityVerified" id="identity-verified" errors={errors} />
        <label htmlFor="duplicate-reason">Verification justification</label><textarea id="duplicate-reason" {...fieldAttributes('duplicateJustification', 'duplicate-reason', errors)} required maxLength={1000} value={justification} onChange={event => setJustification(event.target.value)} /><FieldError field="duplicateJustification" id="duplicate-reason" errors={errors} />
      </fieldset>}
      <button className="compact" disabled={pending}>{pending ? 'Saving…' : view === 'create' ? 'Create account' : 'Save identity'}</button>
    </form>}
    {view === 'detail' && !loading && account && <>
      <div className="account-meta"><strong>{account.staffId}</strong><StatusChip state={account.state} /></div>
      {account.identity ? <dl className="identity-details">{Object.entries({ 'Full name': account.identity.fullName, 'Date of birth': account.identity.dateOfBirth,
        'Document type': documentLabel(account.identity.documentType), 'Issuing country': countryLabel(account.identity.issuingCountry),
        'Document number': account.identity.documentNumber, 'Expiration date': account.identity.expirationDate ?? 'Does not expire' }).map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
        : <p>Identity details are incomplete. Complete the local demo setup or add the identity details.</p>}
      <div className="action-row"><button className="secondary compact" disabled={pending} onClick={() => { navigate('edit'); }}>Edit identity</button>
        <button className="secondary compact" disabled={loading || pending} onClick={() => void readHistory()}>View identity history</button></div>
      <section className="access-review"><h2>Current Access</h2>
        {account.administrativePermissions?.length ? <ul className="permission-list" aria-label="Administrative permissions">
          {account.administrativePermissions.map(permission => <li className="permission-chip" key={permission}>{permissionLabel(permission)}</li>)}
        </ul> : <p>No administrative permissions</p>}<p>No venue assignments configured.</p></section>
      <section className="account-actions"><h2>Account Controls</h2>
        <div className="action-row"><button className={account.state === 'DISABLED' ? 'secondary compact' : 'danger compact'} disabled={pending} onClick={() => openConfirmation(account.state === 'DISABLED' ? 'reactivate' : 'disable')}>{account.state === 'DISABLED' ? 'Reactivate account' : 'Disable account'}</button>
          {account.state !== 'DISABLED' && <button className="secondary compact" disabled={pending} onClick={() => openConfirmation('recovery')}>{recoveryLabel}</button>}</div>
        {confirmation && <AccountActionDialog title={confirmation === 'disable' ? 'Disable Account?' : confirmation === 'reactivate' ? 'Reactivate Account?' : recoveryTitle} pending={pending} onDismiss={closeConfirmation}>
          <p className="dialog-account"><strong>{account.name}</strong><span>{account.staffId}</span></p>
          <p id="account-action-description">{confirmation === 'reactivate'
            ? 'Review access before reactivation. Permissions stay unchanged. The staff member must sign in again.'
            : confirmation === 'disable' ? 'Access will be blocked and all active sessions for this account will end.'
              : account.state === 'PENDING_ACTIVATION'
                ? 'Replace a lost or expired onboarding password. The previous temporary password will stop working and all existing sessions will end. The account remains pending activation until the staff member sets a permanent password.'
                : 'This replaces the current password and ends all existing sessions. The staff member must use the temporary password and set a permanent password at next sign-in.'}</p>
          <FormFeedback message={message} status={pending ? pendingLabel : undefined} errors={errors} fields={formFields} summaryRef={dialogFeedback} />
          <form noValidate onSubmit={event => { event.preventDefault(); void statusOrRecovery(); }}>
            <fieldset disabled={pending}>
              {confirmation === 'reactivate' && <>
                <h3>Current Access</h3>
                {account.administrativePermissions?.length ? <ul className="permission-list" aria-label="Administrative permissions">
                  {account.administrativePermissions.map(permission => <li className="permission-chip" key={permission}>{permissionLabel(permission)}</li>)}
                </ul> : <p>No administrative permissions</p>}
                <p>No venue assignments configured.</p>
                <label className="check-label"><input id="access-reviewed" data-initial-focus {...fieldAttributes('accessReviewed', 'access-reviewed', errors)} type="checkbox" required checked={reviewed} onChange={event => {
                  setReviewed(event.target.checked);
                  setErrors(previous => { const next = { ...previous }; delete next.accessReviewed; return next; });
                  setMessage('');
                }} />I reviewed the permissions and assignments.</label>
                <FieldError field="accessReviewed" id="access-reviewed" errors={errors} />
                <label className="check-label"><input type="checkbox" checked={resetPassword} onChange={event => {
                  setResetPassword(event.target.checked); setPassword(''); setErrors({}); setMessage('');
                }} />Require a password reset</label>
              </>}
              {(confirmation === 'recovery' || (confirmation === 'reactivate' && resetPassword)) && <><label htmlFor="recovery-password">Temporary password</label>
                <input id="recovery-password" data-initial-focus={confirmation === 'recovery' ? '' : undefined} {...fieldAttributes('temporaryPassword', 'recovery-password', errors, 'recovery-password-rules')} required type="password" autoComplete="new-password" value={password} onChange={event => setPassword(event.target.value)} />
                <FieldError field="temporaryPassword" id="recovery-password" errors={errors} /><p id="recovery-password-rules" className="hint">At least 15 characters. Expires after 24 hours.{confirmation === 'reactivate' && ' The staff member must set a permanent password at next sign-in.'}</p></>}
            </fieldset>
            <div className="action-row dialog-actions">
              <button type="button" className="secondary compact" data-initial-focus={confirmation === 'disable' ? '' : undefined} disabled={pending} onClick={closeConfirmation}>Cancel</button>
              <button className={confirmation === 'disable' ? 'danger compact' : 'compact'} disabled={pending}>{pending ? pendingLabel : actionLabel}</button>
            </div>
          </form>
        </AccountActionDialog>}
      </section>
    </>}
    {view === 'history' && !loading && account && <><p><strong>{account.staffId}</strong></p>
      {history.length === 0 && !loading && <p>No identity versions recorded.</p>}
      {history.map(version => <section className="history-version" key={version.id}><h2>Version {version.version}</h2>
        <dl className="history-meta"><div><dt>Changed by</dt><dd>{version.changedBy}</dd></div>
          <div><dt>Recorded at</dt><dd><time dateTime={version.changedAt}>{new Date(version.changedAt).toLocaleString()}</time></dd></div></dl>
        <dl className="identity-details"><div><dt>Full name</dt><dd>{version.identity.fullName}</dd></div><div><dt>Date of birth</dt><dd>{version.identity.dateOfBirth}</dd></div><div><dt>Document type</dt><dd>{documentLabel(version.identity.documentType)}</dd></div><div><dt>Issuing country</dt><dd>{countryLabel(version.identity.issuingCountry)}</dd></div><div><dt>Document number</dt><dd>{version.identity.documentNumber}</dd></div><div><dt>Expiration date</dt><dd>{version.identity.expirationDate ?? 'Does not expire'}</dd></div>
          {version.identity.duplicateJustification && <div><dt>Verification justification</dt><dd>{version.identity.duplicateJustification}</dd></div>}</dl></section>)}
      {historyCursor && <button className="secondary compact" disabled={loading} onClick={() => void readHistory(historyCursor)}>Load more history</button>}
      <button className="secondary compact" onClick={() => navigate('detail')}>Back to account details</button>
    </>}
  </section>;
}
