import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { staffApi, StaffApiError } from '../../shared/staffApi';
import { FieldError, FormFeedback, fieldAttributes, identityErrors, identityFields, searchError, serverFieldErrors } from '../../shared/FormValidation';
import type { FieldErrors, FieldInfo, IdentityInput } from '../../shared/FormValidation';
import { AccountActionDialog } from '../../shared/AccountActionDialog';
import { AssignmentTable, CreateVenueAccess, VenueAccess, assignmentsOf, venueCount } from './VenueAccess';
import type { Draft, VenueAccessHandle } from './VenueAccess';
import type { Assignment, VenueNames } from './venueModel';
import { StatusChip } from '../../shared/StatusChip';

type Identity = IdentityInput;
type View = 'list' | 'create' | 'detail' | 'edit' | 'history';
type Route = { view: View; staffId?: string };
function readRoute(): Route {
  if (window.location.hash === '#/accounts/new') return { view: 'create' };
  const match = window.location.hash.match(/^#\/accounts\/(STAFF-[0-9]{6,19})(?:\/(edit|history))?$/);
  return match ? { view: match[2] === 'edit' ? 'edit' : match[2] === 'history' ? 'history' : 'detail', staffId: match[1] } : { view: 'list' };
}
const permissionLabel = (permission: string) => ({ 'audit.read': 'View audit records', 'staff.accounts.manage': 'Manage staff accounts',
  'staff.roles.manage': 'Manage roles', 'staff.assignments.manage': 'Manage venue assignments',
  'dining.restaurants.manage': 'Manage restaurants' }[permission] ?? 'Other administrative access');
const documentLabel = (type: string) => type === 'PASSPORT' ? 'Passport' : type === 'NATIONAL_ID' ? 'National identity document' : 'Identity document';
type StatusChange = { fromState: string; toState: string; reason: string | null; changedBy: string | null; changedAt: string };
type Account = { staffId: string; name: string; state: string; revision: number; activated: boolean; identity?: Identity; administrativePermissions?: string[];
  signInStatus?: string; signedInNow?: boolean; temporaryPasswordExpiresAt?: string | null; createdAt?: string; createdBy?: string | null;
  lastSignInAt?: string | null; lastStatusChange?: StatusChange | null; attention?: string[]; assignments?: Assignment[] };
type Filters = { q: string; state: string };
const noFilters: Filters = { q: '', state: '' };
const isFiltered = (filters: Filters) => filters.q.trim() !== '' || filters.state !== '';
const attentionLabel = (code: string) => ({ TEMPORARY_PASSWORD_EXPIRED: 'Temporary password expired', DOCUMENT_EXPIRED: 'Document expired',
  DOCUMENT_EXPIRING: 'Document expires soon' }[code] ?? 'Needs attention');
function describe(page: { items: unknown[]; nextCursor: string | null }, filters: Filters) {
  if (!isFiltered(filters)) return '';
  const count = page.items.length;
  return count === 0 ? 'No staff accounts match.' : `Showing ${count} ${count === 1 ? 'account' : 'accounts'}${page.nextCursor ? '. More are available' : ''}.`;
}
/** The search text goes in the request body, never in the URL. */
function fetchPage(filters: Filters, before?: string) {
  if (!isFiltered(filters)) return staffApi(`/accounts${before ? `?before=${encodeURIComponent(before)}` : ''}`);
  const body: Record<string, unknown> = {};
  if (filters.q.trim()) body.q = filters.q.trim();
  if (filters.state) body.state = filters.state;
  if (before) body.before = before;
  return staffApi('/accounts/search', 'POST', body);
}
type IdentityChange = { field: string; before: string | null; after: string | null };
type History = { id: string; version: number; identity: Identity & { duplicateJustification?: string }; changes: IdentityChange[]; changedBy: string; changedAt: string };
type Country = { code: string; name: string };
const emptyIdentity: Identity = { fullName: '', dateOfBirth: '', documentType: 'PASSPORT', issuingCountry: '', documentNumber: '', expirationDate: null };
/** Show a busy message only after a short delay, and keep it for a minimum time, so quick requests cause no flash. */
function useDelayed(value: string, delay = 250, hold = 400) {
  const [shown, setShown] = useState('');
  const startedAt = useRef(0);
  useEffect(() => {
    if (value) {
      const timer = window.setTimeout(() => { startedAt.current = Date.now(); setShown(value); }, delay);
      return () => window.clearTimeout(timer);
    }
    const timer = window.setTimeout(() => setShown(''), Math.max(0, hold - (Date.now() - startedAt.current)));
    return () => window.clearTimeout(timer);
  }, [value, delay, hold]);
  return shown;
}
/** Both labels share one grid cell, so the button keeps the width of the longer label while it is busy. */
function BusyLabel({ busy, idle, working }: { busy: boolean; idle: string; working: string }) {
  return <span className="busy-label">
    <span aria-hidden={busy || undefined} data-hidden={busy}>{idle}</span>
    <span aria-hidden={!busy || undefined} data-hidden={!busy}>{working}</span>
  </span>;
}
function AttentionMark({ reasons }: { reasons: string[] }) {
  if (reasons.length === 0) return null;
  const labels = reasons.map(attentionLabel);
  return <>
    <span className="attention-icon" role="img" tabIndex={0} aria-label={`Needs attention: ${labels.join('; ')}`}>
      <svg viewBox="0 0 20 20" width="18" height="18" aria-hidden="true" focusable="false"><path d="M10 2.5 18.5 17h-17z" fill="currentColor" stroke="currentColor" strokeWidth="1.5" strokeLinejoin="round" /><path d="M10 7.5v4.2M10 13.2v1.6" stroke="#fff" strokeWidth="1.7" strokeLinecap="round" /></svg>
      <span className="attention-tip" aria-hidden="true">{labels.map(label => <span key={label}>{label}</span>)}</span>
    </span>
    <ul className="attention-lines">{labels.map(label => <li key={label}>{label}</li>)}</ul>
  </>;
}
const fieldLabel = (field: string) => ({ fullName: 'Full name', dateOfBirth: 'Date of birth', documentType: 'Document type', issuingCountry: 'Issuing country',
  documentNumber: 'Document number', expirationDate: 'Expiration date' }[field] ?? field);
function signInLabel(account: Account) {
  switch (account.signInStatus) {
    case 'CAN_SIGN_IN': return 'Can sign in';
    case 'PASSWORD_CHANGE_REQUIRED': return 'Can sign in only to change the password';
    case 'TEMPORARY_PASSWORD_EXPIRED': return 'Cannot sign in. The temporary password expired.';
    case 'BLOCKED': return account.state === 'ARCHIVED' ? 'Cannot sign in. The account is archived.' : 'Cannot sign in. The account is disabled.';
    default: return 'Not available';
  }
}
const dateFormat = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
const timeFormat = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const formatDate = (iso: string) => {
  const [year, month, day] = iso.split('-').map(Number);
  return dateFormat.format(new Date(Date.UTC(year, month - 1, day)));
};
const formatTime = (iso: string) => timeFormat.format(new Date(iso));
const byName = (countries: Country[]) => [...countries].sort((a, b) => a.name.localeCompare(b.name, 'en'));
function MaskedValue({ value, label }: { value: string; label: string }) {
  const [shown, setShown] = useState(false);
  const characters = Array.from(value);
  return <span className="masked-value">
    {shown ? <span>{value}</span> : <span><span aria-hidden="true">•••• </span>{characters.length > 4
      ? <><span className="sr-only">Hidden, ending in </span>{characters.slice(-4).join('')}</> : <span className="sr-only">Hidden</span>}</span>}
    <button type="button" className="text-button" aria-label={`${shown ? 'Hide' : 'Show'} ${label}`} onClick={() => setShown(value => !value)}>{shown ? 'Hide' : 'Show'}</button>
  </span>;
}

type Issued = { staffId: string; name: string; password: string; expiresAt: string };
function IssuedPassword({ issued, onClose }: { issued: Issued; onClose: () => void }) {
  const [copyStatus, setCopyStatus] = useState('');
  async function copy() {
    try {
      await navigator.clipboard.writeText(issued.password);
      setCopyStatus('Copied');
    } catch {
      setCopyStatus('Copy is not available. Select the password and copy it manually.');
    }
  }
  return <section className="issued-password" aria-labelledby="issued-password-title">
    <h2 id="issued-password-title">Temporary password for {issued.name}</h2>
    <p><strong>{issued.staffId}</strong></p>
    <p>This password is shown one time. Copy it now and give it to the staff member securely. It expires {formatTime(issued.expiresAt)}.</p>
    <p className="issued-password-label" id="issued-password-label">Temporary password</p>
    <p className="issued-password-value" id="issued-password"><code>{issued.password}</code></p>
    <div className="action-row">
      <button type="button" className="secondary compact" onClick={() => void copy()}>Copy password</button>
      <button type="button" className="secondary compact" onClick={onClose}>Done</button>
    </div>
    <p role="status" className="hint">{copyStatus}</p>
  </section>;
}

export function StaffAccounts({ onAuthenticationRequired, currentStaffId, canManageAssignments = false, canOpenRoles = false }: {
  onAuthenticationRequired: () => void; currentStaffId?: string; canManageAssignments?: boolean; canOpenRoles?: boolean;
}) {
  const [items, setItems] = useState<Account[]>([]);
  const [countries, setCountries] = useState<Country[]>([]);
  const [shipDate, setShipDate] = useState('');
  const [cursor, setCursor] = useState<string | null>(null);
  const [account, setAccount] = useState<Account | null>(null);
  const [route, setRoute] = useState<Route>(readRoute);
  const [reload, setReload] = useState(0);
  const [draft, setDraft] = useState<Filters>(noFilters);
  const applied = useRef<Filters>(noFilters);
  const [searched, setSearched] = useState(false);
  const [resultNote, setResultNote] = useState('');
  const view = route.view;
  const [identity, setIdentity] = useState<Identity>(emptyIdentity);
  const [issued, setIssued] = useState<Issued | null>(null);
  const [pending, setPending] = useState(false);
  const [loading, setLoading] = useState(true);
  const [listBusy, setListBusy] = useState('');
  // Keep the page-change data that is already known, so a page change fetches only what is missing.
  const referenceReady = useRef(false);
  const fresh = useRef<Account | null>(null);
  // Only the newest list request may change the rows. An older answer is dropped.
  const listSeq = useRef(0);
  const itemsRef = useRef<Account[]>([]);
  const [hint, setHint] = useState<{ staffId: string; name: string } | null>(null);
  const busyShown = useDelayed(listBusy || (route.view === 'list' && loading && items.length > 0 ? 'Loading accounts…' : ''));
  const [historyBusy, setHistoryBusy] = useState(false);
  const [historyNote, setHistoryNote] = useState('');
  const [message, setMessage] = useState('');
  const [success, setSuccess] = useState('');
  const [duplicate, setDuplicate] = useState(false);
  const [verified, setVerified] = useState(false);
  const [justification, setJustification] = useState('');
  const [confirmation, setConfirmation] = useState<'disable' | 'reactivate' | 'recovery' | null>(null);
  const [reviewed, setReviewed] = useState(false);
  const [reason, setReason] = useState('');
  const [loadedAt, setLoadedAt] = useState(0);
  // The Venue access section keeps these current after each assignment change, for the reactivation review.
  const [venueAccess, setVenueAccess] = useState<{ staffId: string; items: Assignment[]; venues: VenueNames } | null>(null);
  // Decision 12: venue roles chosen in the create form, and the prompt that shows once after creation.
  const [createVenues, setCreateVenues] = useState<Draft>({});
  const [venuePrompt, setVenuePrompt] = useState<{ staffId: string; error: string; kept: Draft } | null>(null);
  const venueAccessRef = useRef<VenueAccessHandle>(null);
  const [history, setHistory] = useState<History[]>([]);
  const [historyCursor, setHistoryCursor] = useState<string | null>(null);
  const feedback = useRef<HTMLDivElement>(null);
  const dialogFeedback = useRef<HTMLDivElement>(null);
  const [errors, setErrors] = useState<FieldErrors>({});
  const title = useRef<HTMLHeadingElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  const identityDrafts = useRef(new Map<string, Identity>());
  const trackVenueAccess = useCallback((staffId: string, items: Assignment[], venues: VenueNames) => {
    setVenueAccess({ staffId, items, venues });
  }, []);
  // Venue and role changes advance the account revision. Read the account again so later actions use the current revision.
  const refreshAccount = useCallback(async (staffId: string) => {
    try {
      const current: Account = await staffApi(`/accounts/${staffId}`);
      setAccount(previous => previous?.staffId === staffId ? current : previous);
    } catch { /* The next action reports any problem. */ }
  }, []);
  const focusFeedback = useCallback(() => {
    window.setTimeout(() => (dialogFeedback.current ?? feedback.current)?.focus(), 0);
  }, []);

  const fail = useCallback((error: unknown) => {
    if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
    if (error instanceof StaffApiError && error.code === 'DUPLICATE_REVIEW_REQUIRED') setDuplicate(true);
    // On the account page, show the current access and revision after a conflict. The edit form keeps the old revision,
    // so a save there cannot silently replace another administrator's identity change.
    const current = readRoute();
    if (error instanceof StaffApiError && error.code === 'REVISION_CONFLICT' && current.view === 'detail' && current.staffId) void refreshAccount(current.staffId);
    setErrors(serverFieldErrors(error));
    setMessage(error instanceof Error ? error.message : 'The service is unavailable. Try again later.');
    focusFeedback();
  }, [onAuthenticationRequired, focusFeedback, refreshAccount]);

  const list = useCallback(async (before?: string, cleared = false) => {
    const seq = ++listSeq.current;
    try {
      const page = await fetchPage(applied.current, before);
      if (seq !== listSeq.current) return;
      setItems(previous => before ? [...previous, ...page.items] : page.items);
      setCursor(page.nextCursor);
      setCountries(byName(page.countries));
      setShipDate(page.shipLocalDate);
      if (!before) setResultNote(cleared ? 'Search cleared. Showing all accounts.' : describe(page, applied.current));
    } catch (error) { fail(error); }
    finally { setListBusy(''); }
  }, [fail]);
  function submitSearch(event: FormEvent) {
    event.preventDefault();
    if (listBusy) return;
    const problem = searchError(draft.q);
    if (problem) {
      setErrors({ q: problem });
      setMessage('');
      focusFeedback();
      return;
    }
    applied.current = { ...draft, q: draft.q.trim() };
    setSearched(isFiltered(applied.current));
    setDraft(applied.current);
    setErrors({});
    setMessage('');
    setListBusy('Searching…');
    void list();
  }
  function clearSearch() {
    if (listBusy) return;
    applied.current = noFilters;
    setSearched(false);
    setDraft(noFilters);
    setErrors({});
    setMessage('');
    setListBusy('Loading accounts…');
    void list(undefined, true);
    // The Clear button leaves the row, so keep keyboard focus on the field.
    document.getElementById('search-text')?.focus();
  }
  useEffect(() => {
    function restoreRoute() {
      const next = readRoute();
      const known = next.staffId ? itemsRef.current.find(item => item.staffId === next.staffId)?.name : undefined;
      setHint(next.staffId && known ? { staffId: next.staffId, name: known } : null);
      setRoute(next);
      setAccount(null);
      setLoading(next.view === 'list' || !referenceReady.current || Boolean(next.staffId));
      setMessage('');
      setSuccess('');
      setErrors({});
      setConfirmation(null);
      setReason('');
      setIssued(null);
      setVenuePrompt(null);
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
  useEffect(() => { itemsRef.current = items; }, [items]);
  useEffect(() => {
    let active = true;
    const known = fresh.current && fresh.current.staffId === route.staffId ? fresh.current : null;
    fresh.current = null;
    const wantList = route.view === 'list' || !referenceReady.current;
    const seq = wantList ? ++listSeq.current : 0;
    void Promise.all([
      wantList ? fetchPage(applied.current) : Promise.resolve(null),
      route.staffId ? (known ? Promise.resolve(known) : staffApi(`/accounts/${route.staffId}`)) : Promise.resolve(null),
      route.view === 'history' && route.staffId ? staffApi(`/accounts/${route.staffId}/identity-history`) : Promise.resolve(null),
    ]).then(([page, selected, versions]) => {
      if (!active) return;
      if (page) {
        referenceReady.current = true;
        setCountries(byName(page.countries));
        setShipDate(page.shipLocalDate);
        if (seq === listSeq.current) {
          setItems(page.items);
          setCursor(page.nextCursor);
          setResultNote(describe(page, applied.current));
        }
      }
      setAccount(selected);
      setLoadedAt(Date.now());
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

  function navigate(next: View, staffId = account?.staffId, replace = false, known: Account | null = null) {
    const hash = next === 'list' ? '#/accounts' : next === 'create' ? '#/accounts/new'
      : `#/accounts/${staffId}${next === 'edit' ? '/edit' : next === 'history' ? '/history' : ''}`;
    if (hash !== window.location.hash) window.history[replace ? 'replaceState' : 'pushState'](null, '', hash);
    const target = next === 'list' || next === 'create' ? undefined : staffId;
    const knownName = known?.name ?? (account && account.staffId === target ? account.name : items.find(item => item.staffId === target)?.name);
    setHint(target && knownName ? { staffId: target, name: knownName } : null);
    fresh.current = known;
    setAccount(known);
    setRoute({ view: next, staffId: target });
    setReload(value => value + 1);
    setLoading(next === 'list' || !referenceReady.current || (Boolean(target) && !known));
    setMessage('');
    setSuccess('');
    setErrors({});
    setConfirmation(null);
    setReason('');
    setIssued(null);
    setVenuePrompt(null);
    setDuplicate(false);
    setVerified(false);
    setJustification('');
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
        identity, ...(view === 'create' ? {} : { expectedRevision: account!.revision }),
        ...(duplicate ? { identityVerified: verified, duplicateJustification: justification } : {}),
      });
      const created = view === 'create';
      identityDrafts.current.delete(created ? 'create' : route.staffId ?? '');
      if (window.location.hash !== submittedHash) return;
      const savedAccount: Account = await staffApi(`/accounts/${result.staffId}`);
      // The administrator may have left the page while the account loaded. Do not pull them back.
      if (window.location.hash !== submittedHash) return;
      if (created) {
        // The account exists now. A venue access failure does not undo it (Decision 12).
        const chosen = canManageAssignments ? createVenues : {};
        const venueResult = await saveCreatedVenueAccess(result.staffId, chosen);
        const finalAccount: Account = venueResult.saved ? await staffApi(`/accounts/${result.staffId}`).catch(() => savedAccount) : savedAccount;
        if (window.location.hash !== submittedHash) return;
        setCreateVenues({});
        navigate('detail', result.staffId, true, finalAccount);
        const count = venueCount(chosen);
        showIssued(result, identity.fullName, `Account ${result.staffId} created.${venueResult.saved
          ? ` Venue access set at ${count} ${count === 1 ? 'venue' : 'venues'}.` : ''}`);
        if (canManageAssignments && !venueResult.saved) setVenuePrompt({ staffId: result.staffId, error: venueResult.error, kept: chosen });
      } else navigate('detail', result.staffId, true, savedAccount);
      if (!created) setSuccess(result.revision === account!.revision ? 'No identity changes to save.' : 'Identity details saved. The previous version remains in identity history.');
      mutation.current = null;
    } catch (error) { fail(error); }
    finally { setPending(false); }
  }
  /** Sends the roles chosen at creation in one bulk save. Returns whether roles were saved, and an error if the save failed. */
  async function saveCreatedVenueAccess(staffId: string, chosen: Draft) {
    const assignments = assignmentsOf(chosen);
    if (assignments.length === 0) return { saved: false, error: '' };
    try {
      await staffApi(`/accounts/${staffId}/assignments`, 'PUT', { expectedAssignmentRevision: 0, assignments, mutationId: crypto.randomUUID() });
      return { saved: true, error: '' };
    } catch (error) {
      if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
      const reason = error instanceof Error ? error.message : 'The service is unavailable.';
      return { saved: false, error: `Venue access was not saved. ${reason} Your choices are kept where they are still valid.` };
    }
  }
  async function statusOrRecovery() {
    if (pending || !account || !confirmation) return;
    const invalid: FieldErrors = {};
    if (confirmation === 'reactivate' && !reviewed) invalid.accessReviewed = 'Confirm that you reviewed this account\'s access.';
    if (confirmation === 'disable') {
      if (!reason.trim()) invalid.reason = 'Enter a reason for disabling this account.';
      else if ([...reason].length > 500) invalid.reason = 'Use 500 characters or fewer.';
      else if (/\p{Cc}/u.test(reason)) invalid.reason = 'Remove line breaks and other control characters.';
    }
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
        ...(confirmation === 'recovery' ? {} : {
          state: confirmation === 'disable' ? 'DISABLED' : account.activated ? 'ACTIVE' : 'PENDING_ACTIVATION',
          ...(confirmation === 'disable' ? { reason } : { accessReviewed: reviewed }),
        }),
      });
      const action = confirmation;
      if (window.location.hash !== submittedHash) return;
      const changedAccount: Account = await staffApi(`/accounts/${account.staffId}`);
      if (window.location.hash !== submittedHash) return;
      navigate('detail', account.staffId, true, changedAccount);
      if (action === 'recovery') showIssued(result, account.name, 'All existing sessions ended.');
      else setSuccess(action === 'disable' ? 'Account disabled. All existing sessions ended.' : 'Account reactivated. The staff member must sign in again.');
      mutation.current = null;
    } catch (error) { fail(error); }
    finally { setPending(false); }
  }
  function showIssued(result: { staffId: string; temporaryPassword?: string; expiresAt: string }, name: string, prefix: string) {
    if (result.temporaryPassword) {
      setIssued({ staffId: result.staffId, name, password: result.temporaryPassword, expiresAt: result.expiresAt });
      setSuccess(prefix);
    } else {
      setSuccess(`${prefix} This change was saved, but the password cannot be shown again. Issue a new temporary password.`);
    }
  }
  function openConfirmation(action: 'disable' | 'reactivate' | 'recovery') {
    setConfirmation(action);
    setReviewed(false);
    setReason('');
    setIssued(null);
    setMessage('');
    setSuccess('');
    setErrors({});
  }
  function closeConfirmation() {
    if (pending) return;
    setConfirmation(null);
    setReviewed(false);
    setReason('');
    setMessage('');
    setErrors({});
  }
  async function readHistory(before?: string) {
    if (!account) return;
    if (!before) { navigate('history'); return; }
    if (historyBusy) return;
    setHistoryBusy(true);
    try {
      const page = await staffApi(`/accounts/${account.staffId}/identity-history${before ? `?before=${encodeURIComponent(before)}` : ''}`);
      setHistory(previous => before ? [...previous, ...page.items] : page.items);
      setHistoryCursor(page.nextCursor);
      setHistoryNote(`${page.items.length} more ${page.items.length === 1 ? 'entry' : 'entries'} loaded.`);
      const first = page.items[0];
      if (first) window.setTimeout(() => document.getElementById(`history-${first.id}`)?.focus(), 0);
    } catch (error) { fail(error); }
    finally { setHistoryBusy(false); }
  }
  function passportWarning() {
    if (identity.documentType !== 'PASSPORT' || !identity.expirationDate || !shipDate) return false;
    const [year, month, day] = shipDate.split('-').map(Number);
    const lastDay = new Date(Date.UTC(year, month + 3, 0)).getUTCDate();
    const cutoff = new Date(Date.UTC(year, month + 2, Math.min(day, lastDay))).toISOString().slice(0, 10);
    return identity.expirationDate <= cutoff;
  }
  const formFields: FieldInfo = { ...identityFields,
    accessReviewed: { id: 'access-reviewed', label: 'Access review' }, reason: { id: 'disable-reason', label: 'Reason' },
    q: { id: 'search-text', label: 'Search by name or Staff ID' } };
  const countryLabel = (code: string) => countries.find(country => country.code === code)?.name ?? code;
  const name = account?.name ?? (hint && hint.staffId === route.staffId ? hint.name : undefined);
  const heading = view === 'list' ? 'Staff accounts' : view === 'create' ? 'Create staff account'
    : view === 'edit' ? (name ? `Edit identity: ${name}` : 'Edit identity')
      : view === 'history' ? (name ? `Identity history: ${name}` : 'Identity history') : name ?? 'Account details';
  const expired = (date: string | null) => Boolean(date && shipDate && date < shipDate);
  const expiration = (date: string | null): ReactNode => date
    ? <>{formatDate(date)}{expired(date) && <> <span className="status-chip status-expired">Expired</span></>}</> : 'Does not expire';
  const identityRows = (identity: Identity): [string, ReactNode][] => [['Full name', identity.fullName], ['Date of birth', formatDate(identity.dateOfBirth)],
    ['Document type', documentLabel(identity.documentType)], ['Issuing country', countryLabel(identity.issuingCountry)],
    ['Document number', <MaskedValue value={identity.documentNumber} label="document number" />], ['Expiration date', expiration(identity.expirationDate)]];
  const changeValue = (field: string, value: string | null): ReactNode => {
    if (field === 'expirationDate') return value === null ? 'Does not expire' : expiration(value);
    if (value === null) return 'Not set';
    if (field === 'dateOfBirth') return formatDate(value);
    if (field === 'documentType') return documentLabel(value);
    if (field === 'issuingCountry') return countryLabel(value);
    if (field === 'documentNumber') return <MaskedValue value={value} label="document number" />;
    return value;
  };
  const instant = (iso: string) => <time dateTime={iso}>{formatTime(iso)}</time>;
  function cancelIdentity() {
    if (view === 'create') setCreateVenues({});
    identityDrafts.current.delete(view === 'create' ? 'create' : route.staffId ?? '');
    navigate(view === 'create' ? 'list' : 'detail');
  }

  const own = Boolean(account && currentStaffId && account.staffId === currentStaffId);
  const tracked = venueAccess && account && venueAccess.staffId === account.staffId ? venueAccess : null;
  const currentAssignments = tracked?.items ?? account?.assignments ?? [];
  const currentVenues = tracked?.venues ?? null;
  const recoveryLabel = account?.state === 'PENDING_ACTIVATION' ? 'Replace temporary password' : 'Reset password';
  const recoveryTitle = account?.state === 'PENDING_ACTIVATION' ? 'Replace temporary password?' : 'Reset password?';
  const actionLabel = confirmation === 'disable' ? 'Disable account' : confirmation === 'reactivate' ? 'Reactivate account' : recoveryLabel;
  const pendingLabel = confirmation === 'disable' ? 'Disabling account…' : confirmation === 'reactivate' ? 'Reactivating account…'
    : account?.state === 'PENDING_ACTIVATION' ? 'Replacing temporary password…' : 'Resetting password…';
  return <section aria-busy={loading || Boolean(listBusy) || (pending && !confirmation)} className={view === 'create' || view === 'edit' ? 'account-workspace form-page' : 'account-workspace'}>
    {view !== 'list' && <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/accounts">Staff accounts</a></li>
      {view === 'create' ? <li><span aria-current="page">Create staff account</span></li> : <>
        <li>{view === 'detail' ? <span aria-current="page">{name ?? route.staffId}</span> : <a href={`#/accounts/${route.staffId}`}>{name ?? route.staffId}</a>}</li>
        {view !== 'detail' && <li><span aria-current="page">{view === 'edit' ? 'Edit identity' : 'Identity history'}</span></li>}
      </>}
    </ol></nav>}
    <div className="section-heading">
      <div className="task-heading"><h1 ref={title} tabIndex={-1}>{heading}</h1></div>
      {view === 'list' && <button className="compact" disabled={pending} onClick={() => { navigate('create'); }}>Create account</button>}
    </div>
    {!confirmation && <FormFeedback message={message} status={success || undefined} errors={errors} fields={formFields} summaryRef={feedback} />}
    <p role="status" className="sr-only">{pending && !confirmation ? 'Saving…' : ''}</p>
    {loading && <p role="status" className="sr-only">Loading staff records…</p>}
    {loading && view !== 'list' && <div className="skeleton" aria-hidden="true"><span /><span /><span /><span /><span /></div>}
    {view === 'list' && <>
      <section className="account-list-card" aria-label="Staff account list">
      <div className="list-toolbar">
      <form className="account-search" role="search" aria-label="Find staff accounts" noValidate onSubmit={submitSearch}>
        <div className="search-field"><label htmlFor="search-text">Search by name or Staff ID</label>
          <input id="search-text" type="search" autoComplete="off" {...fieldAttributes('q', 'search-text', errors)} value={draft.q}
            onChange={event => setDraft({ ...draft, q: event.target.value })} /><FieldError field="q" id="search-text" errors={errors} /></div>
        <div className="search-status"><label htmlFor="status-filter">Status</label>
          <select id="status-filter" value={draft.state} onChange={event => setDraft({ ...draft, state: event.target.value })}>
            <option value="">All statuses</option><option value="PENDING_ACTIVATION">Pending activation</option><option value="ACTIVE">Active</option>
            <option value="DISABLED">Disabled</option><option value="ARCHIVED">Archived</option></select></div>
        <div className="action-row search-actions">
          <button type="submit" className="compact">Search</button>
          {(isFiltered(draft) || searched) && <button type="button" className="secondary compact" onClick={clearSearch}>Clear</button>}</div>
      </form>
      <p role="status" className="result-caption">{busyShown || resultNote}</p>
      </div>
      {items.length === 0 ? loading || listBusy ? <div className="skeleton list-skeleton" aria-hidden="true"><span /><span /><span /></div> : !searched && <p className="list-empty">No staff accounts to display. Create an account to begin.</p> : <div className={`table-scroll${busyShown ? ' is-busy' : ''}`} aria-busy={busyShown ? true : undefined}>
        <table role="table" className="account-table"><caption className="sr-only">Staff accounts</caption>
          <thead role="rowgroup"><tr role="row"><th role="columnheader" scope="col">Staff ID</th><th role="columnheader" scope="col">Name</th><th role="columnheader" scope="col">Last sign-in</th><th role="columnheader" scope="col" className="status-column">Status</th></tr></thead>
          <tbody role="rowgroup">{items.map(item => <tr role="row" key={item.staffId}>
            <th role="rowheader" scope="row"><a className="row-link" href={`#/accounts/${item.staffId}`}>{item.staffId}</a></th>
            <td role="cell"><span className="name-text">{item.name}</span><AttentionMark reasons={item.attention ?? []} /></td>
            <td role="cell"><span className="card-label">Last sign-in: </span>{item.lastSignInAt ? <time dateTime={item.lastSignInAt}>{formatTime(item.lastSignInAt)}</time> : 'Never signed in'}</td>
            <td role="cell"><StatusChip state={item.state} /></td></tr>)}</tbody></table>
      </div>}
      </section>
      {cursor && <button className="secondary compact" disabled={Boolean(listBusy)} onClick={() => { setListBusy('Loading more…'); void list(cursor); }}><BusyLabel busy={listBusy === 'Loading more…'} idle="Load more accounts" working="Loading more…" /></button>}
      {message && <button className="secondary compact" disabled={Boolean(listBusy)} onClick={() => { setListBusy('Refreshing…'); void list(); }}>Refresh accounts</button>}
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
        {passportWarning() && identity.expirationDate && <p className="notice" role="status">{expired(identity.expirationDate)
          ? `This passport expired on ${formatDate(identity.expirationDate)}.` : `This passport expires on ${formatDate(identity.expirationDate)}, within three months.`} You can still save this account.</p>}
      </fieldset>
      {view === 'create' && <fieldset disabled={pending}><legend>Initial access</legend>
        <p>The system generates a temporary password when you create the account. It is shown one time and expires after 24 hours. The account stays pending until the staff member sets a permanent password.</p>
        {canManageAssignments && <CreateVenueAccess draft={createVenues} disabled={pending} onDraft={setCreateVenues} onAuthenticationRequired={onAuthenticationRequired} />}
      </fieldset>}
      {duplicate && <fieldset disabled={pending}><legend>Possible duplicate</legend>
        <p>The name and date of birth match an existing identity. Verify that this is a different person before proceeding.</p>
        <label className="check-label"><input id="identity-verified" {...fieldAttributes('identityVerified', 'identity-verified', errors)} type="checkbox" required checked={verified} onChange={event => setVerified(event.target.checked)} />I verified this is a different person.</label><FieldError field="identityVerified" id="identity-verified" errors={errors} />
        <label htmlFor="duplicate-reason">Verification justification</label><textarea id="duplicate-reason" {...fieldAttributes('duplicateJustification', 'duplicate-reason', errors)} required maxLength={1000} value={justification} onChange={event => setJustification(event.target.value)} /><FieldError field="duplicateJustification" id="duplicate-reason" errors={errors} />
      </fieldset>}
      <div className="action-row form-actions">
        <button className="compact" disabled={pending}><BusyLabel busy={pending} idle={view === 'create' ? 'Create account' : 'Save identity'} working="Saving…" /></button>
        <button type="button" className="secondary compact" disabled={pending} onClick={cancelIdentity}>Cancel</button>
      </div>
    </form>}
    {view === 'detail' && !loading && account && <>
      {issued && issued.staffId === account.staffId && <IssuedPassword issued={issued} onClose={() => setIssued(null)} />}
      {venuePrompt && venuePrompt.staffId === account.staffId && <>
        {venuePrompt.error && <div className="error-summary" role="alert"><p>{venuePrompt.error}</p></div>}
        <section className="next-step" aria-labelledby="next-step-title"><p><strong id="next-step-title">Next: set venue access</strong>
          <span>{venuePrompt.error ? 'Check the roles and save again.' : 'This staff member has no venue roles yet.'}</span></p>
          <button type="button" className="secondary compact" disabled={pending || venueAccess?.staffId !== account.staffId}
            onClick={() => venueAccessRef.current?.edit(venuePrompt.kept)}>Set venue access</button></section>
      </>}
      <div className="account-meta"><strong>{account.staffId}</strong><StatusChip state={account.state} /></div>
      {account.identity ? <dl className="identity-details">{identityRows(account.identity).map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value}</dd></div>)}</dl>
        : <p>Identity details are missing. Use Edit identity to add them.</p>}
      <div className="action-row"><button className="secondary compact" disabled={pending} onClick={() => { navigate('edit'); }}>Edit identity</button>
        <button className="secondary compact" disabled={loading || pending} onClick={() => void readHistory()}>View identity history</button></div>
      <section className="account-activity" aria-labelledby="account-activity-title"><h2 id="account-activity-title">Sign-in and activity</h2>
        <dl className="identity-details">
          <div><dt>Sign-in status</dt><dd>{signInLabel(account)}</dd></div>
          <div><dt>Current session</dt><dd>{account.signedInNow ? 'Signed in now' : 'Not signed in now'}</dd></div>
          {account.temporaryPasswordExpiresAt && <div><dt>Temporary password</dt><dd>{account.signInStatus === 'TEMPORARY_PASSWORD_EXPIRED'
            || (account.signInStatus === 'BLOCKED' && new Date(account.temporaryPasswordExpiresAt).getTime() <= loadedAt)
            ? 'Expired ' : 'Expires '}{instant(account.temporaryPasswordExpiresAt)}</dd></div>}
          <div><dt>Created</dt><dd>{account.createdAt ? instant(account.createdAt) : 'Not recorded'}</dd></div>
          <div><dt>Created by</dt><dd>{account.createdBy ?? 'Not recorded'}</dd></div>
          <div><dt>Last sign-in</dt><dd>{account.lastSignInAt ? instant(account.lastSignInAt) : 'Never signed in'}</dd></div>
          <div><dt>Last status change</dt><dd>{account.lastStatusChange ? <>
            {account.lastStatusChange.toState === 'DISABLED' ? 'Disabled' : 'Reactivated'} {instant(account.lastStatusChange.changedAt)} by {account.lastStatusChange.changedBy ?? 'Operator CLI'}
            {account.lastStatusChange.reason && <span className="status-reason">Reason: {account.lastStatusChange.reason}</span>}</> : 'No status change recorded'}</dd></div>
        </dl></section>
      <section className="access-review"><h2>Administrative permissions</h2>
        {account.administrativePermissions?.length ? <ul className="permission-list" aria-label="Administrative permissions">
          {account.administrativePermissions.map(permission => <li className="permission-chip" key={permission}>{permissionLabel(permission)}</li>)}
        </ul> : <p className="empty-note">No administrative permissions</p>}</section>
      {canManageAssignments ? <VenueAccess ref={venueAccessRef} key={account.staffId} staffId={account.staffId} name={account.name} state={account.state}
        onAuthenticationRequired={onAuthenticationRequired} canOpenRoles={canOpenRoles} onChange={trackVenueAccess} onSaved={staffId => { setVenuePrompt(null); void refreshAccount(staffId); }} />
        : <section className="venue-access" aria-labelledby="venue-access-title"><h2 id="venue-access-title">Venue access</h2>
          {currentAssignments.length ? <AssignmentTable items={currentAssignments} venues={null} canOpenRoles={canOpenRoles} /> : <p className="empty-note">No venue roles.</p>}
          <p className="hint">You need permission to manage venue assignments to change this access.</p></section>}
      <section className="account-actions"><h2>Account controls</h2>
        {own ? <p className="empty-note">You cannot disable or reset your own account.</p>
          : account.administrativePermissions?.length ? <p className="empty-note">This account holds administrative permissions. Use the operator CLI to disable, reactivate, or reset its password.</p>
            : <div className="action-row"><button className={account.state === 'DISABLED' ? 'secondary compact' : 'danger compact'} disabled={pending} onClick={() => openConfirmation(account.state === 'DISABLED' ? 'reactivate' : 'disable')}>{account.state === 'DISABLED' ? 'Reactivate account' : 'Disable account'}</button>
              {account.state !== 'DISABLED' && <button className="secondary compact" disabled={pending} onClick={() => openConfirmation('recovery')}>{recoveryLabel}</button>}</div>}
        {confirmation && !own && !account.administrativePermissions?.length && <AccountActionDialog title={confirmation === 'disable' ? 'Disable account?' : confirmation === 'reactivate' ? 'Reactivate account?' : recoveryTitle} pending={pending} onDismiss={closeConfirmation}>
          <p className="dialog-account"><strong>{account.name}</strong><span>{account.staffId}</span></p>
          <p id="account-action-description">{confirmation === 'reactivate'
            ? 'Permissions don\'t change. Review them below, then reactivate.'
            : confirmation === 'disable' ? `${account.name} will be signed out everywhere and can't sign in. You can reactivate the account later.`
              : account.state === 'PENDING_ACTIVATION'
                ? 'Replace a lost or expired onboarding password. The system generates a new temporary password and shows it one time. The previous temporary password will stop working and all existing sessions will end. The account remains pending activation until the staff member sets a permanent password.'
                : 'The system generates a new temporary password and shows it one time. This replaces the current password and ends all existing sessions. The staff member must use the temporary password and set a permanent password at next sign-in.'}</p>
          <FormFeedback message={message} status={pending ? pendingLabel : undefined} errors={errors} fields={formFields} summaryRef={dialogFeedback} />
          <form noValidate onSubmit={event => { event.preventDefault(); void statusOrRecovery(); }}>
            <fieldset disabled={pending}>
              {confirmation === 'disable' && <>
                <label htmlFor="disable-reason">Reason</label>
                <input id="disable-reason" {...fieldAttributes('reason', 'disable-reason', errors)} type="text" required autoComplete="off" maxLength={500} value={reason} onChange={event => {
                  setReason(event.target.value);
                  setErrors(previous => { const next = { ...previous }; delete next.reason; return next; });
                  setMessage('');
                }} />
                <p className="hint" id="disable-reason-hint">Do not enter personal or medical details. {[...reason].length} of 500 characters.</p>
                <FieldError field="reason" id="disable-reason" errors={errors} />
              </>}
              {confirmation === 'reactivate' && <>
                <h3>Current access</h3>
                {account.administrativePermissions?.length ? <ul className="permission-list" aria-label="Administrative permissions">
                  {account.administrativePermissions.map(permission => <li className="permission-chip" key={permission}>{permissionLabel(permission)}</li>)}
                </ul> : <p className="empty-note">No administrative permissions</p>}
                {currentAssignments.length ? <AssignmentTable items={currentAssignments} venues={currentVenues} />
                  : <p className="empty-note">No venue roles.</p>}
                <label className="check-label"><input id="access-reviewed" data-initial-focus {...fieldAttributes('accessReviewed', 'access-reviewed', errors)} type="checkbox" required checked={reviewed} onChange={event => {
                  setReviewed(event.target.checked);
                  setErrors(previous => { const next = { ...previous }; delete next.accessReviewed; return next; });
                  setMessage('');
                }} />I reviewed this account's access.</label>
                <FieldError field="accessReviewed" id="access-reviewed" errors={errors} />
              </>}
            </fieldset>
            <div className="action-row dialog-actions">
              <button type="button" className="secondary compact" data-initial-focus={confirmation === 'disable' || confirmation === 'recovery' ? '' : undefined} disabled={pending} onClick={closeConfirmation}>Cancel</button>
              <button className={confirmation === 'disable' ? 'danger compact' : 'compact'} disabled={pending}>{pending ? pendingLabel : actionLabel}</button>
            </div>
          </form>
        </AccountActionDialog>}
      </section>
    </>}
    {view === 'history' && !loading && account && <><p><strong>{account.staffId}</strong></p>
      {history.length === 0 && !loading && <p>History is not available.</p>}
      {history.length > 0 && <ol className="timeline">{history.map(version => <li key={version.id}><section className="history-version" id={`history-${version.id}`} tabIndex={-1}><h2>{version.version === 1 ? 'Account created' : 'Identity changed'}</h2>
        <dl className="history-meta"><div><dt>Version</dt><dd>{version.version}</dd></div><div><dt>Changed by</dt><dd>{version.changedBy}</dd></div>
          <div><dt>Recorded at</dt><dd>{instant(version.changedAt)}</dd></div></dl>
        <dl className="identity-details">{version.changes.map(change => <div key={change.field}><dt>{fieldLabel(change.field)}</dt>
          <dd>{version.version === 1 ? changeValue(change.field, change.after) : <><span className="sr-only">Changed from </span>{changeValue(change.field, change.before)}
            <span aria-hidden="true"> → </span><span className="sr-only"> to </span>{changeValue(change.field, change.after)}</>}</dd></div>)}
          {version.identity.duplicateJustification && <div><dt>Verification justification</dt><dd>{version.identity.duplicateJustification}</dd></div>}</dl></section></li>)}</ol>}
      {historyCursor && <button className="secondary compact" disabled={historyBusy} onClick={() => void readHistory(historyCursor)}><BusyLabel busy={historyBusy} idle="Load more history" working="Loading more…" /></button>}
      <p role="status" className="sr-only">{historyNote}</p>
    </>}
  </section>;
}
