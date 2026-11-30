import { useCallback, useEffect, useRef, useState } from 'react';
import { staffApi, StaffApiError } from '../../shared/staffApi';
import { FieldError, FormFeedback, fieldAttributes } from '../../shared/FormValidation';
import type { FieldErrors, FieldInfo } from '../../shared/FormValidation';
import { AccountActionDialog } from '../../shared/AccountActionDialog';
import { LoadError } from '../../shared/LoadError';
import { StatusChip } from '../../shared/StatusChip';
import { inCatalogOrder, permissionCatalog, roleGroupLabel, roleNameError, roleTypeLabel, usage, usageSentence,
  venueName, venuePermissionLabel, venueTypeLabel, venueTypes } from './venueModel';
import type { AssignedStaff, Role, RolePreview, VenueNames, VenueType } from './venueModel';

type Route = { view: 'list' } | { view: 'create' } | { view: 'edit'; roleId: string };
function readRoute(): Route {
  if (window.location.hash === '#/roles/new') return { view: 'create' };
  const match = window.location.hash.match(/^#\/roles\/([0-9a-f-]{36})$/i);
  return match ? { view: 'edit', roleId: match[1].toLowerCase() } : { view: 'list' };
}
const fields: FieldInfo = { name: { id: 'role-name', label: 'Role name' }, permissions: { id: 'role-permissions', label: 'Permissions' } };
type Draft = { venueType: VenueType; name: string; permissions: string[] };
const emptyDraft: Draft = { venueType: 'RESTAURANT', name: '', permissions: [] };

function draftErrors(draft: Draft): FieldErrors {
  const errors: FieldErrors = {};
  const name = roleNameError(draft.name);
  if (name) errors.name = name;
  if (draft.permissions.length === 0) errors.permissions = 'This role has no permissions. Select one or more.';
  return errors;
}

/** Venue names need staff.assignments.manage. Without it, the preview still shows venue types. */
async function loadVenueNames(): Promise<VenueNames | null> {
  try {
    const [restaurants, venues] = await Promise.all([staffApi('/dining/restaurants'), staffApi('/activity/venues')]);
    return { RESTAURANT: restaurants.items, ACTIVITY_VENUE: venues.items };
  } catch { return null; }
}

/** Venues of one assigned staff member in name order. Without names: venue type, then ID (F-08 Decision 13). */
function venuesInOrder(venues: VenueNames | null, items: AssignedStaff['venues']) {
  return items.map(venue => ({ ...venue, name: venueName(venues, venue.venueType, venue.venueId) }))
    .sort((a, b) => venues ? a.name.localeCompare(b.name) : a.venueType.localeCompare(b.venueType) || a.venueId.localeCompare(b.venueId));
}

export function Roles({ onAuthenticationRequired, canOpenAccounts }: { onAuthenticationRequired: () => void; canOpenAccounts: boolean }) {
  const [route, setRoute] = useState<Route>(readRoute);
  const [roles, setRoles] = useState<Role[]>([]);
  const [loading, setLoading] = useState(true);
  const [reload, setReload] = useState(0);
  const [draft, setDraft] = useState<Draft>(emptyDraft);
  const [errors, setErrors] = useState<FieldErrors>({});
  const [message, setMessage] = useState('');
  const [success, setSuccess] = useState('');
  const [pending, setPending] = useState(false);
  const [dialog, setDialog] = useState<'preview' | 'delete' | null>(null);
  const [preview, setPreview] = useState<RolePreview | null>(null);
  const [venues, setVenues] = useState<VenueNames | null>(null);
  const [assignedResult, setAssignedResult] = useState<{ key: string; state: 'failed' | 'ready'; items: AssignedStaff[] } | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const feedback = useRef<HTMLDivElement>(null);
  const dialogFeedback = useRef<HTMLDivElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  const role = route.view === 'edit' ? roles.find(item => item.id === route.roleId) ?? null : null;

  const focusFeedback = useCallback(() => {
    window.setTimeout(() => (dialogFeedback.current ?? feedback.current)?.focus(), 0);
  }, []);
  const fail = useCallback((error: unknown) => {
    if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
    const next: FieldErrors = {};
    if (error instanceof StaffApiError) {
      if (error.code === 'ROLE_NAME_TAKEN') next.name = 'Another role of this venue type has this name. Choose a different name.';
      if (error.fields.includes('name') && !next.name) next.name = 'Enter a role name of 60 characters or fewer, without line breaks.';
      if (error.fields.includes('permissions')) next.permissions = 'Select permissions of this venue type only.';
    }
    setErrors(next);
    setMessage(error instanceof Error ? error.message : 'The service is unavailable. Try again later.');
    focusFeedback();
  }, [onAuthenticationRequired, focusFeedback]);

  useEffect(() => {
    const follow = () => {
      setLoading(true);
      setRoute(readRoute());
      setMessage('');
      setSuccess('');
      setErrors({});
      setDialog(null);
    };
    window.addEventListener('hashchange', follow);
    window.addEventListener('popstate', follow);
    return () => { window.removeEventListener('hashchange', follow); window.removeEventListener('popstate', follow); };
  }, []);

  // Loading starts where a reload is requested, not in the effect body.
  const refresh = useCallback(() => {
    setLoading(true);
    setReload(value => value + 1);
  }, []);

  useEffect(() => {
    let active = true;
    staffApi('/roles').then(result => {
      if (!active) return;
      const items: Role[] = result.items;
      setRoles(items);
      const selected = route.view === 'edit' ? items.find(item => item.id === route.roleId) : undefined;
      setDraft(selected ? { venueType: selected.venueType, name: selected.name, permissions: inCatalogOrder(selected.venueType, selected.permissions) } : emptyDraft);
      window.setTimeout(() => title.current?.focus(), 0);
    }).catch(error => { if (active) fail(error); }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [route, reload, fail]);

  // The assigned staff load on their own request, so the form works while they load or when they fail (F-08 Decision 13).
  // A result belongs to one role and one reload. Until the matching result arrives, the card shows that it is loading.
  const roleId = route.view === 'edit' ? route.roleId : null;
  const assignedKey = `${roleId}:${reload}`;
  const assigned = assignedResult?.key === assignedKey ? assignedResult : { state: 'loading' as const, items: [] as AssignedStaff[] };
  useEffect(() => {
    if (!roleId) return;
    let active = true;
    Promise.all([staffApi(`/roles/${roleId}/assignments`), loadVenueNames()]).then(([result, names]) => {
      if (!active) return;
      setVenues(names);
      setAssignedResult({ key: assignedKey, state: 'ready', items: result.items });
    }).catch(error => {
      if (!active) return;
      if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
      setAssignedResult({ key: assignedKey, state: 'failed', items: [] });
    });
    return () => { active = false; };
  }, [roleId, assignedKey, onAuthenticationRequired]);

  function go(next: Route, notice = '') {
    const hash = next.view === 'list' ? '#/roles' : next.view === 'create' ? '#/roles/new' : `#/roles/${next.roleId}`;
    if (hash !== window.location.hash) window.history.pushState(null, '', hash);
    setRoute(next);
    refresh();
    setMessage('');
    setSuccess(notice);
    setErrors({});
    setDialog(null);
    mutation.current = null;
  }
  async function mutate(path: string, method: string, body: Record<string, unknown>) {
    const serialized = JSON.stringify({ path, method, body });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    return staffApi(path, method, { ...body, mutationId: mutation.current.id });
  }
  function validate() {
    const invalid = draftErrors(draft);
    setErrors(invalid);
    if (Object.keys(invalid).length) {
      setMessage('Check the highlighted fields.');
      focusFeedback();
      return false;
    }
    return true;
  }
  const body = () => ({ name: draft.name.trim(), permissions: inCatalogOrder(draft.venueType, draft.permissions) });

  async function create() {
    if (pending || !validate()) return;
    setPending(true);
    setMessage('');
    try {
      const created: Role = await mutate('/roles', 'POST', { venueType: draft.venueType, ...body() });
      go({ view: 'list' }, `Role "${created.name}" created.`);
    } catch (error) { fail(error); }
    finally { setPending(false); }
  }
  async function review() {
    if (pending || !role || !validate()) return;
    setPending(true);
    setMessage('');
    try {
      const [result, names] = await Promise.all([staffApi(`/roles/${role.id}/preview`, 'POST', body()), venues ? Promise.resolve(venues) : loadVenueNames()]);
      setVenues(names);
      setPreview(result);
      setDialog('preview');
    } catch (error) { fail(error); }
    finally { setPending(false); }
  }
  async function confirmChange() {
    if (pending || !role || !preview) return;
    setPending(true);
    setMessage('');
    try {
      const saved: Role = await mutate(`/roles/${role.id}`, 'PUT', { ...body(), expectedRevision: preview.revision, impactToken: preview.impactToken, confirmed: true });
      go({ view: 'list' }, `Role "${saved.name}" changed. The change applies now.`);
    } catch (error) {
      if (error instanceof StaffApiError && error.code === 'PREVIEW_STALE') {
        // Show the new effect. The administrator confirms again.
        try {
          setPreview(await staffApi(`/roles/${role.id}/preview`, 'POST', body()));
          mutation.current = null;
          setMessage('This role or its assignments changed after you opened the review. Check the updated review, then confirm again.');
          focusFeedback();
        } catch (retry) { fail(retry); }
      } else if (error instanceof StaffApiError && error.code === 'REVISION_CONFLICT') {
        setDialog(null);
        refresh();
        fail(error);
      } else fail(error);
    } finally { setPending(false); }
  }
  async function remove() {
    if (pending || !role) return;
    setPending(true);
    setMessage('');
    try {
      await mutate(`/roles/${role.id}/delete`, 'POST', { expectedRevision: role.revision, confirmed: true });
      go({ view: 'list' }, `Role "${role.name}" deleted.`);
    } catch (error) {
      if (error instanceof StaffApiError && (error.code === 'ROLE_IN_USE' || error.code === 'REVISION_CONFLICT')) {
        setDialog(null);
        refresh();
      }
      fail(error);
    } finally { setPending(false); }
  }
  function closeDialog() {
    if (pending) return;
    setDialog(null);
    setMessage('');
    mutation.current = null;
  }
  function togglePermission(id: string, checked: boolean) {
    setDraft(previous => ({ ...previous, permissions: checked ? [...previous.permissions, id] : previous.permissions.filter(item => item !== id) }));
    setErrors(previous => { const next = { ...previous }; delete next.permissions; return next; });
  }

  const heading = route.view === 'list' ? 'Roles' : route.view === 'create' ? 'Create role' : role?.name ?? 'Role';
  const missing = route.view === 'edit' && !loading && !role;
  const affectedVenues = new Set(preview?.affected.flatMap(person => person.venues.map(venue => `${venue.venueType}:${venue.venueId}`)) ?? []).size;
  const changed = Boolean(role && (draft.name.trim() !== role.name
    || inCatalogOrder(role.venueType, draft.permissions).join() !== inCatalogOrder(role.venueType, role.permissions).join()));

  return <section aria-busy={loading || pending} className={route.view === 'list' ? 'account-workspace' : 'account-workspace form-page'}>
    {route.view !== 'list' && <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/roles">Roles</a></li><li><span aria-current="page">{heading}</span></li>
    </ol></nav>}
    <div className="section-heading">
      {role ? <div><h1 ref={title} tabIndex={-1}>{heading}</h1><p className="venue-sub">{roleTypeLabel(role.venueType)}</p></div>
        : <div className="task-heading"><h1 ref={title} tabIndex={-1}>{heading}</h1></div>}
      {route.view === 'list' && <button className="compact" onClick={() => go({ view: 'create' })}>Create role</button>}
    </div>
    {route.view === 'list' && <p className="hint page-intro">Shared roles define what staff can do at a venue. A change applies at once to every assigned staff member.</p>}
    {!dialog && <FormFeedback message={message} status={success || undefined} errors={errors} fields={fields} summaryRef={feedback} />}
    {loading && <p role="status" className="sr-only">Loading roles…</p>}
    {loading && route.view !== 'list' && <div className="skeleton" aria-hidden="true"><span /><span /><span /><span /></div>}

    {route.view === 'list' && !loading && venueTypes.map(type => {
      const group = roles.filter(item => item.venueType === type);
      return <section className="role-group" key={type} aria-labelledby={`role-group-${type}`}>
        <div className="role-group-head"><h2 id={`role-group-${type}`}>{roleGroupLabel(type)}</h2>
          <p>{group.length} {group.length === 1 ? 'role' : 'roles'}</p></div>
        {group.length === 0 ? <p className="list-empty">No {roleGroupLabel(type).toLowerCase()} yet.</p>
          : <div className="table-scroll"><table className="role-table">
            <thead><tr><th scope="col">Role</th><th scope="col">Permissions</th><th scope="col">Assigned</th><th scope="col"><span className="sr-only">Open</span></th></tr></thead>
            <tbody>{group.map(item => <tr key={item.id}>
              <th scope="row"><a className="row-link" href={`#/roles/${item.id}`}>{item.name}</a></th>
              <td><ul className="chip-row" aria-label={`Permissions of ${item.name}`}>
                {inCatalogOrder(item.venueType, item.permissions).map(id => <li className="permission-chip" key={id}>{venuePermissionLabel(id)}</li>)}</ul></td>
              <td className={item.assignedStaffCount === 0 ? 'unassigned' : undefined}>{usage(item)}</td>
              <td aria-hidden="true" className="row-chevron">›</td>
            </tr>)}</tbody>
          </table></div>}
      </section>;
    })}

    {missing && <p>This role does not exist. It may have been deleted. <a href="#/roles">Return to roles</a>.</p>}

    {(route.view === 'create' || (route.view === 'edit' && role)) && !loading && <>
      <form className="role-form" noValidate onSubmit={event => { event.preventDefault(); void (route.view === 'create' ? create() : review()); }}>
        {route.view === 'create' ? <fieldset disabled={pending}><legend>Venue type</legend>
          <p className="hint fieldset-hint">You cannot change the venue type after you create the role.</p>
          <div className="radio-row">{venueTypes.map(type => <label className="radio-card" key={type}>
            <input type="radio" name="venue-type" value={type} checked={draft.venueType === type}
              onChange={() => setDraft({ ...draft, venueType: type, permissions: [] })} />
            <span>{venueTypeLabel(type)}<small>{type === 'RESTAURANT' ? 'Dining rooms and restaurants' : 'Theaters, pools, and other venues'}</small></span>
          </label>)}</div>
        </fieldset> : null}
        <fieldset disabled={pending}><legend className={route.view === 'edit' ? 'sr-only' : undefined}>Role details</legend>
          <label htmlFor="role-name">Role name</label>
          <input id="role-name" {...fieldAttributes('name', 'role-name', errors, 'role-name-hint')} required autoComplete="off" value={draft.name}
            onChange={event => {
              setDraft({ ...draft, name: event.target.value });
              setErrors(previous => { const next = { ...previous }; delete next.name; return next; });
            }} />
          <p className="hint" id="role-name-hint">Up to 60 characters. Each name must be different from the other roles of this venue type.</p>
          <FieldError field="name" id="role-name" errors={errors} />
        </fieldset>
        <fieldset disabled={pending} id="role-permissions" tabIndex={-1} aria-describedby={errors.permissions ? 'role-permissions-error' : undefined}>
          <legend>Permissions</legend>
          <p className="hint fieldset-hint">Select at least one permission.</p>
          <ul className="perm-list">{permissionCatalog[draft.venueType].map(permission => <li key={permission.id}>
            <label className="perm-option"><input type="checkbox" checked={draft.permissions.includes(permission.id)}
              onChange={event => togglePermission(permission.id, event.target.checked)} />
              <span>{permission.label}<small>{permission.description}</small></span></label>
          </li>)}</ul>
          <FieldError field="permissions" id="role-permissions" errors={errors} />
        </fieldset>
        <div className="action-row form-actions">
          <button className="compact" disabled={pending || (route.view === 'edit' && !changed)}>
            {route.view === 'create' ? (pending ? 'Creating role…' : 'Create role') : (pending ? 'Preparing review…' : 'Review change')}</button>
          <button type="button" className="secondary compact" disabled={pending} onClick={() => go({ view: 'list' })}>Cancel</button>
        </div>
      </form>

      {role && <section className="assigned-staff" aria-labelledby="assigned-staff-title" aria-busy={assigned.state === 'loading'}>
        <div className="assigned-head"><h2 id="assigned-staff-title">Assigned staff</h2>
          {role.assignedStaffCount > 0 && <p>{usageSentence(role)}</p>}</div>
        {assigned.state === 'loading' ? <><p role="status" className="sr-only">Loading assigned staff…</p>
          <div className="assigned-skeleton" aria-hidden="true"><span /><span /><span /></div></>
          : assigned.state === 'failed' ? <LoadError>Assigned staff could not load. Try again later.</LoadError>
          : assigned.items.length === 0 ? <p className="empty-note">No staff have this role.</p>
          : <div className="table-scroll"><table className={canOpenAccounts ? 'assigned-table linked' : 'assigned-table'} aria-labelledby="assigned-staff-title">
            <thead><tr><th scope="col">Staff</th><th scope="col">Staff ID</th><th scope="col">Venues with this role</th><th scope="col">Status</th>
              {canOpenAccounts && <th scope="col"><span className="sr-only">Open</span></th>}</tr></thead>
            <tbody>{assigned.items.map(person => <tr key={person.staffId}>
              <th scope="row">{canOpenAccounts ? <a className="row-link" href={`#/accounts/${person.staffId}`}>{person.name}</a> : person.name}</th>
              <td className="staff-id">{person.staffId}</td>
              <td className="venues"><ul className="venue-list">{venuesInOrder(venues, person.venues).map(venue =>
                <li key={`${venue.venueType}:${venue.venueId}`}>{venue.name}</li>)}</ul></td>
              <td className="status-column"><StatusChip state={person.accountState} /></td>
              {canOpenAccounts && <td className="row-chevron" aria-hidden="true">›</td>}
            </tr>)}</tbody>
          </table></div>}
      </section>}

      {role && <section className="delete-zone" aria-labelledby="delete-role-title"><h2 id="delete-role-title">Delete role</h2>
        <p className="muted">{role.assignedStaffCount === 0 ? 'This role is not assigned. You can delete it. Its history and audit records stay.'
          : `You cannot delete this role. It is assigned to ${usageSentence(role)}. Remove these assignments first.`}</p>
        <button type="button" className="danger compact" disabled={pending || role.assignedStaffCount > 0} onClick={() => { setMessage(''); setDialog('delete'); }}>Delete role</button>
      </section>}
    </>}

    {dialog === 'preview' && role && preview && <AccountActionDialog title="Review role change" pending={pending} onDismiss={closeDialog} wide>
      <FormFeedback message={message} errors={{}} fields={fields} summaryRef={dialogFeedback} />
      <p className="dialog-account"><strong>{draft.name.trim()}</strong><span>{roleTypeLabel(role.venueType)}</span></p>
      <p id="account-action-description">{preview.affected.length === 0 ? 'No staff have this role.' : 'This change applies at once to every staff member below. They do not need to sign in again.'}</p>
      <div className="diff-grid">
        <div className="diff-col"><h3>Added permissions</h3>{preview.addedPermissions.length === 0 ? <p className="diff-none">None</p>
          : <ul>{inCatalogOrder(role.venueType, preview.addedPermissions).map(id => <li className="diff-add" key={id}><span aria-hidden="true">+</span>{venuePermissionLabel(id)}</li>)}</ul>}</div>
        <div className="diff-col"><h3>Removed permissions</h3>{preview.removedPermissions.length === 0 ? <p className="diff-none">None</p>
          : <ul>{inCatalogOrder(role.venueType, preview.removedPermissions).map(id => <li className="diff-remove" key={id}><span aria-hidden="true">−</span>{venuePermissionLabel(id)}</li>)}</ul>}</div>
      </div>
      <p className="impact-count">{preview.affected.length === 0 ? 'No staff affected'
        : `${preview.affected.length} staff at ${affectedVenues} ${affectedVenues === 1 ? 'venue' : 'venues'} affected`}</p>
      {preview.addedPermissions.length === 0 && preview.removedPermissions.length === 0 && <p className="muted">Only the role name changes.</p>}
      {preview.affected.length > 0 && <div className="impact-scroll"><table className="impact-table">
        <thead><tr><th scope="col">Staff</th><th scope="col">Staff ID</th><th scope="col">Venues with this role</th></tr></thead>
        <tbody>{preview.affected.map(person => <tr key={person.staffId}><th scope="row">{person.name}</th><td>{person.staffId}</td>
          <td>{person.venues.map(venue => venueName(venues, venue.venueType, venue.venueId)).join(', ')}</td></tr>)}</tbody>
      </table></div>}
      <div className="action-row dialog-actions">
        <button type="button" className="secondary compact" data-initial-focus disabled={pending} onClick={closeDialog}>Cancel</button>
        <button type="button" className="compact" disabled={pending} onClick={() => void confirmChange()}>{pending ? 'Saving change…' : 'Confirm change'}</button>
      </div>
    </AccountActionDialog>}

    {dialog === 'delete' && role && <AccountActionDialog title="Delete role?" pending={pending} onDismiss={closeDialog}>
      <FormFeedback message={message} errors={{}} fields={fields} summaryRef={dialogFeedback} />
      <p className="dialog-account"><strong>{role.name}</strong><span>{roleTypeLabel(role.venueType)}</span></p>
      <p id="account-action-description">You cannot undo this. The role is removed from the role list. Its history and audit records stay.</p>
      <div className="action-row dialog-actions">
        <button type="button" className="secondary compact" data-initial-focus disabled={pending} onClick={closeDialog}>Cancel</button>
        <button type="button" className="danger compact" disabled={pending} onClick={() => void remove()}>{pending ? 'Deleting role…' : 'Delete role'}</button>
      </div>
    </AccountActionDialog>}
  </section>;
}
