import { useCallback, useEffect, useImperativeHandle, useRef, useState } from 'react';
import type { Ref } from 'react';
import { staffApi, StaffApiError } from '../../shared/staffApi';
import { FormFeedback } from '../../shared/FormValidation';
import type { FieldInfo } from '../../shared/FormValidation';
import { AccountActionDialog } from '../../shared/AccountActionDialog';
import { venueName, venueTypeLabel, venueTypes } from './venueModel';
import type { Assignment, Assignments, Role, VenueNames, VenueType } from './venueModel';

const fields: FieldInfo = {};
const key = (type: VenueType, id: string) => `${type}:${id}`;
const groupLabel = (type: VenueType) => type === 'RESTAURANT' ? 'Restaurants' : 'Activity venues';

/** Show assignments by venue type, then by venue name. */
export function sortedAssignments(items: Assignment[], venues: VenueNames | null) {
  return [...items].sort((a, b) => venueTypes.indexOf(a.venueType) - venueTypes.indexOf(b.venueType)
    || venueName(venues, a.venueType, a.venueId).localeCompare(venueName(venues, b.venueType, b.venueId), 'en'));
}

/** With canOpenRoles, each role name links to its role page. */
export function AssignmentTable({ items, venues, label = 'Venue access', canOpenRoles = false }: {
  items: Assignment[]; venues: VenueNames | null; label?: string; canOpenRoles?: boolean;
}) {
  return <table className="venue-table" aria-label={label}>
    <thead><tr><th scope="col">Venue</th><th scope="col">Role</th></tr></thead>
    <tbody>{sortedAssignments(items, venues).map(item => <tr key={key(item.venueType, item.venueId)}>
      <th scope="row">{venueName(venues, item.venueType, item.venueId)}<span className="venue-type">{venueTypeLabel(item.venueType)}</span></th>
      <td>{canOpenRoles ? <a href={`#/roles/${item.roleId}`}>{item.roleName}</a> : item.roleName}</td>
    </tr>)}</tbody>
  </table>;
}

/** The chosen role ID for each venue key "TYPE:venueId". An empty value means no role. */
export type Draft = Record<string, string>;
type Change = { venueKey: string; type: VenueType; venueId: string; from: string; to: string };
const draftOf = (items: Assignment[]): Draft => Object.fromEntries(items.map(item => [key(item.venueType, item.venueId), item.roleId]));
const summary = (added: number, changed: number, removed: number) => [
  added && `${added} added`, changed && `${changed} changed`, removed && `${removed} removed`].filter(Boolean).join(', ');
/** The complete assignment list for the bulk save request (Decision 11). */
export const assignmentsOf = (draft: Draft) => Object.entries(draft).filter(([, roleId]) => roleId).map(([venueKey, roleId]) => {
  const [venueType, venueId] = venueKey.split(':') as [VenueType, string];
  return { venueType, venueId, roleId };
});
export const venueCount = (draft: Draft) => assignmentsOf(draft).length;
type Group = { type: VenueType; venues: { id: string; name: string }[] };
/** List every known venue, and every assigned venue, so that no assignment is hidden. */
function venueGroups(venues: VenueNames | null, items: Assignment[]): Group[] {
  return venueTypes.map(type => {
    const listed = venues?.[type] ?? [];
    const extra = items.filter(item => item.venueType === type && !listed.some(venue => venue.id === item.venueId))
      .map(item => ({ id: item.venueId, name: venueName(venues, type, item.venueId) }));
    return { type, venues: [...listed, ...extra] };
  });
}
/** Keep only the choices whose venue and role still exist and match in type. */
function validChoices(seed: Draft, groups: Group[], roles: Role[]): Draft {
  return Object.fromEntries(Object.entries(seed).filter(([venueKey, roleId]) => {
    const [type, venueId] = venueKey.split(':');
    return groups.some(group => group.type === type && group.venues.some(venue => venue.id === venueId))
      && (!roleId || roles.some(role => role.id === roleId && role.venueType === type));
  }));
}

/** One row per venue, grouped by venue type, each with its own role choice. With `current`, changed rows show a change marker. */
function VenueChoices({ groups, roles, draft, current, disabled, busy, roleName, onChoose }: {
  groups: Group[]; roles: Role[]; draft: Draft; current?: Draft; disabled: boolean; busy: boolean;
  roleName: (id: string) => string; onChoose: (venueKey: string, roleId: string) => void;
}) {
  return <div className="venue-editor" role="group" aria-label="Roles by venue" aria-busy={busy}>
    {groups.map(group => <div key={group.type}>
      <h3>{groupLabel(group.type)}</h3>
      {group.venues.length === 0 ? <p className="editor-empty">No {groupLabel(group.type).toLowerCase()}.</p>
        : <ul>{group.venues.map(venue => {
          const venueKey = key(group.type, venue.id);
          const from = current?.[venueKey] ?? '';
          const to = draft[venueKey] ?? '';
          const id = `venue-${venue.id}`;
          const isChanged = current !== undefined && from !== to;
          return <li key={venueKey} className={isChanged ? 'editor-row is-changed' : 'editor-row'}>
            <div><label htmlFor={id}>{venue.name}</label>
              {isChanged && <span className="venue-state" id={`${id}-change`}>
                <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round"
                  strokeLinejoin="round" aria-hidden="true" focusable="false"><path d="M4 20h4L19 9l-4-4L4 16z" /></svg>
                Changed from <del>{roleName(from)}</del>
                <button type="button" className="text-button" aria-label={`Undo change at ${venue.name}`} disabled={disabled}
                  onClick={() => onChoose(venueKey, from)}>Undo</button>
              </span>}</div>
            <select id={id} value={to} disabled={disabled} aria-describedby={isChanged ? `${id}-change` : undefined}
              onChange={event => onChoose(venueKey, event.target.value)}>
              <option value="">No role</option>
              {roles.filter(role => role.venueType === group.type).map(role => <option key={role.id} value={role.id}>{role.name}</option>)}
            </select>
          </li>;
        })}</ul>}
    </div>)}
  </div>;
}

/** Decision 12: optional venue access in the create form. The page keeps the choices, so a failed creation keeps them. */
export function CreateVenueAccess({ draft, disabled, onDraft, onAuthenticationRequired }: {
  draft: Draft; disabled: boolean; onDraft: (draft: Draft) => void; onAuthenticationRequired: () => void;
}) {
  const [open, setOpen] = useState(false);
  const [roles, setRoles] = useState<Role[]>([]);
  const [venues, setVenues] = useState<VenueNames | null>(null);
  const [loadError, setLoadError] = useState(false);
  useEffect(() => {
    let active = true;
    Promise.all([staffApi('/roles'), staffApi('/dining/restaurants'), staffApi('/activity/venues')]).then(([roleList, restaurants, activityVenues]) => {
      if (!active) return;
      setRoles(roleList.items);
      setVenues({ RESTAURANT: restaurants.items, ACTIVITY_VENUE: activityVenues.items });
    }).catch(error => {
      if (!active) return;
      if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
      setLoadError(true);
    });
    return () => { active = false; };
  }, [onAuthenticationRequired]);
  const count = venueCount(draft);
  const roleName = (id: string) => roles.find(role => role.id === id)?.name ?? 'No role';
  return <div className="optional-section">
    <button type="button" className="disclosure" aria-expanded={open} aria-controls="create-venue-access" onClick={() => setOpen(value => !value)}>
      <span><strong>Venue access (optional)</strong>
        <span className="disclosure-summary">{count === 0 ? 'No roles selected' : `${count} ${count === 1 ? 'venue' : 'venues'} selected`}</span></span>
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.25" strokeLinecap="round" strokeLinejoin="round"
        aria-hidden="true" focusable="false"><path d="M6 9l6 6 6-6" /></svg>
    </button>
    <div className="optional-body" id="create-venue-access" hidden={!open}>
      <p className="hint">Choose a role at each venue where this staff member works. You can also set venue access later on the staff member's account page.</p>
      {loadError ? <p className="empty-note">Venues and roles cannot be loaded now. Set venue access later on the staff member's account page.</p>
        : <VenueChoices groups={venueGroups(venues, [])} roles={roles} draft={draft} disabled={disabled || !venues} busy={!venues}
          roleName={roleName} onChoose={(venueKey, roleId) => onDraft({ ...draft, [venueKey]: roleId })} />}
    </div>
  </div>;
}

export type VenueAccessHandle = { edit: (seed?: Draft) => void };

const conflictMessage = 'Someone else changed this staff member\'s venue access while you were editing, so your changes were not saved. '
  + 'Check the current roles below and try again.';

export function VenueAccess({ ref, staffId, name, state, onAuthenticationRequired, onChange, onSaved, canOpenRoles = false }: {
  /** The page can open the editor, for example from the prompt after account creation. */
  ref?: Ref<VenueAccessHandle>;
  staffId: string; name: string; state: string; onAuthenticationRequired: () => void;
  /** Gives the current assignments and venue names to the page, for the reactivation review. */
  onChange: (staffId: string, items: Assignment[], venues: VenueNames) => void;
  /** A save changes the account revision. The page reads the account again. */
  onSaved?: (staffId: string) => void;
  /** The viewer can open role pages, so role names are links. */
  canOpenRoles?: boolean;
}) {
  const [assignments, setAssignments] = useState<Assignments | null>(null);
  const [roles, setRoles] = useState<Role[]>([]);
  const [venues, setVenues] = useState<VenueNames | null>(null);
  const [loading, setLoading] = useState(true);
  const [reload, setReload] = useState(0);
  const [step, setStep] = useState<'edit' | 'review' | null>(null);
  const [draft, setDraft] = useState<Draft>({});
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState('');
  const [success, setSuccess] = useState('');
  const feedback = useRef<HTMLDivElement>(null);
  const dialogFeedback = useRef<HTMLDivElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  // After a conflict, the next load also resets the editor to the current roles.
  const resetDraft = useRef(false);
  const editable = state !== 'ARCHIVED';

  const focusFeedback = useCallback(() => {
    window.setTimeout(() => (dialogFeedback.current ?? feedback.current)?.focus(), 0);
  }, []);
  const fail = useCallback((error: unknown) => {
    if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
    setMessage(error instanceof Error ? error.message : 'The service is unavailable. Try again later.');
    focusFeedback();
  }, [onAuthenticationRequired, focusFeedback]);

  useEffect(() => {
    let active = true;
    Promise.all([staffApi(`/accounts/${staffId}/assignments`), staffApi('/roles'), staffApi('/dining/restaurants'), staffApi('/activity/venues')])
      .then(([current, roleList, restaurants, activityVenues]) => {
        if (!active) return;
        const names: VenueNames = { RESTAURANT: restaurants.items, ACTIVITY_VENUE: activityVenues.items };
        setAssignments(current);
        setRoles(roleList.items);
        setVenues(names);
        if (resetDraft.current) {
          resetDraft.current = false;
          setDraft(draftOf(current.items));
        }
        onChange(staffId, current.items, names);
      }).catch(error => { if (active) fail(error); }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [staffId, reload, fail, onChange]);

  const items = assignments?.items ?? [];
  const current = draftOf(items);
  const roleName = (id: string) => !id ? 'No role'
    : roles.find(role => role.id === id)?.name ?? items.find(item => item.roleId === id)?.roleName ?? 'Unknown role';
  const groups = venueGroups(venues, items);
  const changes: Change[] = groups.flatMap(group => group.venues.map(venue => {
    const venueKey = key(group.type, venue.id);
    return { venueKey, type: group.type, venueId: venue.id, from: current[venueKey] ?? '', to: draft[venueKey] ?? '' };
  })).filter(change => change.from !== change.to);
  const added = changes.filter(change => !change.from);
  const changed = changes.filter(change => change.from && change.to);
  const removed = changes.filter(change => !change.to);

  function open(seed: Draft = {}) {
    setDraft({ ...current, ...validChoices(seed, groups, roles) });
    setStep('edit');
    setMessage('');
    setSuccess('');
    mutation.current = null;
  }
  useImperativeHandle(ref, () => ({ edit: open }));
  function close() {
    if (pending) return;
    setStep(null);
    setMessage('');
    mutation.current = null;
  }
  function choose(venueKey: string, roleId: string) {
    setDraft(previous => ({ ...previous, [venueKey]: roleId }));
    setMessage('');
  }
  async function save() {
    if (pending || !assignments || changes.length === 0) return;
    const body = {
      expectedAssignmentRevision: assignments.assignmentRevision,
      assignments: assignmentsOf(draft),
    };
    const serialized = JSON.stringify(body);
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    setPending(true);
    setMessage('');
    try {
      const result: Assignments = await staffApi(`/accounts/${staffId}/assignments`, 'PUT', { ...body, mutationId: mutation.current.id });
      setAssignments(result);
      if (venues) onChange(staffId, result.items, venues);
      setStep(null);
      mutation.current = null;
      onSaved?.(staffId);
      setSuccess(`Venue access saved: ${summary(added.length, changed.length, removed.length)}.`);
      window.setTimeout(() => feedback.current?.focus(), 0);
    } catch (error) {
      if (error instanceof StaffApiError && ['REVISION_CONFLICT', 'ROLE_NOT_FOUND', 'VENUE_NOT_FOUND'].includes(error.code)) {
        // Someone else changed this access, a role, or a venue. Load the current data into the editor.
        resetDraft.current = error.code === 'REVISION_CONFLICT';
        mutation.current = null;
        setStep('edit');
        setReload(value => value + 1);
        onSaved?.(staffId);
        if (error.code === 'REVISION_CONFLICT') {
          setMessage(conflictMessage);
          focusFeedback();
          return;
        }
      }
      fail(error);
    } finally { setPending(false); }
  }

  const changeText = (change: Change) => <span>{venueName(venues, change.type, change.venueId)}
    <small>{!change.from ? roleName(change.to) : !change.to ? roleName(change.from)
      : <>{roleName(change.from)} <span className="arrow" aria-hidden="true">→</span><span className="sr-only"> to</span> {roleName(change.to)}</>}</small></span>;

  return <section className="venue-access" aria-labelledby="venue-access-title" aria-busy={loading || pending}>
    <div className="section-heading"><h2 id="venue-access-title">Venue access</h2>
      {editable && <button type="button" className="secondary compact" disabled={loading || pending || !assignments} onClick={() => open()}>Edit venue access</button>}</div>
    {/* The description stays next to the title. Messages come after it, clear of the button. */}
    {!editable && <p className="hint section-hint">Archived accounts cannot change venue access.</p>}
    {!step && <FormFeedback message={message} status={success || undefined} errors={{}} fields={fields} summaryRef={feedback} />}
    {loading && <p role="status" className="sr-only">Loading venue access…</p>}
    {!loading && assignments && (items.length === 0
      ? <p className="empty-note">No venue roles. This staff member cannot use any venue operation.</p>
      : <AssignmentTable items={items} venues={venues} canOpenRoles={canOpenRoles} />)}

    {step === 'edit' && <AccountActionDialog title="Edit venue access" pending={pending} onDismiss={close} wide>
      <FormFeedback message={message} errors={{}} fields={fields} summaryRef={dialogFeedback} />
      <p className="dialog-account"><strong>{name}</strong><span>{staffId}</span></p>
      <p id="account-action-description">Choose a role at each venue. Choose <strong>No role</strong> to remove access. Nothing changes until you save.</p>
      <VenueChoices groups={groups} roles={roles} draft={draft} current={current} disabled={pending} busy={loading} roleName={roleName} onChoose={choose} />
      <p className="editor-count" role="status">{changes.length === 0 ? 'No changes' : `${changes.length} ${changes.length === 1 ? 'change' : 'changes'}`}</p>
      <div className="action-row dialog-actions">
        <button type="button" className="secondary compact" disabled={pending} onClick={close}>Cancel</button>
        <button type="button" className="compact" disabled={pending || loading || changes.length === 0}
          onClick={() => { setMessage(''); setStep('review'); }}>Review changes</button>
      </div>
    </AccountActionDialog>}

    {step === 'review' && <AccountActionDialog title="Review venue access" pending={pending} onDismiss={close} wide>
      <FormFeedback message={message} errors={{}} fields={fields} summaryRef={dialogFeedback} />
      <p className="dialog-account"><strong>{name}</strong><span>{staffId}</span></p>
      <p id="account-action-description">Check these changes. They take effect as soon as you save.</p>
      <div className="change-groups">
        {added.length > 0 && <section aria-labelledby="changes-added"><h3 id="changes-added">Added</h3><ul>
          {added.map(change => <li className="change-line add" key={change.venueKey}><span aria-hidden="true">+</span>{changeText(change)}</li>)}</ul></section>}
        {changed.length > 0 && <section aria-labelledby="changes-changed"><h3 id="changes-changed">Changed</h3><ul>
          {changed.map(change => <li className="change-line edit" key={change.venueKey}>
            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.25" strokeLinecap="round"
              strokeLinejoin="round" aria-hidden="true" focusable="false"><path d="M4 8h13l-3-3M20 16H7l3 3" /></svg>
            {changeText(change)}</li>)}</ul></section>}
        {removed.length > 0 && <section aria-labelledby="changes-removed"><h3 id="changes-removed">Removed</h3><ul>
          {removed.map(change => <li className="change-line remove" key={change.venueKey}><span aria-hidden="true">−</span>{changeText(change)}</li>)}</ul></section>}
      </div>
      <div className="action-row dialog-actions">
        <button type="button" className="secondary compact" disabled={pending} onClick={() => { setMessage(''); setStep('edit'); }}>Back</button>
        <button type="button" className="compact" data-initial-focus disabled={pending} onClick={() => void save()}>{pending ? 'Saving changes…' : 'Save changes'}</button>
      </div>
    </AccountActionDialog>}
  </section>;
}
