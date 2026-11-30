import { useCallback, useEffect, useRef, useState } from 'react';
import { StaffAccounts } from './features/staff-accounts/StaffAccounts';
import { PasswordChange } from './features/staff-accounts/PasswordChange';
import { AuthFrame, StaffShell } from './shell/PortalFrame';
import type { StaffSection } from './shell/PortalFrame';
import { Roles } from './features/staff-accounts/Roles';
import { Restaurants } from './features/dining/Restaurants';
import { staffApi } from './shared/staffApi';
import { FieldError, FormFeedback, fieldAttributes } from './shared/FormValidation';
import type { FieldErrors, FieldInfo } from './shared/FormValidation';

const base = '/api/v1/staff/auth';
const request = (url: string, options: RequestInit = {}) => fetch(url, { ...options, signal: AbortSignal.timeout(8000) });
const hashSection = (): StaffSection | null => window.location.hash.startsWith('#/roles') ? 'roles'
  : window.location.hash.startsWith('#/accounts') ? 'accounts' : window.location.hash.startsWith('#/restaurants') ? 'restaurants' : null;
const signInFields: FieldInfo = { staffId: { id: 'staff-id', label: 'Staff ID' }, password: { id: 'password', label: 'Password' } };
const invalidDetails = "Some details aren't valid. Check the highlighted fields.";

export function App() {
  const [staffId, setStaffId] = useState('');
  const [password, setPassword] = useState('');
  const [visible, setVisible] = useState(false);
  const [actor, setActor] = useState<string | null>(null);
  const [name, setName] = useState<string | null>(null);
  const [passwordChange, setPasswordChange] = useState(false);
  const [permissions, setPermissions] = useState<string[]>([]);
  const [roleLabel, setRoleLabel] = useState<string | null>(null);
  const [requested, setRequested] = useState<StaffSection | null>(hashSection);
  const [success, setSuccess] = useState('');
  const [pending, setPending] = useState(false);
  // Until the session check answers, do not draw the sign-in form: a signed-in administrator would see it flash.
  const [checking, setChecking] = useState(true);
  const [message, setMessage] = useState('');
  // R-01 Decision 5: staff see Restaurants when the restaurant list has an item for them. Visibility is not authorization.
  const [diningFor, setDiningFor] = useState<{ staffId: string; visible: boolean } | null>(null);
  const heading = useRef<HTMLHeadingElement>(null);
  const feedback = useRef<HTMLParagraphElement>(null);
  const [fieldErrors, setFieldErrors] = useState<FieldErrors>({});
  const fieldErrorCount = Object.keys(fieldErrors).length;
  const errorSummary = useRef<HTMLDivElement>(null);
  const authenticationRequired = useCallback(() => {
    setActor(null);
    setPermissions([]);
    setRoleLabel(null);
    setMessage('Your session ended. Sign in to continue.');
  }, []);

  async function session() {
    const response = await request(`${base}/session`, { cache: 'no-store' });
    if (response.ok) {
      const body = await response.json();
      setActor(body.staffId);
      setName(body.fullName ?? null);
      setPasswordChange(body.passwordChangeRequired === true);
      setPermissions(body.administrativePermissions ?? []);
          setRoleLabel(typeof body.roleLabel === 'string' ? body.roleLabel : null);
      return body.staffId as string;
    }
    if (response.status === 401) {
      setActor(null);
      return null;
    }
    throw new Error('The service is unavailable. Try again later.');
  }

  useEffect(() => {
    const follow = () => setRequested(hashSection());
    window.addEventListener('hashchange', follow);
    window.addEventListener('popstate', follow);
    return () => { window.removeEventListener('hashchange', follow); window.removeEventListener('popstate', follow); };
  }, []);

  useEffect(() => {
    let active = true;
    const controller = new AbortController();
    const timeout = window.setTimeout(() => controller.abort(), 8000);
    void fetch(`${base}/session`, { cache: 'no-store', signal: controller.signal }).then(async response => {
      if (response.ok) {
        const body = await response.json();
        if (active) {
          setActor(body.staffId);
          setName(body.fullName ?? null);
          setPasswordChange(body.passwordChangeRequired === true);
          setPermissions(body.administrativePermissions ?? []);
          setRoleLabel(typeof body.roleLabel === 'string' ? body.roleLabel : null);
        }
      } else if (response.status !== 401) {
        throw new Error('Service unavailable');
      }
    }).catch(() => {
      if (active) setMessage('The service is unavailable. Try again later.');
    }).finally(() => { window.clearTimeout(timeout); if (active) setChecking(false); });
    return () => { active = false; controller.abort(); window.clearTimeout(timeout); };
  }, []);

  /** Checks for empty fields before the request, as the passenger sign-in does. The server still checks everything. */
  function signIn() {
    if (pending) return;
    const invalid: FieldErrors = {};
    if (!staffId.trim()) invalid.staffId = 'Enter your Staff ID.';
    if (!password) invalid.password = 'Enter your password.';
    setFieldErrors(invalid);
    if (Object.keys(invalid).length > 0) {
      setMessage('');
      setSuccess('');
      window.setTimeout(() => errorSummary.current?.focus(), 0);
      return;
    }
    void submit();
  }

  async function submit(logout = false) {
    if (pending) return;
    setPending(true);
    setMessage('');
    setSuccess('');
    try {
      const csrf = await request(`${base}/csrf`, { cache: 'no-store' });
      if (!csrf.ok) throw new Error('The service is unavailable. Try again later.');
      const token = await csrf.json();
      const response = await request(`${base}/${logout ? 'logout' : 'login'}`, {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token.token },
        body: logout ? undefined : JSON.stringify({ staffId, password }),
      });
      if (!response.ok) {
        const body = await response.json();
        if (!logout && ((response.status === 400 && body.code === 'INVALID_REQUEST')
          || (response.status === 401 && body.code === 'INVALID_CREDENTIALS'))) {
          setPassword('');
          throw new Error('Sign-in failed. Check your Staff ID and password.');
        }
        if (response.status === 401) setPassword('');
        throw new Error(body.message ?? 'The service is unavailable. Try again later.');
      }
      setPassword('');
      if (logout) {
        window.history.replaceState(null, '', window.location.pathname + window.location.search);
        // replaceState fires no hashchange, so also forget the area the previous user opened.
        setRequested(null);
        setActor(null);
        window.setTimeout(() => heading.current?.focus(), 0);
      } else {
        const body = await response.json();
        setActor(body.staffId);
        setName(body.fullName ?? null);
        setPasswordChange(body.passwordChangeRequired === true);
        setPermissions(body.administrativePermissions ?? []);
          setRoleLabel(typeof body.roleLabel === 'string' ? body.roleLabel : null);
      }
    } catch (error) {
      let recovered = false;
      try {
        const current = await session();
        recovered = logout ? current === null : current !== null;
      } catch { /* Preserve the current state until an explicit retry. */ }
      if (!recovered) {
        setMessage(error instanceof Error ? error.message : 'The service is unavailable. Try again later.');
        window.setTimeout(() => feedback.current?.focus(), 0);
      }
    } finally {
      setPending(false);
    }
  }

  const permanent = Boolean(actor && !passwordChange);
  const seesAllRestaurants = permissions.includes('dining.restaurants.manage') || permissions.includes('staff.assignments.manage');
  useEffect(() => {
    if (!permanent || !actor || seesAllRestaurants) return;
    let active = true;
    staffApi('/dining/restaurants').then(result => { if (active) setDiningFor({ staffId: actor, visible: Array.isArray(result?.items) && result.items.length > 0 }); })
      .catch(() => { if (active) setDiningFor({ staffId: actor, visible: false }); });
    return () => { active = false; };
  }, [permanent, actor, seesAllRestaurants]);
  const diningVisible = seesAllRestaurants ? true : diningFor?.staffId === actor ? diningFor.visible : null;
  const sections: StaffSection[] = [];
  if (permanent && permissions.includes('staff.accounts.manage')) sections.push('accounts');
  if (permanent && permissions.includes('staff.roles.manage')) sections.push('roles');
  if (permanent && diningVisible) sections.push('restaurants');
  const waitingForDining = permanent && diningVisible === null && (requested === 'restaurants' || sections.length === 0);
  // Open the requested area when the user may use it. Otherwise open the first permitted area.
  const section = requested && sections.includes(requested) ? requested : sections[0] ?? null;
  const status = <p ref={feedback} tabIndex={-1} role={message ? 'alert' : 'status'} aria-live={message ? 'assertive' : 'polite'} className="feedback">
    {message || success || (pending ? 'Please wait…' : '')}
  </p>;
  if (actor && !passwordChange) {
    return <StaffShell staffId={actor} name={name} roleLabel={roleLabel} sections={sections} active={section} signingOut={pending} onSignOut={() => void submit(true)}>
      <main className="shell-main">
        {section === 'accounts' ? <StaffAccounts onAuthenticationRequired={authenticationRequired} currentStaffId={actor}
          canManageAssignments={permissions.includes('staff.assignments.manage')}
          canOpenRoles={permissions.includes('staff.roles.manage')} />
          : section === 'roles' ? <Roles onAuthenticationRequired={authenticationRequired} canOpenAccounts={permissions.includes('staff.accounts.manage')} />
          : section === 'restaurants' ? <Restaurants permissions={permissions} onAuthenticationRequired={authenticationRequired} />
          : waitingForDining ? <p role="status" className="sr-only">Loading…</p> : <>
          <h1 aria-live="polite" ref={heading} tabIndex={-1}>Staff portal</h1>
          <p>You are signed in. Your account doesn't have access to any portal functions yet.</p>
        </>}
        {status}
      </main>
    </StaffShell>;
  }
  // While the session check runs, draw no sign-in page at all: not the form, and not its frame.
  if (checking) return <div className="session-check"><p role="status" className="sr-only">Checking your session…</p></div>;
  return <AuthFrame session={actor ? { staffId: actor, signingOut: pending, onSignOut: () => void submit(true) } : undefined}>
    <h1 aria-live="polite" ref={heading} tabIndex={-1}>{actor ? 'Change password' : 'Sign in'}</h1>
    {actor ? <PasswordChange onComplete={() => {
      setActor(null);
      setName(null);
      setPasswordChange(false);
      setSuccess('Sign in with your new password. If the change was interrupted, use the password that is currently valid.');
      window.setTimeout(() => heading.current?.focus(), 0);
    }} /> : <form noValidate onSubmit={event => { event.preventDefault(); signIn(); }}>
      <p className="intro">Use your Staff ID and password.</p>
      <FormFeedback message={fieldErrorCount ? invalidDetails : ''} errors={fieldErrors} fields={signInFields} summaryRef={errorSummary} />
      <label htmlFor="staff-id">Staff ID</label>
      <input id="staff-id" name="username" autoComplete="username" autoCapitalize="characters" spellCheck={false}
        value={staffId} {...fieldAttributes('staffId', 'staff-id', fieldErrors)} onChange={event => {
          const input = event.currentTarget;
          const start = input.selectionStart;
          const end = input.selectionEnd;
          setStaffId(input.value.replace(/[a-z]/g, letter => letter.toUpperCase()));
          requestAnimationFrame(() => input.setSelectionRange(start, end));
        }} />
      <FieldError field="staffId" id="staff-id" errors={fieldErrors} />
      <div className="field-label">
        <label htmlFor="password">Password</label>
        <button type="button" className="text-toggle" aria-pressed={visible} aria-controls="password" onClick={() => setVisible(value => !value)}>
          {visible ? 'Hide password' : 'Show password'}</button>
      </div>
      <input id="password" name="password" autoComplete="current-password" type={visible ? 'text' : 'password'}
        value={password} {...fieldAttributes('password', 'password', fieldErrors)} onChange={event => setPassword(event.target.value)} />
      <FieldError field="password" id="password" errors={fieldErrors} />
      <button type="submit" disabled={pending}>{pending ? 'Signing in…' : 'Sign in'}</button>
    </form>}
    {status}
  </AuthFrame>;
}
