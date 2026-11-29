import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { staffApi } from '../../shared/staffApi';
import { StaffApiError } from '../../shared/staffApi';
import { admissionInfo, admissionLabel, admissionTypes, datesBetween, formatRange, formatShortDate, formatWeekday, formatDay,
  hasCustomBooking, bookingSummary, mealLabel, priceLabel, restaurantNameError, schedulable, seatsError, sessionStatus, shipToday,
  statusLabel, utcOffset, voyageStatusLabel } from './diningModel';
import type { AdmissionType, Restaurant, Session, Voyage } from './diningModel';
import { SessionReservations } from './sessions/SessionReservations';
import { DiningFeedback, LockIcon, errorMessage, isCode, isDenied, readDiningRoute, restaurantHash } from './diningShared';
import type { DiningRoute, Feedback, Navigate, Notice } from './diningShared';
import { SessionForm } from './sessions/SessionForm';
import { CopyDay, copyTargets } from './sessions/CopyDay';
import { Entry } from './entry/Entry';
import { MenuEditor, Menus, RestaurantTabs, Rotation, SessionMenuPage } from './menus/Menus';

type Common = { navigate: Navigate; onAuthenticationRequired: () => void };
const authCheck = (error: unknown, onAuthenticationRequired: () => void) => {
  if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
};

/** Dining area (R-01). The hash selects one full page; each page loads its own data. */
export function Restaurants({ permissions, onAuthenticationRequired }: { permissions: string[]; onAuthenticationRequired: () => void }) {
  const [hash, setHash] = useState(window.location.hash);
  const [notice, setNotice] = useState<Notice | null>(null);
  useEffect(() => {
    // A link or Back/Forward leaves the page that showed the notice; navigate() uses pushState and keeps it.
    const follow = () => { setNotice(null); setHash(window.location.hash); };
    window.addEventListener('hashchange', follow);
    window.addEventListener('popstate', follow);
    return () => { window.removeEventListener('hashchange', follow); window.removeEventListener('popstate', follow); };
  }, []);
  const navigate = useCallback<Navigate>((next, message) => {
    setNotice(!message ? null : typeof message === 'string' ? { message } : message);
    if (next !== window.location.hash) window.history.pushState(null, '', next);
    setHash(next);
  }, []);
  const route: DiningRoute = readDiningRoute(hash);
  const canManageRestaurants = permissions.includes('dining.restaurants.manage');
  const seesAll = canManageRestaurants || permissions.includes('staff.assignments.manage');
  const listName = seesAll ? 'Restaurants' : 'Your restaurants';
  const common = { navigate, onAuthenticationRequired };
  // The path, not the query, selects the page. Voyage and date changes keep the page state.
  const key = hash.split('?')[0];
  return route.view === 'list' ? <RestaurantList key={key} {...common} heading={listName} canCreate={canManageRestaurants} notice={notice} />
    : route.view === 'create' ? <RestaurantForm key={key} {...common} listName={listName} />
    : route.view === 'edit' ? <RestaurantForm key={key} {...common} listName={listName} restaurantId={route.restaurantId} />
    : route.view === 'restaurant' ? <RestaurantPage key={key} {...common} listName={listName} route={route} canEdit={canManageRestaurants} notice={notice} />
    : route.view === 'copy' ? <CopyDay key={key} {...common} listName={listName} route={route} />
    : route.view === 'reservations' ? <SessionReservations key={key} listName={listName} route={route} onAuthenticationRequired={onAuthenticationRequired} />
    : route.view === 'entry' ? <Entry key={key} listName={listName} route={route} onAuthenticationRequired={onAuthenticationRequired} />
    : route.view === 'menus' ? <Menus key={key} {...common} listName={listName} route={route} notice={notice} />
    : route.view === 'menu-new' || route.view === 'menu-edit' ? <MenuEditor key={key} {...common} listName={listName} route={route} />
    : route.view === 'rotation' ? <Rotation key={key} {...common} listName={listName} route={route} />
    : route.view === 'session-menu' ? <SessionMenuPage key={key} {...common} listName={listName} route={route} />
    : <SessionForm key={key} {...common} listName={listName} route={route} />;
}

function RestaurantList({ heading, canCreate, notice, navigate, onAuthenticationRequired }: Common & { heading: string; canCreate: boolean; notice: Notice | null }) {
  const [items, setItems] = useState<Restaurant[]>([]);
  const [loading, setLoading] = useState(true);
  const [feedback, setFeedback] = useState<Feedback>(notice ? { tone: 'success', message: notice.message, details: notice.details } : null);
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    let active = true;
    staffApi('/dining/restaurants').then(result => { if (active) setItems(result.items); })
      .catch(error => { if (!active) return; authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); })
      .finally(() => { if (active) { setLoading(false); window.setTimeout(() => title.current?.focus(), 0); } });
    return () => { active = false; };
  }, [onAuthenticationRequired]);
  return <section aria-busy={loading} className="account-workspace">
    <div className="section-heading">
      <div className="task-heading"><h1 ref={title} tabIndex={-1}>{heading}</h1></div>
      {canCreate && <button className="compact" onClick={() => navigate('#/restaurants/new')}>Add restaurant</button>}
    </div>
    <DiningFeedback feedback={feedback} />
    {loading ? <><p role="status" className="sr-only">Loading restaurants…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /></div></>
      : items.length === 0 ? <div className="empty-card"><h2>No restaurants</h2>
        <p>{canCreate ? 'Use Add restaurant to add the first restaurant.' : 'You have no restaurants to show.'}</p></div>
      : <div className="account-list-card"><div className="table-scroll"><table className="restaurant-table">
        <thead><tr><th scope="col">Restaurant</th><th scope="col">Price</th><th scope="col">Admission</th><th scope="col">Seats per session</th>
          <th scope="col"><span className="sr-only">Open</span></th></tr></thead>
        <tbody>{items.map(item => <tr key={item.id}>
          <th scope="row"><a className="row-link" href={`#/restaurants/${item.id}`}>{item.name}</a></th>
          <td>{priceLabel(item.priceType)}</td>
          <td>{admissionLabel(item.defaultAdmissionType)}</td>
          <td className="num">{item.defaultSeats}</td>
          <td className="row-chevron" aria-hidden="true">›</td>
        </tr>)}</tbody>
      </table></div></div>}
  </section>;
}

type RestaurantDraft = { name: string; defaultAdmissionType: AdmissionType; defaultSeats: string };
const restaurantFields = { name: { id: 'r-name', label: 'Name' }, defaultAdmissionType: { id: 'r-admission-0', label: 'Admission' },
  defaultSeats: { id: 'r-seats', label: 'Seats per session' }, priceType: { id: 'r-price-0', label: 'Price' } } as const;
type RestaurantField = keyof typeof restaurantFields;

function RestaurantForm({ restaurantId, listName, navigate, onAuthenticationRequired }: Common & { restaurantId?: string; listName: string }) {
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [draft, setDraft] = useState<RestaurantDraft>({ name: '', defaultAdmissionType: 'RESERVATION_ONLY', defaultSeats: '' });
  const [loading, setLoading] = useState(Boolean(restaurantId));
  const [missing, setMissing] = useState(false);
  const [pending, setPending] = useState(false);
  const [errors, setErrors] = useState<Partial<Record<RestaurantField, string>>>({});
  const [changed, setChanged] = useState<Partial<Record<RestaurantField, string>>>({});
  const [feedback, setFeedback] = useState<Feedback>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const summary = useRef<HTMLDivElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  const editing = Boolean(restaurantId);

  const load = useCallback(async () => {
    const result = await staffApi('/dining/restaurants');
    return (result.items as Restaurant[]).find(item => item.id === restaurantId) ?? null;
  }, [restaurantId]);
  useEffect(() => {
    if (!restaurantId) { window.setTimeout(() => title.current?.focus(), 0); return; }
    let active = true;
    load().then(found => {
      if (!active) return;
      if (!found) { setMissing(true); return; }
      setRestaurant(found);
      setDraft({ name: found.name, defaultAdmissionType: found.defaultAdmissionType, defaultSeats: String(found.defaultSeats) });
    }).catch(error => { if (!active) return; authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); })
      .finally(() => { if (active) { setLoading(false); window.setTimeout(() => title.current?.focus(), 0); } });
    return () => { active = false; };
  }, [restaurantId, load, onAuthenticationRequired]);

  const focusSummary = () => window.setTimeout(() => summary.current?.focus(), 0);
  function showErrors(next: Partial<Record<RestaurantField, string>>, message: string) {
    setErrors(next);
    setFeedback({ tone: 'error', message, items: Object.entries(next).map(([field, text]) => ({
      href: `#${restaurantFields[field as RestaurantField].id}`, text: `${restaurantFields[field as RestaurantField].label}: ${text}` })) });
    focusSummary();
  }
  function validate() {
    const next: Partial<Record<RestaurantField, string>> = {};
    const name = restaurantNameError(draft.name);
    if (name) next.name = name;
    const seats = seatsError(draft.defaultSeats);
    if (seats) next.defaultSeats = seats;
    if (Object.keys(next).length) {
      showErrors(next, Object.keys(next).length === 1 ? 'Correct this problem:' : 'Correct these problems:');
      return false;
    }
    return true;
  }
  async function save() {
    if (pending || !validate()) return;
    const body: Record<string, unknown> = { name: draft.name.trim(), priceType: 'COMPLIMENTARY', defaultAdmissionType: draft.defaultAdmissionType,
      defaultSeats: Number(draft.defaultSeats.trim()) };
    if (restaurant) body.expectedRevision = restaurant.revision;
    const path = restaurant ? `/dining/restaurants/${restaurant.id}` : '/dining/restaurants';
    const method = restaurant ? 'PUT' : 'POST';
    const serialized = JSON.stringify({ path, method, body });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    setPending(true);
    setFeedback(null);
    setChanged({});
    try {
      const saved: Restaurant = await staffApi(path, method, { ...body, mutationId: mutation.current.id });
      navigate(restaurant ? `#/restaurants/${saved.id}` : '#/restaurants', restaurant ? `Restaurant "${saved.name}" saved.` : `Restaurant "${saved.name}" added.`);
    } catch (error) {
      authCheck(error, onAuthenticationRequired);
      if (isCode(error, 'RESTAURANT_NAME_TAKEN')) {
        showErrors({ name: `A restaurant named “${draft.name.trim()}” already exists. Names must be different, ignoring capital letters.` }, 'Nothing was saved. Correct this problem:');
      } else if (isCode(error, 'REVISION_CONFLICT') && restaurant) {
        await reloadAfterConflict(restaurant);
      } else if (error instanceof StaffApiError && error.status === 400 && error.fields.length) {
        const next: Partial<Record<RestaurantField, string>> = {};
        for (const field of error.fields) {
          if (field === 'name') next.name = 'Enter a name of 80 characters or fewer, without line breaks.';
          if (field === 'defaultSeats') next.defaultSeats = 'Enter a whole number from 1 to 1,000.';
          if (field === 'defaultAdmissionType') next.defaultAdmissionType = 'Select an admission type.';
          if (field === 'priceType') next.priceType = 'Only complimentary restaurants are available now.';
        }
        showErrors(next, Object.keys(next).length === 1 ? 'Nothing was saved. Correct this problem:' : 'Nothing was saved. Correct these problems:');
      } else if (isDenied(error)) {
        setFeedback({ tone: 'error', message: 'Nothing was saved. You do not have permission to manage restaurants.' });
        focusSummary();
      } else {
        setFeedback({ tone: 'error', message: `Nothing was saved. ${errorMessage(error)}` });
        focusSummary();
      }
    } finally { setPending(false); }
  }
  async function reloadAfterConflict(opened: Restaurant) {
    try {
      const latest = await load();
      if (!latest) { setMissing(true); return; }
      const notes: Partial<Record<RestaurantField, string>> = {};
      if (latest.name !== opened.name) notes.name = `Changed to “${latest.name}”. It was “${opened.name}” when you opened this page.`;
      if (latest.defaultAdmissionType !== opened.defaultAdmissionType) notes.defaultAdmissionType = `Changed to ${admissionLabel(latest.defaultAdmissionType)}. It was ${admissionLabel(opened.defaultAdmissionType)} when you opened this page.`;
      if (latest.defaultSeats !== opened.defaultSeats) notes.defaultSeats = `Changed to ${latest.defaultSeats}. It was ${opened.defaultSeats} when you opened this page.`;
      setRestaurant(latest);
      setDraft({ name: latest.name, defaultAdmissionType: latest.defaultAdmissionType, defaultSeats: String(latest.defaultSeats) });
      setChanged(notes);
      setErrors({});
      const names = Object.keys(notes).map(field => restaurantFields[field as RestaurantField].label);
      setFeedback({ tone: 'warning', message: names.length
        ? `Nothing was saved. Another staff member changed ${names.join(', ')} while you were editing. The form now shows their values.`
        : 'Nothing was saved. Another staff member changed this restaurant while you were editing. The form now shows the latest values.' });
      mutation.current = null;
      focusSummary();
    } catch (error) {
      authCheck(error, onAuthenticationRequired);
      setFeedback({ tone: 'error', message: errorMessage(error) });
      focusSummary();
    }
  }

  const heading = editing ? `Edit ${restaurant?.name ?? 'restaurant'}` : 'Add restaurant';
  const clearError = (field: RestaurantField) => setErrors(previous => { const next = { ...previous }; delete next[field]; return next; });
  const describedBy = (field: RestaurantField, hint?: string) => [changed[field] ? `${restaurantFields[field].id}-changed` : undefined, hint,
    errors[field] ? `${restaurantFields[field].id}-error` : undefined].filter(Boolean).join(' ') || undefined;
  return <section aria-busy={loading || pending} className="account-workspace form-page">
    <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/restaurants">{listName}</a></li>
      {restaurant && <li><a href={`#/restaurants/${restaurant.id}`}>{restaurant.name}</a></li>}
      <li><span aria-current="page">{editing ? 'Edit restaurant' : 'Add restaurant'}</span></li>
    </ol></nav>
    <h1 ref={title} tabIndex={-1}>{heading}</h1>
    <DiningFeedback feedback={feedback} summaryRef={summary} />
    {loading && <><p role="status" className="sr-only">Loading restaurant…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /><span /></div></>}
    {missing && <p>This restaurant does not exist. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {!loading && !missing && (!editing || restaurant) && <form className="role-form" noValidate onSubmit={event => { event.preventDefault(); void save(); }}>
      <fieldset disabled={pending}><legend>Restaurant</legend>
        <div className={changed.name ? 'changed-field' : undefined}>
          <label htmlFor="r-name">Name</label>
          <input id="r-name" autoComplete="off" required value={draft.name} aria-invalid={errors.name ? true : undefined}
            aria-describedby={describedBy('name', 'r-name-hint')}
            onChange={event => { setDraft({ ...draft, name: event.target.value }); clearError('name'); }} />
          {changed.name && <p className="changed-note" id="r-name-changed">{changed.name}</p>}
          <p className="hint" id="r-name-hint">Up to 80 characters.</p>
          {errors.name && <p className="field-error" id="r-name-error">{errors.name}</p>}
        </div>
      </fieldset>
      <fieldset disabled={pending} aria-describedby={errors.priceType ? 'r-price-0-error' : undefined}><legend>Price</legend>
        <div className="radio-row">
          <label className="radio-card"><input id="r-price-0" type="radio" name="price" checked readOnly /><span>Complimentary<small>Included in the fare.</small></span></label>
          <label className="radio-card is-disabled"><input type="radio" name="price" disabled /><span>Paid<small>Available when the payment features are added.</small></span></label>
        </div>
        {errors.priceType && <p className="field-error" id="r-price-0-error">{errors.priceType}</p>}
      </fieldset>
      <fieldset disabled={pending}><legend>For new sessions</legend>
        <fieldset className={changed.defaultAdmissionType ? 'nested-fieldset changed-field' : 'nested-fieldset'} aria-describedby={describedBy('defaultAdmissionType')}>
          <legend className="field-legend">Admission</legend>
          <div className="radio-row">{admissionTypes.map((type, index) => <label className="radio-card" key={type}>
            <input id={`r-admission-${index}`} type="radio" name="admission" value={type} checked={draft.defaultAdmissionType === type}
              onChange={() => { setDraft({ ...draft, defaultAdmissionType: type }); clearError('defaultAdmissionType'); }} />
            <span>{admissionInfo[type].label}<small>{admissionInfo[type].description}</small></span>
          </label>)}</div>
          {changed.defaultAdmissionType && <p className="changed-note" id="r-admission-0-changed">{changed.defaultAdmissionType}</p>}
          {errors.defaultAdmissionType && <p className="field-error" id="r-admission-0-error">{errors.defaultAdmissionType}</p>}
        </fieldset>
        <div className="field-grid"><div className={changed.defaultSeats ? 'changed-field' : undefined}>
          <label htmlFor="r-seats">Seats per session</label>
          <input id="r-seats" type="number" inputMode="numeric" min={1} max={1000} step={1} required value={draft.defaultSeats}
            aria-invalid={errors.defaultSeats ? true : undefined} aria-describedby={describedBy('defaultSeats', 'r-seats-hint')}
            onChange={event => { setDraft({ ...draft, defaultSeats: event.target.value }); clearError('defaultSeats'); }} />
          {changed.defaultSeats && <p className="changed-note" id="r-seats-changed">{changed.defaultSeats}</p>}
          <p className="hint" id="r-seats-hint">1 to 1,000.</p>
          {errors.defaultSeats && <p className="field-error" id="r-seats-error">{errors.defaultSeats}</p>}
        </div></div>
      </fieldset>
      <div className="inline-actions">
        <button type="submit" disabled={pending}>{editing ? (pending ? 'Saving…' : 'Save changes') : (pending ? 'Adding restaurant…' : 'Add restaurant')}</button>
        <button type="button" className="secondary" disabled={pending}
          onClick={() => navigate(restaurant ? `#/restaurants/${restaurant.id}` : '#/restaurants')}>Cancel</button>
      </div>
    </form>}
  </section>;
}

/** Pick the active voyage, then the next planned voyage, then the newest voyage. The list is newest first. */
function defaultVoyage(voyages: Voyage[], requested?: string) {
  return voyages.find(voyage => voyage.id === requested) ?? voyages.find(voyage => voyage.status === 'ACTIVE')
    ?? [...voyages].reverse().find(voyage => voyage.status === 'PLANNED') ?? voyages[0] ?? null;
}
function defaultDate(voyage: Voyage, requested?: string) {
  if (requested && requested >= voyage.startDate && requested <= voyage.endDate) return requested;
  const today = shipToday(voyage.shipTimezone);
  return today >= voyage.startDate && today <= voyage.endDate ? today : voyage.startDate;
}

function RestaurantPage({ route, listName, canEdit, notice, navigate, onAuthenticationRequired }: Common & {
  route: Extract<DiningRoute, { view: 'restaurant' }>; listName: string; canEdit: boolean; notice: Notice | null;
}) {
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [voyages, setVoyages] = useState<Voyage[]>([]);
  const [voyage, setVoyage] = useState<Voyage | null>(null);
  const [date, setDate] = useState('');
  const [sessions, setSessions] = useState<Session[]>([]);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'no-access' | 'failed'>('loading');
  const [sessionsLoading, setSessionsLoading] = useState(false);
  const [feedback, setFeedback] = useState<Feedback>(notice ? { tone: 'success', message: notice.message, details: notice.details } : null);
  const title = useRef<HTMLHeadingElement>(null);
  const { restaurantId } = route;

  const loadSessions = useCallback(async (selected: Voyage) => {
    setSessionsLoading(true);
    try {
      const result = await staffApi(`/dining/restaurants/${restaurantId}/sessions?voyageId=${selected.id}`);
      setSessions(result.items);
      return true;
    } catch (error) {
      authCheck(error, onAuthenticationRequired);
      if (isDenied(error)) setState('no-access');
      else setFeedback({ tone: 'error', message: errorMessage(error) });
      return false;
    } finally { setSessionsLoading(false); }
  }, [restaurantId, onAuthenticationRequired]);

  useEffect(() => {
    let active = true;
    (async () => {
      try {
        const [restaurants, voyageList] = await Promise.all([staffApi('/dining/restaurants'),
          staffApi('/dining/voyages').catch(error => { if (isDenied(error)) return null; throw error; })]);
        if (!active) return;
        const found = (restaurants.items as Restaurant[]).find(item => item.id === restaurantId) ?? null;
        if (!found) { setState('missing'); return; }
        setRestaurant(found);
        if (!voyageList) { setState('no-access'); return; }
        const items: Voyage[] = voyageList.items;
        setVoyages(items);
        const selected = defaultVoyage(items, route.voyageId);
        setVoyage(selected);
        if (selected) {
          setDate(defaultDate(selected, route.date));
          if (!await loadSessions(selected) || !active) return;
        }
        setState(current => current === 'loading' ? 'ready' : current);
      } catch (error) {
        if (!active) return;
        authCheck(error, onAuthenticationRequired);
        setFeedback({ tone: 'error', message: errorMessage(error) });
        setState('failed');
      } finally { if (active) window.setTimeout(() => title.current?.focus(), 0); }
    })();
    return () => { active = false; };
    // The route query is read once. Later voyage and date changes update the hash in place.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [restaurantId, loadSessions, onAuthenticationRequired]);

  function keepInHash(nextVoyage: Voyage | null, nextDate: string) {
    window.history.replaceState(null, '', restaurantHash(restaurantId, nextVoyage?.id, nextDate || undefined));
  }
  async function chooseVoyage(id: string) {
    const selected = voyages.find(item => item.id === id) ?? null;
    if (!selected) return;
    const nextDate = defaultDate(selected);
    setVoyage(selected);
    setDate(nextDate);
    setFeedback(null);
    keepInHash(selected, nextDate);
    await loadSessions(selected);
  }
  function chooseDate(next: string) {
    setDate(next);
    keepInHash(voyage, next);
  }

  const today = voyage ? shipToday(voyage.shipTimezone) : '';
  // R-07.1: staff with reservation access only read the sessions. The flag hides controls. The server checks each write.
  const manages = restaurant?.sessionsManage !== false;
  const canSchedule = Boolean(manages && voyage && schedulable(voyage) && state === 'ready');
  const addDate = voyage && date >= today ? date : undefined;
  return <section aria-busy={state === 'loading' || sessionsLoading} className="account-workspace">
    <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/restaurants">{listName}</a></li><li><span aria-current="page">{restaurant?.name ?? 'Restaurant'}</span></li>
    </ol></nav>
    <div className="venue-head">
      <div><h1 ref={title} tabIndex={-1}>{restaurant?.name ?? 'Restaurant'}</h1>{restaurant && <p className="venue-sub">{priceLabel(restaurant.priceType)}</p>}</div>
      {restaurant && <div className="head-actions">
        {canSchedule && <button type="button" className="compact" onClick={() => navigate(
          `#/restaurants/${restaurantId}/sessions/new?${new URLSearchParams({ voyage: voyage!.id, ...(addDate ? { date: addDate } : {}) })}`)}>Add session</button>}
        {canEdit && <button type="button" className="secondary compact" onClick={() => navigate(`#/restaurants/${restaurantId}/edit`)}>Edit restaurant</button>}
      </div>}
    </div>
    {restaurant && <RestaurantTabs restaurant={restaurant} active="sessions" voyageId={voyage?.id} />}
    <DiningFeedback feedback={feedback} />
    {state === 'loading' && <><p role="status" className="sr-only">Loading sessions…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /><span /></div></>}
    {state === 'missing' && <p>This restaurant does not exist, or you cannot see it. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'no-access' && restaurant && <div className="empty-card"><h2>Sessions are managed by restaurant staff</h2>
      <p>{canEdit ? 'You can change this restaurant’s details. ' : ''}To see its sessions, you need a role at {restaurant.name} with Session management, Reservation access, Attendance scans, or Menu management.</p></div>}
    {state === 'ready' && restaurant && !voyage && <div className="empty-card"><h2>No voyages</h2><p>Sessions belong to a voyage. No voyage exists yet.</p></div>}
    {state === 'ready' && restaurant && voyage && <>
      <div className="voyage-bar">
        <div className="voyage-field"><label htmlFor="voyage">Voyage</label>
          <select id="voyage" value={voyage.id} disabled={sessionsLoading} onChange={event => void chooseVoyage(event.target.value)}>
            {voyages.map(item => <option key={item.id} value={item.id}>{item.name} ({voyageStatusLabel(item.status)})</option>)}
          </select></div>
        <dl className="voyage-meta">
          <div><dt>Dates</dt><dd>{formatRange(voyage.startDate, voyage.endDate)}</dd></div>
          <div><dt>Ship time</dt><dd>{utcOffset(voyage.shipTimezone, voyage.startDate)} <span className="sub">{voyage.shipTimezone}</span></dd></div>
        </dl>
      </div>
      {!schedulable(voyage) && <p className="readonly-note"><LockIcon /><span>This voyage is completed. Its sessions are read-only.</span></p>}
      {sessions.length === 0 ? <div className="empty-card">
        <h2>No sessions {schedulable(voyage) ? 'for' : 'on'} this voyage</h2>
        <p>{schedulable(voyage) ? 'Passengers can’t dine here on this voyage until you add sessions.'
          : 'This restaurant had no sessions on this voyage.'}</p></div>
        : <DayPanel voyage={voyage} date={date} today={today} sessions={sessions} restaurantId={restaurantId} busy={sessionsLoading} onSelect={chooseDate}
          reservationsAccess={Boolean(restaurant?.reservationsAccess)} manages={manages}
          attendanceScan={Boolean(restaurant?.attendanceScan)} menusManage={Boolean(restaurant?.menusManage)}
          added={notice?.added ?? []} onCopy={() => navigate(`#/restaurants/${restaurantId}/copy?${new URLSearchParams({ voyage: voyage.id, date })}`)} />}
    </>}
  </section>;
}

function DayPanel({ voyage, date, today, sessions, restaurantId, busy, onSelect, added, onCopy, reservationsAccess = false, manages = true,
  attendanceScan = false, menusManage = false }: {
  voyage: Voyage; date: string; today: string; sessions: Session[]; restaurantId: string; busy: boolean; onSelect: (date: string) => void;
  /** R-07: show the read-only Reservations link on each row. */
  reservationsAccess?: boolean;
  /** R-07.1: false for staff who hold reservation access only. Hides copy, edit links, and the add hint. */
  manages?: boolean;
  /** D-03: the Entry or Entry history link. D-01: the session Menu link. Visibility is not authorization. */
  attendanceScan?: boolean; menusManage?: boolean;
  added: string[]; onCopy: () => void;
}) {
  const strip = useRef<HTMLDivElement>(null);
  const [overflowing, setOverflowing] = useState(false);
  const dates = datesBetween(voyage.startDate, voyage.endDate);
  const daySessions = sessions.filter(session => session.sessionDate === date);
  const includesToday = today >= voyage.startDate && today <= voyage.endDate;
  const canCopy = manages && daySessions.length > 0 && copyTargets(voyage, date).length > 0;
  const now = new Date();

  const measure = useCallback(() => {
    const element = strip.current;
    if (!element) return;
    setOverflowing(element.scrollWidth > element.clientWidth + 1 && element.scrollLeft + element.clientWidth < element.scrollWidth - 1);
  }, []);
  useLayoutEffect(() => {
    strip.current?.querySelector<HTMLElement>('[aria-selected=true]')?.scrollIntoView?.({ block: 'nearest', inline: 'nearest' });
    measure();
  }, [date, measure]);
  useEffect(() => {
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, [measure]);

  function onKey(event: React.KeyboardEvent<HTMLDivElement>) {
    const index = dates.indexOf(date);
    const next = event.key === 'ArrowRight' ? index + 1 : event.key === 'ArrowLeft' ? index - 1
      : event.key === 'Home' ? 0 : event.key === 'End' ? dates.length - 1 : null;
    if (next === null) return;
    event.preventDefault();
    const target = dates[Math.max(0, Math.min(dates.length - 1, next))];
    onSelect(target);
    window.setTimeout(() => strip.current?.querySelector<HTMLElement>(`[data-date="${target}"]`)?.focus(), 0);
  }

  return <section className="day-panel" aria-label="Sessions">
    <div className="day-bar">
      <div ref={strip} className={overflowing ? 'day-tabs is-overflowing' : 'day-tabs'} role="tablist" aria-label="Session dates" onKeyDown={onKey} onScroll={measure}>
        {dates.map(day => {
          const selected = day === date;
          return <button key={day} type="button" role="tab" id={`day-${day}`} data-date={day} aria-selected={selected} aria-controls="day-panel"
            tabIndex={selected ? 0 : -1} className={day < today ? 'day-tab past' : 'day-tab'} onClick={() => onSelect(day)}>
            <span className="tab-top">{day === today ? 'Today' : formatWeekday(day)}</span>
            <span className="tab-date">{formatShortDate(day)}</span>
            {selected && daySessions.length === 0 && <span className="tab-none">No sessions</span>}
          </button>;
        })}
      </div>
      {/* R-01.1: hide "Copy this day" on a completed voyage, on a date with no sessions, and when no other date can take a session. */}
      {((includesToday && date !== today) || canCopy) && <div className="day-actions">
        {includesToday && date !== today && <button type="button" className="secondary compact today-btn" onClick={() => onSelect(today)}>Go to today</button>}
        {canCopy && <button type="button" className="secondary compact" onClick={onCopy}>Copy this day</button>}
      </div>}
    </div>
    {daySessions.length === 0 ? <div className="day-empty" role="tabpanel" id="day-panel" aria-labelledby={`day-${date}`}>
      <p><strong>No sessions on {formatDay(date)}.</strong></p>
      {manages && schedulable(voyage) && date >= today && <p className="hint">Use Add session to schedule one.</p>}
    </div>
      : <div className={busy ? 'table-scroll is-busy' : 'table-scroll'} role="tabpanel" id="day-panel" aria-labelledby={`day-${date}`}>
        <table className="session-table">
          <colgroup><col className="col-status" /><col className="col-session" /><col className="col-seats" /><col /><col className="col-chevron" /></colgroup>
          <thead><tr><th scope="col">Status</th><th scope="col">Session</th><th scope="col">Seats</th><th scope="col">Admission</th>
            <th scope="col"><span className="sr-only">Edit</span></th></tr></thead>
          <tbody>{daySessions.map(session => {
            const status = sessionStatus(session, now);
            const linked = manages && session.editable && status !== 'ended';
            const time = `${session.localStart}–${session.localEnd}`;
            const isNew = added.includes(session.id);
            return <tr key={session.id} className={[status === 'ended' ? 'past' : linked ? 'linked' : '', isNew ? 'is-new' : ''].filter(Boolean).join(' ') || undefined}>
              <td className="status-column"><span className={`status-chip status-${status}`}>{statusLabel[status]}</span></td>
              <th scope="row">
                <span className="session-name">{linked ? <a className="row-link" href={`#/restaurants/${restaurantId}/sessions/${session.id}?voyage=${voyage.id}`}
                  aria-label={`${mealLabel(session.mealPeriod)}, ${time}`}>{mealLabel(session.mealPeriod)}</a> : mealLabel(session.mealPeriod)}
                  {isNew && <span className="new-label">New</span>}</span>
                <span className="session-time">{time}</span>
                {((reservationsAccess && status !== 'ended') || attendanceScan || (menusManage && status !== 'ended')) && <span className="row-subs">
                  {reservationsAccess && status !== 'ended' && <a className="row-sub-link" href={`#/restaurants/${restaurantId}/sessions/${session.id}/reservations?voyage=${voyage.id}`}
                    aria-label={`Reservations, ${mealLabel(session.mealPeriod)}, ${time}`}>Reservations</a>}
                  {attendanceScan && <a className="row-sub-link" href={`#/restaurants/${restaurantId}/sessions/${session.id}/entry?voyage=${voyage.id}`}
                    aria-label={`${status === 'ended' ? 'Entry history' : 'Entry'}, ${mealLabel(session.mealPeriod)}, ${time}`}>{status === 'ended' ? 'Entry history' : 'Entry'}</a>}
                  {menusManage && status !== 'ended' && <a className="row-sub-link" href={`#/restaurants/${restaurantId}/sessions/${session.id}/menu?voyage=${voyage.id}`}
                    aria-label={`Menu, ${mealLabel(session.mealPeriod)}, ${time}`}>Menu</a>}
                </span>}
              </th>
              <td className="cap"><span className="cap-num">{session.seats}</span><span className="cap-unit"> seats</span></td>
              <td className="access">{admissionLabel(session.admissionType)}
                {hasCustomBooking(session) && session.admissionType !== 'WALK_IN_ONLY' && <span className="booking-line">
                  <span className="booking-label">Custom booking times:</span> {bookingSummary(session)}</span>}</td>
              <td className="row-chevron" aria-hidden="true">{linked ? '›' : ''}</td>
            </tr>;
          })}</tbody>
        </table>
      </div>}
  </section>;
}
