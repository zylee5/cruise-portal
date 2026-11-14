import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { staffApi, StaffApiError } from './staffApi';
import { addDays, datesBetween, formatDay, mealLabel, mealPeriods, schedulable, shipToday, voyageStatusLabel } from './diningModel';
import type { MealPeriod, Restaurant, Voyage } from './diningModel';
import { DiningFeedback, errorMessage, isCode, isDenied, menusHash, restaurantHash } from './diningShared';
import type { DiningRoute, Feedback, MenusTab, Navigate, Notice } from './diningShared';
import { AccountActionDialog } from './AccountActionDialog';
import { Icon } from './m3Icons';
import { SectionsEditor } from './MenuEditors';
import { cleanSections, dateList, dishCountLabel, failureText, fileSize, LIMITS, menuMeta, menuNameError, noteError, sectionErrors } from './menuModel';
import type { Cell, Change, EditorErrors, FileSummary, Menu, MenuFormat, MenuSummary, Permanent, Plan, RotationItem, Section, SessionMenu, SessionMode } from './menuModel';

type Common = { navigate: Navigate; onAuthenticationRequired: () => void; listName: string };
const authCheck = (error: unknown, onAuthenticationRequired: () => void) => {
  if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
};
const lower = (period: MealPeriod) => mealLabel(period).toLowerCase();
function useMutation() {
  const ref = useRef<{ serialized: string; id: string } | null>(null);
  return (serialized: string) => {
    if (ref.current?.serialized !== serialized) ref.current = { serialized, id: crypto.randomUUID() };
    return ref.current.id;
  };
}
/** Pick the active voyage, then the next planned voyage, then the newest voyage. */
export function pickVoyage(voyages: Voyage[], requested?: string) {
  return voyages.find(voyage => voyage.id === requested) ?? voyages.find(voyage => voyage.status === 'ACTIVE')
    ?? [...voyages].reverse().find(voyage => voyage.status === 'PLANNED') ?? voyages[0] ?? null;
}

/** Sessions | Menus tabs on the restaurant page. Menus shows only with dining.menus.manage (contract Decision 10). */
export function RestaurantTabs({ restaurant, active, voyageId }: { restaurant: Restaurant; active: 'sessions' | 'menus'; voyageId?: string }) {
  if (!restaurant.menusManage) return null;
  return <nav className="page-tabs" aria-label="Restaurant">
    <a href={restaurantHash(restaurant.id, voyageId)} aria-current={active === 'sessions' ? 'page' : undefined}>Sessions</a>
    <a href={menusHash(restaurant.id, 'plan', voyageId)} aria-current={active === 'menus' ? 'page' : undefined}>Menus</a>
  </nav>;
}

function Breadcrumb({ listName, restaurant, voyageId, trail }: { listName: string; restaurant: Restaurant | null; voyageId?: string; trail: { label: string; href?: string }[] }) {
  return <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
    <li><a href="#/restaurants">{listName}</a></li>
    {restaurant && <li><a href={restaurantHash(restaurant.id, voyageId)}>{restaurant.name}</a></li>}
    {trail.map((item, index) => <li key={index}>{item.href ? <a href={item.href}>{item.label}</a> : <span aria-current="page">{item.label}</span>}</li>)}
  </ol></nav>;
}

function useRestaurant(restaurantId: string, onAuthenticationRequired: () => void) {
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [voyages, setVoyages] = useState<Voyage[]>([]);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'no-access' | 'failed'>('loading');
  useEffect(() => {
    let active = true;
    Promise.all([staffApi('/dining/restaurants'), staffApi('/dining/voyages')]).then(([list, voyageList]) => {
      if (!active) return;
      const found = (list.items as Restaurant[]).find(item => item.id === restaurantId) ?? null;
      setRestaurant(found);
      setVoyages(voyageList.items);
      setState(!found ? 'missing' : found.menusManage === false ? 'no-access' : 'ready');
    }, error => {
      if (!active) return;
      authCheck(error, onAuthenticationRequired);
      setState(isDenied(error) ? 'no-access' : 'failed');
    });
    return () => { active = false; };
  }, [restaurantId, onAuthenticationRequired]);
  return { restaurant, voyages, state };
}

function Loading({ label }: { label: string }) {
  return <><p role="status" className="sr-only">{label}</p><div className="skeleton" aria-hidden="true"><span /><span /><span /></div></>;
}
function StateMessage({ state, restaurant }: { state: string; restaurant: Restaurant | null }) {
  if (state === 'missing') return <p>This restaurant does not exist, or you cannot see it. <a href="#/restaurants">Return to restaurants</a>.</p>;
  if (state === 'no-access') return <div className="empty-card"><h2>You can’t manage menus here</h2>
    <p>To manage menus{restaurant ? ` at ${restaurant.name}` : ''}, you need a role there with Menu management.</p></div>;
  if (state === 'failed') return <p role="alert">This page could not load. Try again later.</p>;
  return null;
}
function DoneNotice({ notice }: { notice: Notice | null }) {
  if (!notice) return null;
  const split = notice.message.indexOf('. ');
  return <p className="done-notice" role="status"><Icon name="check" />
    <span>{split > 0 ? <><b>{notice.message.slice(0, split + 1)}</b>{notice.message.slice(split + 1)}</> : <b>{notice.message}</b>}</span></p>;
}

/** Menus tab: Menu plan, Menu library, and Permanent menu (D-01). */
export function Menus({ route, notice, ...common }: Common & { route: Extract<DiningRoute, { view: 'menus' }>; notice: Notice | null }) {
  const { restaurant, voyages, state } = useRestaurant(route.restaurantId, common.onAuthenticationRequired);
  const [voyageId, setVoyageId] = useState(route.voyageId);
  const voyage = pickVoyage(voyages, voyageId);
  const [libraryCount, setLibraryCount] = useState<number | null>(null);
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => { if (state !== 'loading') window.setTimeout(() => title.current?.focus(), 0); }, [state]);
  useEffect(() => {
    if (state !== 'ready' || !voyage) return;
    let active = true;
    staffApi(`/dining/restaurants/${route.restaurantId}/menus?voyageId=${voyage.id}`).then(body => { if (active) setLibraryCount(body.items.length); }).catch(() => undefined);
    return () => { active = false; };
  }, [state, voyage, route.restaurantId, route.tab]);
  const tab = route.tab;
  const tabLink = (target: MenusTab) => menusHash(route.restaurantId, target, voyage?.id);
  return <section aria-busy={state === 'loading'} className="account-workspace">
    <Breadcrumb listName={common.listName} restaurant={restaurant} voyageId={voyage?.id} trail={[{ label: 'Menus' }]} />
    <div className="venue-head"><div><h1 ref={title} tabIndex={-1}>{restaurant?.name ?? 'Menus'}</h1>
      {restaurant && <p className="venue-sub">{restaurant.priceType === 'PAID' ? 'Paid' : 'Complimentary'}</p>}</div></div>
    {restaurant && <RestaurantTabs restaurant={restaurant} active="menus" voyageId={voyage?.id} />}
    {state === 'loading' && <Loading label="Loading menus…" />}
    <StateMessage state={state} restaurant={restaurant} />
    {state === 'ready' && restaurant && <>
      <nav className="sub-tabs" aria-label="Menus">
        <a href={tabLink('plan')} aria-current={tab === 'plan' ? 'page' : undefined}>Menu plan</a>
        <a href={tabLink('library')} aria-current={tab === 'library' ? 'page' : undefined}>Menu library{libraryCount !== null && <span className="n">{libraryCount}</span>}</a>
        <a href={tabLink('permanent')} aria-current={tab === 'permanent' ? 'page' : undefined}>Permanent menu</a>
      </nav>
      {tab === 'plan' && (voyage ? <MenuPlan key={voyage.id} {...common} restaurant={restaurant} voyage={voyage} voyages={voyages} notice={notice}
        onVoyage={id => { setVoyageId(id); window.history.replaceState(null, '', menusHash(restaurant.id, 'plan', id)); }} />
        : <div className="empty-card"><h2>No voyages</h2><p>The menu plan belongs to a voyage. No voyage exists yet.</p></div>)}
      {tab === 'library' && <Library {...common} restaurant={restaurant} voyage={voyage} notice={notice} />}
      {tab === 'permanent' && <PermanentMenu {...common} restaurant={restaurant} voyage={voyage} notice={notice} />}
    </>}
  </section>;
}

function cellMeta(cell: Cell) {
  if (!cell.menu) return '';
  const kind = cell.menu.format === 'FILE' ? cell.menu.fileType ?? 'No file yet' : dishCountLabel(cell.menu.dishCount);
  return cell.note || cell.menu.hasNote ? `${kind} · note` : kind;
}
function MenuName({ format, name }: { format: MenuFormat; name: string }) {
  return <span className="nm">{format === 'FILE' && <span className="ftype" title="File menu"><Icon name="file" /></span>}{name}</span>;
}

function MenuPlan({ restaurant, voyage, voyages, notice, onVoyage, navigate, onAuthenticationRequired }: Common & {
  restaurant: Restaurant; voyage: Voyage; voyages: Voyage[]; notice: Notice | null; onVoyage: (id: string) => void;
}) {
  const [plan, setPlan] = useState<Plan | null>(null);
  const [library, setLibrary] = useState<MenuSummary[]>([]);
  const [permanent, setPermanent] = useState<Permanent | null>(null);
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [done, setDone] = useState<Notice | null>(notice);
  const [fresh, setFresh] = useState<string[]>(notice?.added ?? []);
  const [picking, setPicking] = useState<{ date: string; meal: MealPeriod; cell: Cell } | null>(null);
  const [reloads, setReloads] = useState(0);
  const load = () => setReloads(value => value + 1);
  useEffect(() => {
    let active = true;
    Promise.all([
      staffApi(`/dining/restaurants/${restaurant.id}/menu-plan?voyageId=${voyage.id}`),
      staffApi(`/dining/restaurants/${restaurant.id}/menus?voyageId=${voyage.id}`),
      staffApi(`/dining/restaurants/${restaurant.id}/permanent-menu`)]).then(([planBody, libraryBody, permanentBody]) => {
      if (!active) return;
      setPlan(planBody); setLibrary(libraryBody.items); setPermanent(permanentBody);
    }, error => {
      if (!active) return;
      authCheck(error, onAuthenticationRequired);
      setFeedback({ tone: 'error', message: errorMessage(error) });
    });
    return () => { active = false; };
  }, [restaurant.id, voyage.id, onAuthenticationRequired, reloads]);

  const planned = plan?.rows.some(row => mealPeriods.some(period => row.meals[period]?.menu)) ?? false;
  const changedSessions = plan?.rows.flatMap(row => mealPeriods.flatMap(period => (row.meals[period]?.sessionsWithChanges ?? [])
    .map(item => ({ ...item, date: row.date, meal: period })))) ?? [];
  const permanentDishes = permanent?.sections.reduce((sum, section) => sum + section.dishes.length, 0) ?? 0;
  return <>
    <DoneNotice notice={done} />
    <div className="tab-head">
      <div><h2>{voyage.name}</h2>
        {voyages.length > 1 && <p><label htmlFor="plan-voyage" className="sr-only">Voyage</label>
          <select id="plan-voyage" className="inline-select" value={voyage.id} onChange={event => onVoyage(event.target.value)}>
            {voyages.map(item => <option key={item.id} value={item.id}>{item.name} ({voyageStatusLabel(item.status)})</option>)}</select></p>}</div>
      {schedulable(voyage) && <div className="acts"><button type="button" className="secondary"
        onClick={() => navigate(`#/restaurants/${restaurant.id}/menus/rotation?voyage=${voyage.id}`)}>Apply a rotation</button></div>}
    </div>
    <DiningFeedback feedback={feedback} />
    {!plan ? <Loading label="Loading the menu plan…" /> : <>
      {!planned && <div className="empty-card" style={{ marginBottom: '1.25rem' }}>
        {permanentDishes > 0 ? <><h2>No daily menus planned</h2>
          <p>Sessions use the permanent menu ({permanent!.sections.length} {permanent!.sections.length === 1 ? 'section' : 'sections'}, {dishCountLabel(permanentDishes)}), plus any changes made for one session.</p></>
          : <><h2>No menu set</h2><p>No daily menus are planned and the permanent menu has no dishes. Passengers see “No menu yet”.</p></>}
        {changedSessions.length > 0 && <><h3 style={{ marginTop: '1rem' }}>Sessions with their own changes</h3>
          <ul className="ov-list sess-chg">{changedSessions.map(item => <li key={item.sessionId}>
            <span className="nm">{mealLabel(item.meal)} <span className="when">· {formatDay(item.date)}, {item.localStart}</span></span>
            <span className="acts"><button type="button" className="secondary compact"
              onClick={() => navigate(`#/restaurants/${restaurant.id}/sessions/${item.sessionId}/menu?voyage=${voyage.id}`)}>Edit changes</button></span>
          </li>)}</ul></>}
      </div>}
      <section className="panel" style={{ padding: '18px 10px 10px' }}><div className="table-scroll"><table className="plan">
        <thead><tr><th scope="col" style={{ paddingLeft: 20 }}>Date</th>{mealPeriods.map(period => <th scope="col" key={period}>{mealLabel(period)}</th>)}</tr></thead>
        <tbody>{plan.rows.map(row => {
          const past = row.date < plan.today;
          const inWindow = !past && row.date <= plan.windowEnd;
          return <tr key={row.date} className={past ? 'past' : row.date === plan.today ? 'today' : undefined}>
            <th scope="row"><span className="d">{formatDay(row.date)}{row.date === plan.today ? ' · Today' : ''}</span>
              <span className={past ? 'w past' : inWindow ? 'w in' : 'w later'}>{past ? 'Past' : inWindow ? 'Passengers see' : `Passengers see from ${formatDay(addDays(row.date, -2))}`}</span></th>
            {mealPeriods.map(period => {
              const cell = row.meals[period];
              const key = `${row.date}:${period}`;
              const open = () => setPicking({ date: row.date, meal: period, cell });
              const label = `${mealLabel(period)}, ${formatDay(row.date)}`;
              if (!cell) return <td key={period} />;
              if (!cell.menu && !cell.hasSessions) return <td key={period}><div className="mc none">No sessions</div></td>;
              if (!cell.menu) return <td key={period}>{cell.editable
                ? <a className={fresh.includes(key) ? 'mc empty new' : 'mc empty'} href="#" onClick={event => { event.preventDefault(); open(); }}>Not set<span className="sr-only">, {label}, choose a menu</span></a>
                : <div className="mc past none">Not set</div>}</td>;
              const className = ['mc', cell.editable ? '' : 'past', cell.menu.format === 'FILE' ? 'is-file' : '', fresh.includes(key) ? 'new' : ''].filter(Boolean).join(' ');
              const subs = cell.sessionsWithChanges.map(item => <a key={item.sessionId} className="fl" href={`#/restaurants/${restaurant.id}/sessions/${item.sessionId}/menu?voyage=${voyage.id}`}>
                <Icon name="info" />{mealLabel(period)} {item.localStart} has changes</a>);
              if (!cell.editable) return <td key={period}><div className={className}><MenuName format={cell.menu.format} name={cell.menu.name} />
                <span className="mt">{cellMeta(cell)}</span>{subs}</div></td>;
              if (subs.length) return <td key={period}><div className={`${className} has-sub`}>
                <a className="mc-cover" href="#" onClick={event => { event.preventDefault(); open(); }} aria-label={`${label}: ${cell.menu.name}, change the menu`}>
                  <MenuName format={cell.menu.format} name={cell.menu.name} /></a><span className="mt">{cellMeta(cell)}</span>{subs}</div></td>;
              return <td key={period}><a className={className} href="#" onClick={event => { event.preventDefault(); open(); }} aria-label={`${label}: ${cell.menu.name}, change the menu`}>
                <MenuName format={cell.menu.format} name={cell.menu.name} /><span className="mt">{cellMeta(cell)}</span></a></td>;
            })}
          </tr>;
        })}</tbody>
      </table></div></section>
    </>}
    {picking && plan && <PickerDialog restaurant={restaurant} voyage={voyage} plan={plan} library={library} picking={picking} navigate={navigate}
      onAuthenticationRequired={onAuthenticationRequired} onClose={() => setPicking(null)}
      onSaved={message => { setPicking(null); setDone({ message }); setFresh([`${picking.date}:${picking.meal}`]); void load(); }} />}
  </>;
}

function PickerDialog({ restaurant, voyage, plan, library, picking, navigate, onAuthenticationRequired, onClose, onSaved }: {
  restaurant: Restaurant; voyage: Voyage; plan: Plan; library: MenuSummary[]; picking: { date: string; meal: MealPeriod; cell: Cell };
  navigate: Navigate; onAuthenticationRequired: () => void; onClose: () => void; onSaved: (message: string) => void;
}) {
  const { date, meal, cell } = picking;
  const options = library.filter(menu => menu.mealPeriod === meal);
  const [choice, setChoice] = useState(cell.menu?.id ?? '');
  const [note, setNote] = useState(cell.note ?? '');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const mutation = useMutation();
  const inWindow = date <= plan.windowEnd;
  async function send(remove: boolean) {
    const noteProblem = noteError(note);
    if (!remove && !choice) { setError('Choose a menu.'); return; }
    if (!remove && noteProblem) { setError(noteProblem); return; }
    const body = remove ? { voyageId: voyage.id, date, mealPeriod: meal, expectedRevision: cell.revision }
      : { voyageId: voyage.id, date, mealPeriod: meal, menuId: choice, note: note.trim() || null, expectedRevision: cell.revision };
    const path = `/dining/restaurants/${restaurant.id}/menu-plan/cells${remove ? '/remove' : ''}`;
    setPending(true); setError('');
    try {
      await staffApi(path, remove ? 'POST' : 'PUT', { ...body, mutationId: mutation(JSON.stringify({ path, body })) });
      const name = options.find(item => item.id === choice)?.name;
      onSaved(remove ? `${mealLabel(meal)} on ${formatDay(date)} is not set.` : `${name} set for ${lower(meal)} on ${formatDay(date)}.`);
    } catch (problem) {
      authCheck(problem, onAuthenticationRequired);
      setError(isCode(problem, 'MEAL_SERVED') ? 'Nothing was saved. This meal was served, so its menu can no longer change.'
        : isCode(problem, 'REVISION_CONFLICT') ? 'Nothing was saved. Another staff member changed this date. Close this window to see the latest plan.'
        : isCode(problem, 'MENU_HAS_NO_FILE') ? 'Nothing was saved. This file menu has no published file yet.'
        : `Nothing was saved. ${errorMessage(problem)}`);
    } finally { setPending(false); }
  }
  return <AccountActionDialog title={`${mealLabel(meal)} menu for ${formatDay(date)}`} pending={pending} onDismiss={onClose} className="m3-dialog">
    <p id="account-action-description">{inWindow ? 'Passengers see the change at once.' : `Passengers see it from ${formatDay(addDays(date, -2))}.`}</p>
    {error && <p className="field-error" role="alert">{error}</p>}
    {options.length === 0 ? <p>No {lower(meal)} menus in the library yet.</p>
      : <fieldset style={{ margin: 0 }} disabled={pending}><legend>{mealLabel(meal)} menus in the library</legend>
        <ul className="pick">{options.map(menu => {
          const others = menu.plannedDates.filter(item => item !== date);
          const noFile = menu.format === 'FILE' && menu.file?.status !== 'PASSED';
          return <li key={menu.id}><label className={noFile ? 'radio-card is-disabled' : 'radio-card'}>
            <input type="radio" name="menu-pick" value={menu.id} checked={choice === menu.id} disabled={noFile} onChange={() => setChoice(menu.id)} />
            <span>{menu.name}<small>{noFile ? 'No published file yet' : `${menuMeta(menu)}${others.length ? ` · also on ${dateList(others)}` : ''}`}</small></span>
          </label></li>;
        })}</ul></fieldset>}
    <p style={{ marginTop: '.75rem' }}><a href={`#/restaurants/${restaurant.id}/menus/new?meal=${meal}&voyage=${voyage.id}`}
      onClick={event => { event.preventDefault(); onClose(); navigate(`#/restaurants/${restaurant.id}/menus/new?meal=${meal}&voyage=${voyage.id}`); }}>New {lower(meal)} menu</a></p>
    <label htmlFor="pick-note" style={{ marginTop: '1rem' }}>Menu note <span className="label-note">(optional)</span></label>
    <input id="pick-note" value={note} disabled={pending} placeholder="For example, the grill station closes early" onChange={event => setNote(event.target.value)} />
    <div className="dlg-actions">
      {cell.menu && <button type="button" className="secondary dlg-remove" disabled={pending} onClick={() => void send(true)}>Remove from {formatDay(date)}</button>}
      <button type="button" className="secondary" disabled={pending} onClick={onClose}>Cancel</button>
      <button type="button" disabled={pending || options.length === 0} onClick={() => void send(false)} data-initial-focus>{pending ? 'Saving…' : 'Set menu'}</button>
    </div>
  </AccountActionDialog>;
}

function changedLabel(menu: MenuSummary, timezone: string) {
  const today = shipToday(timezone);
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', { timeZone: timezone, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
    .formatToParts(new Date(menu.updatedAt)).map(part => [part.type, part.value]));
  const date = `${parts.year}-${parts.month}-${parts.day}`;
  const when = date === today ? `Today ${parts.hour}:${parts.minute}` : formatDay(date).split(' ').slice(1).join(' ');
  return `${when} by ${menu.updatedByName}`;
}

function Library({ restaurant, voyage, notice, navigate, onAuthenticationRequired }: Common & { restaurant: Restaurant; voyage: Voyage | null; notice: Notice | null }) {
  const [items, setItems] = useState<MenuSummary[] | null>(null);
  const [feedback, setFeedback] = useState<Feedback>(null);
  useEffect(() => {
    let active = true;
    staffApi(`/dining/restaurants/${restaurant.id}/menus${voyage ? `?voyageId=${voyage.id}` : ''}`).then(body => { if (active) setItems(body.items); })
      .catch(error => { if (!active) return; authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); });
    return () => { active = false; };
  }, [restaurant.id, voyage, onAuthenticationRequired]);
  const timezone = voyage?.shipTimezone ?? 'UTC';
  const newHash = `#/restaurants/${restaurant.id}/menus/new${voyage ? `?voyage=${voyage.id}` : ''}`;
  return <>
    <DoneNotice notice={notice} />
    <div className="tab-head"><div><h2>Menu library</h2><p>Menus stay in the library across voyages. Saving a menu shows nothing to passengers until a date uses it.</p></div>
      <div className="acts"><button type="button" onClick={() => navigate(newHash)}>New menu</button></div></div>
    <DiningFeedback feedback={feedback} />
    {!items ? <Loading label="Loading the library…" /> : items.length === 0 ? <div className="empty-card"><h2>No menus yet</h2><p>Use New menu to add the first menu.</p></div>
      : <section className="panel" style={{ padding: '6px 0' }}><div className="table-scroll"><table className="lib">
        <thead><tr><th scope="col">Menu</th><th scope="col">Planned dates</th><th scope="col">Last changed</th><th scope="col"><span className="sr-only">Edit</span></th></tr></thead>
        <tbody>{mealPeriods.flatMap(period => {
          const group = items.filter(item => item.mealPeriod === period);
          if (group.length === 0) return [];
          const unplanned = group.filter(item => item.plannedDates.length === 0 && item.otherVoyageDateCount === 0).length;
          return [<tr className="lib-group" key={period}><th colSpan={4}>{mealLabel(period)} · {group.length} {group.length === 1 ? 'menu' : 'menus'}{unplanned ? `, ${unplanned} not planned` : ''}</th></tr>,
            ...group.map(item => <tr key={item.id}>
              <th scope="row"><span className="lname">{item.format === 'FILE' && <span className="ftype" title="File menu"><Icon name="file" /></span>}{item.name}</span><small>{menuMeta(item)}</small></th>
              <td>{item.plannedDates.length ? <span className="dplain">{dateList(item.plannedDates)}</span> : item.otherVoyageDateCount ? null : <span className="dnone">Not planned</span>}
                {item.otherVoyageDateCount > 0 && <small className="dmore">{item.plannedDates.length ? '+ ' : ''}{item.otherVoyageDateCount} {item.otherVoyageDateCount === 1 ? 'date' : 'dates'} on other voyages</small>}</td>
              <td><small style={{ display: 'inline' }}>{changedLabel(item, timezone)}</small></td>
              <td><button type="button" className="secondary compact" aria-label={`Edit ${item.name}`}
                onClick={() => navigate(`#/restaurants/${restaurant.id}/menus/${item.id}${voyage ? `?voyage=${voyage.id}` : ''}`)}>Edit</button></td>
            </tr>)];
        })}</tbody>
      </table></div></section>}
  </>;
}

function PermanentMenu({ restaurant, notice, onAuthenticationRequired }: Common & { restaurant: Restaurant; voyage: Voyage | null; notice: Notice | null }) {
  const [menu, setMenu] = useState<Permanent | null>(null);
  const [sections, setSections] = useState<Section[]>([]);
  const [errors, setErrors] = useState<EditorErrors>({});
  const [feedback, setFeedback] = useState<Feedback>(notice ? { tone: 'success', message: notice.message } : null);
  const [pending, setPending] = useState(false);
  const [version, setVersion] = useState(0);
  const mutation = useMutation();
  const load = useCallback(async () => {
    const body: Permanent = await staffApi(`/dining/restaurants/${restaurant.id}/permanent-menu`);
    setMenu(body); setSections(body.sections); setVersion(value => value + 1);
  }, [restaurant.id]);
  useEffect(() => {
    let active = true;
    staffApi(`/dining/restaurants/${restaurant.id}/permanent-menu`).then((body: Permanent) => {
      if (!active) return;
      setMenu(body); setSections(body.sections); setVersion(value => value + 1);
    }, error => { if (!active) return; authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); });
    return () => { active = false; };
  }, [restaurant.id, onAuthenticationRequired]);
  async function publish() {
    if (!menu || pending) return;
    const found = sectionErrors(sections, true);
    setErrors(found);
    if (Object.keys(found).length) { setFeedback({ tone: 'error', message: 'Nothing was published. Correct the marked fields.' }); return; }
    const body = { expectedRevision: menu.revision, sections: cleanSections(sections, true) };
    setPending(true); setFeedback(null);
    try {
      await staffApi(`/dining/restaurants/${restaurant.id}/permanent-menu`, 'PUT', { ...body, mutationId: mutation(JSON.stringify(body)) });
      await load();
      setFeedback({ tone: 'success', message: 'Permanent menu published. Passengers see the change at once.' });
    } catch (error) {
      authCheck(error, onAuthenticationRequired);
      if (isCode(error, 'REVISION_CONFLICT')) { await load(); setFeedback({ tone: 'warning', message: 'Nothing was published. Another staff member changed the permanent menu. The page now shows their version.' }); }
      else setFeedback({ tone: 'error', message: `Nothing was published. ${errorMessage(error)}` });
    } finally { setPending(false); }
  }
  return <>
    <div className="tab-head"><div><h2>Permanent menu</h2><p>Dishes served every day. Under a planned menu, passengers see them as “Available every day”. Each section shows at the meals you select.</p></div></div>
    <DiningFeedback feedback={feedback} />
    {!menu ? <Loading label="Loading the permanent menu…" /> : <>
      <section className="panel"><div className="panel-head"><div><h2>Sections</h2></div></div>
        {sections.length === 0 && <p className="hint">The permanent menu is empty. Add a section to start.</p>}
        <SectionsEditor key={version} sections={sections} onChange={setSections} permanent errors={errors} disabled={pending} />
      </section>
      <div className="sticky-actions">
        <button type="button" className="compact" disabled={pending} onClick={() => void publish()}>{pending ? 'Publishing…' : 'Publish changes'}</button>
        <button type="button" className="secondary compact" disabled={pending} onClick={() => { setSections(menu.sections); setErrors({}); setVersion(value => value + 1); }}>Cancel</button>
      </div>
    </>}
  </>;
}

async function uploadMenuFile(menuId: string, file: File, mutationId: string): Promise<FileSummary> {
  const csrf = await fetch('/api/v1/staff/auth/csrf', { cache: 'no-store', signal: AbortSignal.timeout(15000) });
  if (!csrf.ok) throw new StaffApiError('SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.', csrf.status);
  const token = await csrf.json();
  const form = new FormData();
  form.append('mutationId', mutationId);
  form.append('file', file);
  const response = await fetch(`/api/v1/staff/dining/menus/${menuId}/file`, { method: 'POST', body: form, cache: 'no-store',
    headers: { 'X-CSRF-TOKEN': token.token }, signal: AbortSignal.timeout(60000) });
  const result = await response.json().catch(() => ({}));
  if (!response.ok) throw new StaffApiError(result.code ?? 'SERVICE_UNAVAILABLE', result.message ?? 'The upload failed. Try again.', response.status);
  return result;
}
function localFileProblem(file: File) {
  if (file.size > LIMITS.fileBytes) return failureText.TOO_LARGE;
  if (!/\.(pdf|png|jpe?g)$/i.test(file.name)) return failureText.UNSUPPORTED_TYPE;
  return '';
}

/** New menu and Edit menu pages (D-01, D-02). */
export function MenuEditor({ route, navigate, onAuthenticationRequired, listName }: Common & { route: Extract<DiningRoute, { view: 'menu-new' | 'menu-edit' }> }) {
  const { restaurant, voyages, state } = useRestaurant(route.restaurantId, onAuthenticationRequired);
  const voyage = pickVoyage(voyages, route.voyageId);
  const editing = route.view === 'menu-edit';
  const [menu, setMenu] = useState<Menu | null>(null);
  const [missing, setMissing] = useState(false);
  const [name, setName] = useState('');
  const [meal, setMeal] = useState<MealPeriod>(route.view === 'menu-new' ? route.meal ?? 'DINNER' : 'DINNER');
  const [format, setFormat] = useState<MenuFormat>('DISHES');
  const [sections, setSections] = useState<Section[]>([{ name: '', dishes: [{ name: '', description: '' }] }]);
  const [note, setNote] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [errors, setErrors] = useState<EditorErrors>({});
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const [confirm, setConfirm] = useState<'publish' | 'delete' | null>(null);
  const [permanent, setPermanent] = useState<Permanent | null>(null);
  const [version, setVersion] = useState(0);
  const mutation = useMutation();
  const summary = useRef<HTMLDivElement>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const menuId = route.view === 'menu-edit' ? route.menuId : null;
  const libraryHash = menusHash(route.restaurantId, 'library', voyage?.id);

  const voyageId = voyage?.id;
  const menuPath = menuId ? `/dining/menus/${menuId}${voyageId ? `?voyageId=${voyageId}` : ''}` : null;
  async function load() {
    if (!menuPath) return null;
    const body: Menu = await staffApi(menuPath);
    setMenu(body);
    return body;
  }
  useEffect(() => {
    if (state !== 'ready') return;
    let active = true;
    staffApi(`/dining/restaurants/${route.restaurantId}/permanent-menu`).then(body => { if (active) setPermanent(body); }).catch(() => undefined);
    if (menuPath) {
      staffApi(menuPath).then((body: Menu) => {
        if (!active) return;
        setMenu(body);
        setName(body.name); setMeal(body.mealPeriod); setFormat(body.format); setSections(body.sections); setNote(body.note ?? ''); setVersion(value => value + 1);
      }).catch(error => { if (!active) return; authCheck(error, onAuthenticationRequired); if (error instanceof StaffApiError && error.status === 404) setMissing(true); else setFeedback({ tone: 'error', message: errorMessage(error) }); })
        .finally(() => { if (active) title.current?.focus(); });
    } else window.setTimeout(() => title.current?.focus(), 0);
    return () => { active = false; };
  }, [state, menuPath, route.restaurantId, onAuthenticationRequired]);
  // While a file check runs, read the status every 2 seconds.
  const checking = menu?.pendingFile?.status === 'CHECKING';
  const pendingId = menu?.pendingFile?.id;
  useEffect(() => {
    if (!checking || !menuPath) return;
    const timer = window.setInterval(() => {
      staffApi(menuPath).then((body: Menu) => {
        setMenu(body);
        if (body.pendingFile?.status !== 'CHECKING') {
          if (body.lastFailedFile && body.lastFailedFile.id === pendingId) {
            setFeedback({ tone: 'error', message: 'The new file was not published.', details: [`${failureText[body.lastFailedFile.failureReason ?? ''] ?? 'The file did not pass the checks.'}${body.file ? ` Passengers still see the earlier file, ${body.file.originalName}.` : ''}`] });
          } else if (body.file?.id === pendingId) {
            setFeedback({ tone: 'success', message: `New file published. Every date that uses ${body.name} shows it.` });
          }
        }
      }).catch(() => undefined);
    }, 2000);
    return () => window.clearInterval(timer);
  }, [checking, menuPath, pendingId]);

  const inUse = (menu?.usage.length ?? 0) > 0;
  const thisVoyage = menu?.usage.filter(item => item.voyageId === voyage?.id) ?? [];
  const otherCount = (menu?.usage.length ?? 0) - thisVoyage.length;
  function validate(): boolean {
    const found: EditorErrors = {};
    const nameProblem = menuNameError(name);
    if (nameProblem) found['menu-name'] = nameProblem;
    const noteProblem = noteError(note);
    if (noteProblem) found['menu-note'] = noteProblem;
    if (format === 'DISHES') Object.assign(found, sectionErrors(sections, false));
    if (!editing && format === 'FILE') {
      if (!file) found['menu-file'] = 'Choose a PDF, PNG or JPEG file.';
      else if (localFileProblem(file)) found['menu-file'] = localFileProblem(file);
    }
    setErrors(found);
    if (Object.keys(found).length) {
      setFeedback({ tone: 'error', message: 'Nothing was saved. Correct the marked fields.' });
      window.setTimeout(() => summary.current?.focus(), 0);
      return false;
    }
    return true;
  }
  function problem(error: unknown, verb = 'saved') {
    authCheck(error, onAuthenticationRequired);
    if (isCode(error, 'MENU_NAME_TAKEN')) { setErrors({ 'menu-name': `A menu named “${name.trim()}” is already in the library.` }); setFeedback({ tone: 'error', message: `Nothing was ${verb}. Correct the marked fields.` }); }
    else if (isCode(error, 'MENU_IN_USE')) setFeedback({ tone: 'error', message: `Nothing was ${verb}. A current or future date, or a session, uses this menu.` });
    else if (isCode(error, 'REVISION_CONFLICT')) setFeedback({ tone: 'warning', message: `Nothing was ${verb}. Another staff member changed this menu. Reload the page to see their version.` });
    else if (isDenied(error)) setFeedback({ tone: 'error', message: `Nothing was ${verb}. You do not have permission to manage menus here.` });
    else setFeedback({ tone: 'error', message: `Nothing was ${verb}. ${errorMessage(error)}` });
    window.setTimeout(() => summary.current?.focus(), 0);
  }
  async function create() {
    if (pending || !validate()) return;
    const body = { name: name.trim(), mealPeriod: meal, format, note: note.trim() || null, ...(format === 'DISHES' ? { sections: cleanSections(sections, false) } : {}) };
    setPending(true); setFeedback(null);
    try {
      const saved: Menu = await staffApi(`/dining/restaurants/${route.restaurantId}/menus`, 'POST', { ...body, mutationId: mutation(JSON.stringify(body)) });
      if (format === 'FILE' && file) {
        try { await uploadMenuFile(saved.id, file, crypto.randomUUID()); }
        catch (error) {
          authCheck(error, onAuthenticationRequired);
          navigate(`#/restaurants/${route.restaurantId}/menus/${saved.id}${voyage ? `?voyage=${voyage.id}` : ''}`, `${saved.name} saved to the library. The file upload failed: ${errorMessage(error)}`);
          return;
        }
        navigate(`#/restaurants/${route.restaurantId}/menus/${saved.id}${voyage ? `?voyage=${voyage.id}` : ''}`, `${saved.name} saved to the library. The file is being checked.`);
        return;
      }
      navigate(libraryHash, `${saved.name} saved to the library. Choose it for a date in the menu plan to show it to passengers.`);
    } catch (error) { problem(error); } finally { setPending(false); }
  }
  async function publish(noteOnly = false, clearNote = false) {
    if (!menu || pending) return;
    if (!noteOnly && !validate()) return;
    const nextNote = clearNote ? null : note.trim() || null;
    const body = { expectedRevision: menu.revision, name: noteOnly ? menu.name : name.trim(), mealPeriod: noteOnly ? menu.mealPeriod : meal, note: nextNote,
      ...(menu.format === 'DISHES' ? { sections: noteOnly ? menu.sections : cleanSections(sections, false) } : {}) };
    setPending(true); setFeedback(null); setConfirm(null);
    try {
      const saved: Menu = await staffApi(`/dining/menus/${menu.id}`, 'PUT', { ...body, mutationId: mutation(JSON.stringify(body)) });
      if (noteOnly) {
        await load();
        setNote(saved.note ?? '');
        setFeedback({ tone: 'success', message: clearNote ? 'Menu note removed.' : `Menu note published. It shows on every date that uses ${saved.name}.` });
      } else navigate(libraryHash, `${saved.name} published. ${thisVoyage.length ? `${dateList(thisVoyage.map(item => item.date))} ${thisVoyage.length === 1 ? 'shows' : 'show'} the change.` : ''}`.trim());
    } catch (error) { problem(error, 'published'); } finally { setPending(false); }
  }
  async function remove() {
    if (!menu || pending) return;
    const body = { expectedRevision: menu.revision };
    setPending(true); setFeedback(null);
    try {
      await staffApi(`/dining/menus/${menu.id}/delete`, 'POST', { ...body, mutationId: mutation(`delete:${menu.id}:${menu.revision}`) });
      navigate(libraryHash, `${menu.name} deleted.`);
    } catch (error) { setConfirm(null); problem(error, 'deleted'); } finally { setPending(false); }
  }
  async function replace(next: File) {
    if (!menu || pending) return;
    const local = localFileProblem(next);
    if (local) { setFeedback({ tone: 'error', message: 'The new file was not published.', details: [local] }); return; }
    setPending(true); setFeedback(null);
    try { await uploadMenuFile(menu.id, next, crypto.randomUUID()); await load(); }
    catch (error) { authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: 'The new file was not published.', details: [isCode(error, 'FILE_CHECK_RUNNING') ? 'Another file is being checked. Wait for the result.' : errorMessage(error)] }); }
    finally { setPending(false); }
  }
  async function cancelCheck(fileId: string) {
    setPending(true);
    try { await staffApi(`/dining/menu-files/${fileId}/cancel`, 'POST', { mutationId: crypto.randomUUID() }); await load(); setFeedback({ tone: 'info', message: 'The check was cancelled. Passengers still see the earlier file.' }); }
    catch (error) { authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); }
    finally { setPending(false); }
  }

  const everyDay = permanent?.sections.filter(section => section.meals?.includes(meal)).flatMap(section => section.dishes) ?? [];
  const heading = editing ? menu?.name ?? 'Menu' : 'New menu';
  const ready = state === 'ready' && restaurant && (!editing || menu) && !missing;
  return <section aria-busy={state === 'loading' || pending} className="account-workspace">
    <Breadcrumb listName={listName} restaurant={restaurant} voyageId={voyage?.id} trail={[{ label: 'Menu library', href: libraryHash }, { label: heading }]} />
    <div className="editor">
      <h1 ref={title} tabIndex={-1}>{heading}</h1>
      <p className="editor-meta"><span>{mealLabel(meal)} menu</span></p>
      {inUse && <p className="used-banner" id="used-banner"><Icon name="eye" /><span>Used on {[thisVoyage.length ? dateList(thisVoyage.map(item => item.date)) : '',
        otherCount ? `${otherCount} ${otherCount === 1 ? 'date' : 'dates'} on other voyages` : ''].filter(Boolean).join(' and ')}.</span></p>}
      <DiningFeedback feedback={feedback} summaryRef={summary} />
      {state === 'loading' && <Loading label="Loading the menu…" />}
      <StateMessage state={state} restaurant={restaurant} />
      {missing && <p>This menu does not exist. <a href={libraryHash}>Return to the library</a>.</p>}
      {ready && <>
        <section className="panel"><div className="field-grid menu-head-grid">
          <div><label htmlFor="menu-name">Menu name</label>
            <input id="menu-name" value={name} disabled={pending} aria-invalid={errors['menu-name'] ? true : undefined} aria-describedby="menu-name-hint"
              onChange={event => setName(event.target.value)} />
            <p className="hint" id="menu-name-hint">The theme passengers see, up to 80 characters.</p>
            {errors['menu-name'] && <p className="field-error">{errors['menu-name']}</p>}</div>
          <div><label htmlFor="menu-meal">Meal</label>
            <select id="menu-meal" value={meal} disabled={pending || inUse || (menu?.sessionsWithChanges.length ?? 0) > 0} onChange={event => setMeal(event.target.value as MealPeriod)}>
              {mealPeriods.map(period => <option key={period} value={period}>{mealLabel(period)}</option>)}</select>
            {inUse && <p className="hint">The meal can’t change while dates use this menu.</p>}</div>
        </div></section>
        <section className="panel"><fieldset style={{ margin: 0 }} disabled={pending || editing}><legend>Format</legend>
          <div className="format-row">
            <label className="radio-card"><input type="radio" name="format" checked={format === 'DISHES'} onChange={() => setFormat('DISHES')} /><span>Dishes</span></label>
            <label className="radio-card"><input type="radio" name="format" checked={format === 'FILE'} onChange={() => setFormat('FILE')} /><span>PDF or image file</span></label>
          </div>
          {editing && <p className="hint" style={{ marginTop: '.75rem' }}>The format of a saved menu can’t change. Make a new menu for the other format.</p>}
        </fieldset></section>
        {format === 'DISHES' ? <section className="panel"><div className="panel-head"><div><h2>Sections and dishes</h2></div></div>
          <SectionsEditor key={version} sections={sections} onChange={setSections} errors={errors} disabled={pending} />
          <div className="msec locked"><div className="locked-head"><h3><Icon name="repeat" />Available every day</h3>
            <a href={menusHash(route.restaurantId, 'permanent', voyage?.id)}>Edit permanent menu</a></div>
            {everyDay.length ? <ul className="locked-list">{everyDay.map((dish, index) => <li key={index}>{dish.name}</li>)}</ul>
              : <p className="hint" style={{ margin: '8px 0 6px' }}>The permanent menu has nothing for {lower(meal)}.</p>}</div>
        </section>
          : <FilePanel menu={menu} file={file} onChoose={setFile} error={errors['menu-file']} pending={pending}
            onReplace={next => void replace(next)} onCancelCheck={fileId => void cancelCheck(fileId)} />}
        <section className="panel">
          <label htmlFor="menu-note">Menu note</label>
          <textarea id="menu-note" rows={2} value={note} disabled={pending} aria-describedby="menu-note-hint" aria-invalid={errors['menu-note'] ? true : undefined}
            onChange={event => setNote(event.target.value)} />
          <p className="hint" id="menu-note-hint">Optional. Passengers see it as “Note from the restaurant” on every date that uses this menu.</p>
          {errors['menu-note'] && <p className="field-error">{errors['menu-note']}</p>}
          {editing && menu?.format === 'FILE' && <div className="sticky-actions" style={{ marginTop: '1rem' }}>
            <button type="button" className="compact" disabled={pending || Boolean(noteError(note))} onClick={() => void publish(true)}>Publish note</button>
            {menu.note && <button type="button" className="text-button" disabled={pending} onClick={() => void publish(true, true)}>Remove note</button>}
          </div>}
        </section>
        <div className="sticky-actions">
          {!editing ? <button type="button" className="compact" disabled={pending} onClick={() => void create()}>{pending ? 'Saving…' : 'Save to library'}</button>
            : menu?.format === 'DISHES' && <button type="button" className="compact" disabled={pending} onClick={() => { if (validate()) { if (inUse || (menu?.sessionsWithChanges.length ?? 0) > 0) setConfirm('publish'); else void publish(); } }}>Publish changes</button>}
          <button type="button" className="secondary compact" disabled={pending} onClick={() => navigate(libraryHash)}>{editing && menu?.format === 'FILE' ? 'Back to library' : 'Cancel'}</button>
          {editing && menu && (menu.deletable
            ? <button type="button" className="secondary compact del-menu danger-text" disabled={pending} onClick={() => setConfirm('delete')}>Delete menu</button>
            : <button type="button" className="secondary compact del-menu" aria-disabled="true" aria-describedby={inUse ? 'used-banner' : undefined}>In use, cannot delete</button>)}
        </div>
      </>}
    </div>
    {confirm === 'publish' && menu && <AccountActionDialog title={`Publish changes to ${menu.name}?`} pending={pending} onDismiss={() => setConfirm(null)} className="m3-dialog">
      <p id="account-action-description">These {lower(menu.mealPeriod)}s change:</p>
      <ul className="publish-dates">{menu.usage.map((item, index) => {
        const sessions = menu.sessionsWithChanges.filter(session => session.date === item.date);
        return <li key={index}><b>{formatDay(item.date)}</b>, {item.voyageId === voyage?.id ? 'this voyage' : item.voyageName}.
          {item.voyageId === voyage?.id && item.date <= addDays(shipToday(voyage.shipTimezone), 2) ? ' Passengers see the change at once.' : ''}
          {sessions.map(session => <span className="conflict" key={session.sessionId}>{mealLabel(menu.mealPeriod)} {session.localStart} keeps its own changes, so some of your edits may not show there.</span>)}
        </li>;
      })}</ul>
      <p className="audit-line"><Icon name="history" /><span>Past {lower(menu.mealPeriod)}s keep the menu as it was served.</span></p>
      <div className="dlg-actions">
        <button type="button" className="secondary" disabled={pending} onClick={() => setConfirm(null)}>Cancel</button>
        <button type="button" disabled={pending} onClick={() => void publish()} data-initial-focus>{pending ? 'Publishing…' : 'Publish changes'}</button>
      </div>
    </AccountActionDialog>}
    {confirm === 'delete' && menu && <AccountActionDialog title={`Delete ${menu.name}?`} pending={pending} onDismiss={() => setConfirm(null)} className="m3-dialog">
      <p id="account-action-description">The menu leaves the library. Deleting cannot be undone. Past dates keep the menu as it was served.</p>
      <div className="dlg-actions">
        <button type="button" className="secondary" disabled={pending} onClick={() => setConfirm(null)} data-initial-focus>Cancel</button>
        <button type="button" className="danger" disabled={pending} onClick={() => void remove()}>{pending ? 'Deleting…' : 'Delete menu'}</button>
      </div>
    </AccountActionDialog>}
  </section>;
}

function FileCard({ file, tone, children, label }: { file: FileSummary; tone?: 'pending' | 'bad'; children?: ReactNode; label: ReactNode }) {
  return <div className={['file-card', tone].filter(Boolean).join(' ')}>
    <span className="thumb">{file.detectedType ?? (/\.pdf$/i.test(file.originalName) ? 'PDF' : 'IMG')}</span>
    <span className="fn">{file.originalName}</span>
    {label}
    {children && <span className="fa">{children}</span>}
  </div>;
}
function FilePanel({ menu, file, onChoose, error, pending, onReplace, onCancelCheck }: {
  menu: Menu | null; file: File | null; onChoose: (file: File | null) => void; error?: string; pending: boolean;
  onReplace: (file: File) => void; onCancelCheck: (fileId: string) => void;
}) {
  const input = useRef<HTMLInputElement>(null);
  const published = menu?.file?.status === 'PASSED' ? menu.file : null;
  const pendingFile = menu?.pendingFile?.status === 'CHECKING' ? menu.pendingFile : null;
  const failed = !pendingFile ? menu?.lastFailedFile ?? null : null;
  const chooser = (label: string) => <>
    <input ref={input} type="file" id="menu-file" className="sr-only" accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg"
      onChange={event => { const next = event.target.files?.[0] ?? null; event.target.value = ''; if (!next) return; if (menu) onReplace(next); else onChoose(next); }} />
    <button type="button" className="secondary compact" disabled={pending} onClick={() => input.current?.click()}>{label}</button>
  </>;
  const limits = <><p>PDF, PNG or JPEG, up to 5 MB</p><p>PDFs up to 10 pages · images up to 4000 px on the long side</p></>;
  if (!menu) return <section className="panel"><h2>Menu file</h2>
    {file ? <div className="file-card"><span className="thumb">{/\.pdf$/i.test(file.name) ? 'PDF' : 'IMG'}</span><span className="fn">{file.name}</span>
      <span className="fm">{fileSize(file.size)} · checked after you save</span><span className="fa">{chooser('Choose another file')}</span></div>
      : <div className="drop">{limits}{chooser('Choose file')}</div>}
    {error && <p className="field-error">{error}</p>}
  </section>;
  return <section className="panel"><h2>Menu file</h2>
    <div className="swap">
      <div className="swap-slot"><p className="slot-label">What passengers see</p>
        {published ? <FileCard file={published} label={<><span className="fm">{[published.detectedType, fileSize(published.sizeBytes), published.pages ? `${published.pages} ${published.pages === 1 ? 'page' : 'pages'}` : ''].filter(Boolean).join(', ')}</span>
          <span className="fm">Published {formatDay(published.createdAt.slice(0, 10)).split(' ').slice(1).join(' ')} by {published.createdByName}</span></>}>
          <a className="secondary compact button-link" href={`/api/v1/staff/dining/menu-files/${published.id}`} target="_blank" rel="noopener noreferrer">Open{' '}<span className="sr-only">{published.originalName} (opens in a new tab)</span></a>
        </FileCard> : <p className="hint">No file is published yet. Passengers see nothing for this menu until a file passes the checks.</p>}
      </div>
      <div className="swap-slot"><p className="slot-label">{published ? 'Replacement' : 'New file'}</p>
        {pendingFile ? <FileCard file={pendingFile} tone="pending" label={<span className="fm checking" role="status"><span className="track is-indeterminate" aria-hidden="true"><i /></span><span>Checking the file</span></span>}>
          <button type="button" className="secondary compact" disabled={pending} onClick={() => onCancelCheck(pendingFile.id)}>Cancel</button></FileCard>
          : failed ? <FileCard file={failed} tone="bad" label={<span className="fm" role="status">{failureText[failed.failureReason ?? ''] ?? 'Did not pass the checks'}</span>}>{chooser('Choose another file')}</FileCard>
          : <div className="drop" style={{ marginTop: 0 }}><p><b>{published ? 'Replace with a new file' : 'Upload the menu file'}</b></p>{limits}{chooser('Choose file')}</div>}
      </div>
    </div>
  </section>;
}

/** Apply a rotation (D-01 contract Decision 5). */
export function Rotation({ route, navigate, onAuthenticationRequired, listName }: Common & { route: Extract<DiningRoute, { view: 'rotation' }> }) {
  const { restaurant, voyages, state } = useRestaurant(route.restaurantId, onAuthenticationRequired);
  const voyage = pickVoyage(voyages, route.voyageId);
  const [library, setLibrary] = useState<MenuSummary[]>([]);
  const [meal, setMeal] = useState<MealPeriod>('DINNER');
  const [start, setStart] = useState('');
  const [order, setOrder] = useState<string[]>([]);
  const [adding, setAdding] = useState('');
  const [review, setReview] = useState<RotationItem[] | null>(null);
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const mutation = useMutation();
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (state !== 'ready' || !voyage) return;
    let active = true;
    staffApi(`/dining/restaurants/${route.restaurantId}/menus?voyageId=${voyage.id}`).then(body => { if (active) setLibrary(body.items); }).catch(error => authCheck(error, onAuthenticationRequired));
    window.setTimeout(() => title.current?.focus(), 0);
    return () => { active = false; };
  }, [state, voyage, route.restaurantId, onAuthenticationRequired]);
  const startDate = start || voyage?.startDate || '';
  const options = library.filter(menu => menu.mealPeriod === meal && (menu.format === 'DISHES' || menu.file?.status === 'PASSED'));
  const nameOf = (id: string) => library.find(menu => menu.id === id)?.name ?? 'Menu';
  const dates = voyage ? datesBetween(voyage.startDate, voyage.endDate) : [];
  const body = () => ({ voyageId: voyage!.id, mealPeriod: meal, startDate, menuIds: order });
  const stale = () => setReview(null);
  async function preview() {
    if (!voyage || order.length === 0) { setFeedback({ tone: 'error', message: 'Add at least one menu.' }); return; }
    setPending(true); setFeedback(null);
    try { const result = await staffApi(`/dining/restaurants/${route.restaurantId}/menu-plan/rotation-preview`, 'POST', body()); setReview(result.items); }
    catch (error) { authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); }
    finally { setPending(false); }
  }
  async function apply() {
    if (!voyage || !review) return;
    setPending(true); setFeedback(null);
    try {
      const result = await staffApi(`/dining/restaurants/${route.restaurantId}/menu-plan/rotation`, 'POST', { ...body(), mutationId: mutation(JSON.stringify(body())) });
      const items: RotationItem[] = result.items;
      const set = items.filter(item => item.result === 'SET');
      navigate(menusHash(route.restaurantId, 'plan', voyage.id), { message: `Rotation applied. ${set.length} ${lower(meal)} ${set.length === 1 ? 'date is' : 'dates are'} set.`,
        added: set.map(item => `${item.date}:${meal}`) });
    } catch (error) { authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: `Nothing was applied. ${errorMessage(error)}` }); }
    finally { setPending(false); }
  }
  const setCount = review?.filter(item => item.result === 'SET').length ?? 0;
  const skipCount = (review?.length ?? 0) - setCount;
  const planHash = menusHash(route.restaurantId, 'plan', voyage?.id);
  return <section aria-busy={state === 'loading' || pending} className="account-workspace">
    <Breadcrumb listName={listName} restaurant={restaurant} voyageId={voyage?.id} trail={[{ label: 'Menu plan', href: planHash }, { label: 'Apply a rotation' }]} />
    <div className="editor">
      <h1 ref={title} tabIndex={-1}>Apply a rotation</h1>
      {voyage && <p className="editor-meta"><span>{voyage.name} · {formatDay(voyage.startDate)} – {formatDay(voyage.endDate)}</span></p>}
      <DiningFeedback feedback={feedback} />
      {state === 'loading' && <Loading label="Loading…" />}
      <StateMessage state={state} restaurant={restaurant} />
      {state === 'ready' && voyage && <>
        <section className="panel"><div className="field-grid rotation-grid">
          <div><label htmlFor="rot-meal">Meal</label><select id="rot-meal" value={meal} disabled={pending} onChange={event => { setMeal(event.target.value as MealPeriod); setOrder([]); stale(); }}>
            {mealPeriods.map(period => <option key={period} value={period}>{mealLabel(period)}</option>)}</select></div>
          <div><label htmlFor="rot-start">Start on</label><select id="rot-start" value={startDate} disabled={pending} onChange={event => { setStart(event.target.value); stale(); }}>
            {dates.map((date, index) => <option key={date} value={date}>{formatDay(date)} (day {index + 1})</option>)}</select></div>
        </div></section>
        <section className="panel"><div className="panel-head"><div><h2>Menus in order</h2><p>The order repeats when the voyage is longer than the list.</p></div></div>
          {order.length === 0 ? <p className="hint">No menus yet. Add {lower(meal)} menus from the library in the order to serve them.</p>
            : <ol className="rot">{order.map((id, index) => <li key={`${id}-${index}`}>
              <span className="rot-move"><button type="button" className="text-button" disabled={pending || index === 0} aria-label={`Move ${nameOf(id)} up`}
                onClick={() => { const next = [...order]; [next[index - 1], next[index]] = [next[index], next[index - 1]]; setOrder(next); stale(); }}>↑</button></span>
              <span className="k">Day {index + 1}</span><span>{nameOf(id)}</span>
              <button type="button" className="text-button" disabled={pending} onClick={() => { setOrder(order.filter((_, i) => i !== index)); stale(); }}>Remove{' '}<span className="sr-only">{nameOf(id)}</span></button>
            </li>)}</ol>}
          {order.length < LIMITS.rotation && <div className="add-line rot-add" style={{ border: 0 }}>
            <label htmlFor="rot-add" className="sr-only">{mealLabel(meal)} menu to add</label>
            <select id="rot-add" value={adding} disabled={pending || options.length === 0} onChange={event => setAdding(event.target.value)}>
              <option value="">{options.length ? `Choose a ${lower(meal)} menu` : `No ${lower(meal)} menus in the library`}</option>
              {options.map(menu => <option key={menu.id} value={menu.id}>{menu.name}</option>)}</select>
            <button type="button" className="text-button" disabled={pending || !adding} onClick={() => { setOrder([...order, adding]); setAdding(''); stale(); }}>Add a {lower(meal)} menu from the library</button>
          </div>}
        </section>
        {review && <section className="panel"><div className="panel-head"><div><h2>Review</h2></div></div>
          {skipCount > 0 && <p className="review-skip"><Icon name="alert" /><span>{skipCount} {skipCount === 1 ? 'date is' : 'dates are'} skipped. See the reasons in the list.</span></p>}
          <div className="table-scroll"><table className="lib review-table">
            <thead><tr><th scope="col">Date</th><th scope="col">Menu</th><th scope="col">Result</th></tr></thead>
            <tbody>{review.map(item => <tr key={item.date}><th scope="row">{formatDay(item.date)}</th><td>{item.menuName}</td>
              <td>{item.result === 'SET' ? <span className="result add"><Icon name="check" /><span>Will be set</span></span>
                : <span className="result skip"><Icon name="alert" /><span>Skipped<small>{item.reason}</small></span></span>}</td></tr>)}</tbody>
          </table></div></section>}
        <div className="sticky-actions">
          {review ? <button type="button" className="compact" disabled={pending || setCount === 0} onClick={() => void apply()}>{pending ? 'Applying…' : setCount === 0 ? 'No dates to set' : `Apply to ${setCount} ${setCount === 1 ? 'date' : 'dates'}`}</button>
            : <button type="button" className="compact" disabled={pending || order.length === 0} onClick={() => void preview()}>{pending ? 'Checking…' : 'Review'}</button>}
          <button type="button" className="secondary compact" disabled={pending} onClick={() => navigate(planHash)}>Cancel</button>
        </div>
      </>}
    </div>
  </section>;
}

/** Menu for one session (D-01 contract Decision 7). */
export function SessionMenuPage({ route, navigate, onAuthenticationRequired, listName }: Common & { route: Extract<DiningRoute, { view: 'session-menu' }> }) {
  const { restaurant, voyages, state } = useRestaurant(route.restaurantId, onAuthenticationRequired);
  const voyage = pickVoyage(voyages, route.voyageId);
  const [data, setData] = useState<SessionMenu | null>(null);
  const [library, setLibrary] = useState<MenuSummary[]>([]);
  const [mode, setMode] = useState<SessionMode>('PLANNED');
  const [menuId, setMenuId] = useState('');
  const [changes, setChanges] = useState<Change[]>([]);
  const [note, setNote] = useState('');
  const [editing, setEditing] = useState<string | null>(null);
  const [adding, setAdding] = useState<{ sectionId: string; name: string; description: string } | null>(null);
  const [open, setOpen] = useState<Set<string>>(new Set());
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const [missing, setMissing] = useState(false);
  const mutation = useMutation();
  const title = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    if (state !== 'ready') return;
    let active = true;
    Promise.all([staffApi(`/dining/sessions/${route.sessionId}/menu`), staffApi(`/dining/restaurants/${route.restaurantId}/menus${voyage ? `?voyageId=${voyage.id}` : ''}`)])
      .then(([body, list]: [SessionMenu, { items: MenuSummary[] }]) => {
        if (!active) return;
        setData(body); setLibrary(list.items); setMode(body.mode); setMenuId(body.menuId ?? ''); setChanges(body.changes); setNote(body.note ?? '');
        const changedSections = new Set(body.base.menu?.sections.filter(section => body.changes.some(change => change.type === 'ADD' ? change.sectionId === section.id
          : section.dishes.some(dish => dish.id === change.dishId))).map(section => section.id!) ?? []);
        setOpen(changedSections.size ? changedSections : new Set(body.base.menu?.sections.slice(0, 1).map(section => section.id!) ?? []));
      }).catch(error => { if (!active) return; authCheck(error, onAuthenticationRequired); if (error instanceof StaffApiError && error.status === 404) setMissing(true); else setFeedback({ tone: 'error', message: errorMessage(error) }); })
      .finally(() => { if (active) title.current?.focus(); });
    return () => { active = false; };
  }, [state, route.sessionId, route.restaurantId, voyage, onAuthenticationRequired]);

  const session = data?.session;
  const base = data?.base;
  const baseName = base?.kind === 'PERMANENT' ? 'Permanent menu' : base?.menu?.name ?? 'No menu';
  const canChange = Boolean(base?.menu && base.menu.format === 'DISHES' && base.menu.sections.length);
  const others = library.filter(menu => session && menu.mealPeriod === session.mealPeriod && menu.id !== base?.menu?.id && (menu.format === 'DISHES' || menu.file?.status === 'PASSED'));
  const replaceOf = (dishId: string) => changes.find((change): change is Extract<Change, { type: 'REPLACE' }> => change.type === 'REPLACE' && change.dishId === dishId);
  const removed = (dishId: string) => changes.some(change => change.type === 'REMOVE' && change.dishId === dishId);
  const undo = (dishId: string) => setChanges(changes.filter(change => change.type === 'ADD' || change.dishId !== dishId));
  const sectionChangeCount = (section: Section) => changes.filter(change => change.type === 'ADD' ? change.sectionId === section.id : section.dishes.some(dish => dish.id === change.dishId)).length;
  const planHash = menusHash(route.restaurantId, 'plan', voyage?.id);
  async function publish() {
    if (!data || pending) return;
    const noteProblem = noteError(note);
    if (noteProblem) { setFeedback({ tone: 'error', message: `Nothing was published. Menu note: ${noteProblem}` }); return; }
    if (mode === 'DIFFERENT' && !menuId) { setFeedback({ tone: 'error', message: 'Nothing was published. Choose a menu.' }); return; }
    const invalid = changes.find(change => change.type !== 'REMOVE' && (!change.name.trim() || [...change.name.trim()].length > LIMITS.dishName || [...change.description.trim()].length > LIMITS.description));
    if (mode === 'CHANGED' && invalid) { setFeedback({ tone: 'error', message: 'Nothing was published. Each new or replaced dish needs a name of 80 characters or fewer and a description of 200 characters or fewer.' }); return; }
    const body = { expectedRevision: data.revision, mode, menuId: mode === 'DIFFERENT' ? menuId : null,
      changes: mode === 'CHANGED' ? changes.map(change => change.type === 'REMOVE' ? change : { ...change, name: change.name.trim(), description: change.description.trim() }) : [],
      note: note.trim() || null };
    setPending(true); setFeedback(null);
    try {
      await staffApi(`/dining/sessions/${data.session.id}/menu`, 'PUT', { ...body, mutationId: mutation(JSON.stringify(body)) });
      navigate(planHash, `${mealLabel(data.session.mealPeriod)} ${data.session.localStart} menu published. Passengers of that session see it at once.`);
    } catch (error) {
      authCheck(error, onAuthenticationRequired);
      setFeedback({ tone: isCode(error, 'REVISION_CONFLICT') ? 'warning' : 'error', message: isCode(error, 'SESSION_ENDED') ? 'Nothing was published. This session has ended.'
        : isCode(error, 'REVISION_CONFLICT') ? 'Nothing was published. Another staff member changed this session menu. Reload the page to see their version.'
        : `Nothing was published. ${errorMessage(error)}` });
    } finally { setPending(false); }
  }
  const heading = session ? `Menu for ${mealLabel(session.mealPeriod)}, ${session.localStart}–${session.localEnd}` : 'Session menu';
  return <section aria-busy={state === 'loading' || pending} className="account-workspace">
    <Breadcrumb listName={listName} restaurant={restaurant} voyageId={voyage?.id} trail={[{ label: 'Menu plan', href: planHash }, { label: session ? `${mealLabel(session.mealPeriod)} ${session.localStart}–${session.localEnd}` : 'Session' }]} />
    <div className="editor">
      <h1 ref={title} tabIndex={-1}>{heading}</h1>
      {session && <p className="editor-meta"><span>{formatDay(session.sessionDate)} {session.sessionDate.slice(0, 4)}</span></p>}
      <DiningFeedback feedback={feedback} />
      {state === 'loading' && <Loading label="Loading the session menu…" />}
      <StateMessage state={state} restaurant={restaurant} />
      {missing && <p>This session does not exist. <a href={planHash}>Return to the menu plan</a>.</p>}
      {data && session && base && <>
        {!data.editable && <p className="readonly-note"><Icon name="history" /><span>This session has ended. Its menu is read-only.</span></p>}
        <section className="panel"><fieldset style={{ margin: 0 }} disabled={pending || !data.editable}><legend>What this session uses</legend>
          <div className="format-row">
            {base.menu && <label className="radio-card"><input type="radio" name="mode" checked={mode === 'PLANNED'} onChange={() => setMode('PLANNED')} /><span>{baseName}</span></label>}
            {canChange && <label className="radio-card"><input type="radio" name="mode" checked={mode === 'CHANGED'} onChange={() => setMode('CHANGED')} /><span>{baseName} with changes</span></label>}
            <label className="radio-card"><input type="radio" name="mode" checked={mode === 'DIFFERENT'} onChange={() => setMode('DIFFERENT')} /><span>A different menu</span></label>
          </div>
          {!base.menu && <p className="hint" style={{ marginTop: '.75rem' }}>No menu is planned for this date and the permanent menu has nothing for {lower(session.mealPeriod)}.</p>}
        </fieldset></section>
        {mode === 'PLANNED' && base.menu && <section className="panel"><div className="panel-head"><div><h2>{baseName}</h2></div>
          {base.kind === 'PLANNED' && base.menu.id && <a className="text-link" href={`#/restaurants/${route.restaurantId}/menus/${base.menu.id}${voyage ? `?voyage=${voyage.id}` : ''}`}>Edit in library</a>}</div>
          {base.menu.format === 'FILE' ? <p className="hint">A {base.menu.fileType ?? 'file'} menu. Passengers open the file.</p>
            : base.menu.sections.map(section => <div className="preview-sec" key={section.id}><h3>{section.name}</h3>
              <ul className="preview-list">{section.dishes.map(dish => <li key={dish.id}><span className="nm">{dish.name}</span>{dish.description && <span className="ds">{dish.description}</span>}</li>)}</ul></div>)}
        </section>}
        {mode === 'DIFFERENT' && <section className="panel"><label htmlFor="different-menu">Menu for this session</label>
          <select id="different-menu" value={menuId} disabled={pending || !data.editable} onChange={event => setMenuId(event.target.value)}>
            <option value="">{others.length ? `Choose a ${lower(session.mealPeriod)} menu` : `No other ${lower(session.mealPeriod)} menus in the library`}</option>
            {others.map(menu => <option key={menu.id} value={menu.id}>{menu.name} ({menuMeta(menu)})</option>)}</select>
          <p className="hint">Only menus for {lower(session.mealPeriod)} show. The date’s other sessions keep the planned menu.</p>
        </section>}
        {mode === 'CHANGED' && canChange && base.menu!.sections.map(section => {
          const count = sectionChangeCount(section);
          const expanded = open.has(section.id!);
          return <section className="panel" key={section.id}>
            <div className="panel-head"><div><h2>{section.name}{count > 0 && <span className="status-chip status-late" style={{ marginLeft: 8, verticalAlign: 3 }}>{count} {count === 1 ? 'change' : 'changes'}</span>}</h2></div>
              {!expanded && <button type="button" className="text-button" onClick={() => setOpen(new Set([...open, section.id!]))}>Show{' '}<span className="sr-only">{section.name}</span></button>}</div>
            {expanded && <>
              <ul className="ov-list">{section.dishes.map(dish => {
                const replaced = replaceOf(dish.id!);
                if (removed(dish.id!)) return <li className="removed" key={dish.id}><span className="nm">{dish.name} <span className="status-chip status-released chg" style={{ textDecoration: 'none' }}>Removed</span></span>
                  <span className="ds">Not served at this session.</span><span className="acts"><button type="button" className="text-button" disabled={!data.editable} onClick={() => undo(dish.id!)}>Undo{' '}<span className="sr-only">{dish.name}</span></button></span></li>;
                if (replaced) return <li className={editing === dish.id ? 'edit' : undefined} key={dish.id}>
                  <span className="nm"><span className="was">{dish.name}</span> → {replaced.name || 'New dish'} <span className="status-chip status-late chg">Replaced</span></span>
                  {editing !== dish.id && replaced.description && <span className="ds">{replaced.description}</span>}
                  <span className="acts">{editing !== dish.id && <button type="button" className="text-button" disabled={!data.editable} onClick={() => setEditing(dish.id!)}>Edit</button>}
                    <button type="button" className="text-button" disabled={!data.editable} onClick={() => { undo(dish.id!); setEditing(null); }}>Undo{' '}<span className="sr-only">{dish.name}</span></button></span>
                  {editing === dish.id && <div className="fields">
                    <div><label htmlFor={`rep-${dish.id}`}>Dish</label><input id={`rep-${dish.id}`} value={replaced.name}
                      onChange={event => setChanges(changes.map(change => change === replaced ? { ...replaced, name: event.target.value } : change))} /></div>
                    <div><label htmlFor={`repd-${dish.id}`}>Description</label><input id={`repd-${dish.id}`} value={replaced.description}
                      onChange={event => setChanges(changes.map(change => change === replaced ? { ...replaced, description: event.target.value } : change))} /></div>
                    <button type="button" className="secondary compact" onClick={() => setEditing(null)}>Done</button></div>}
                </li>;
                return <li key={dish.id}><span className="nm">{dish.name}</span>{dish.description && <span className="ds">{dish.description}</span>}
                  <span className="acts">
                    <button type="button" className="text-button" disabled={!data.editable} onClick={() => { setChanges([...changes, { type: 'REPLACE', dishId: dish.id!, name: dish.name, description: dish.description }]); setEditing(dish.id!); }}>Replace{' '}<span className="sr-only">{dish.name}</span></button>
                    <button type="button" className="text-button" disabled={!data.editable} onClick={() => setChanges([...changes, { type: 'REMOVE', dishId: dish.id! }])}>Remove{' '}<span className="sr-only">{dish.name}</span></button>
                  </span></li>;
              })}
                {changes.filter((change): change is Extract<Change, { type: 'ADD' }> => change.type === 'ADD' && change.sectionId === section.id).map((change, index) =>
                  <li key={`add-${index}`}><span className="nm">{change.name} <span className="status-chip status-walkin chg">Added</span></span>{change.description && <span className="ds">{change.description}</span>}
                    <span className="acts"><button type="button" className="text-button" disabled={!data.editable} onClick={() => setChanges(changes.filter(item => item !== change))}>Undo{' '}<span className="sr-only">{change.name}</span></button></span></li>)}
                {adding && adding.sectionId === section.id && <li className="edit"><span className="nm">New dish</span><span className="acts" />
                  <div className="fields">
                    <div><label htmlFor={`add-${section.id}`}>Dish</label><input id={`add-${section.id}`} value={adding.name} onChange={event => { const value = event.target.value; setAdding(current => current && { ...current, name: value }); }} /></div>
                    <div><label htmlFor={`addd-${section.id}`}>Description</label><input id={`addd-${section.id}`} value={adding.description} onChange={event => { const value = event.target.value; setAdding(current => current && { ...current, description: value }); }} /></div>
                    <button type="button" className="secondary compact" disabled={!adding.name.trim()} onClick={() => { const draft = adding; setChanges([...changes, { type: 'ADD', sectionId: section.id!, name: draft.name, description: draft.description }]); setAdding(null); }}>Add</button>
                  </div></li>}
              </ul>
              {data.editable && adding?.sectionId !== section.id && <div className="add-line"><button type="button" className="text-button"
                onClick={() => { setAdding({ sectionId: section.id!, name: '', description: '' }); window.setTimeout(() => document.getElementById(`add-${section.id}`)?.focus(), 0); }}>Add a dish to {section.name}</button></div>}
            </>}
          </section>;
        })}
        <section className="panel"><label htmlFor="session-note">Menu note</label>
          <textarea id="session-note" rows={2} value={note} disabled={pending || !data.editable} aria-describedby="session-note-hint" onChange={event => setNote(event.target.value)} />
          <p className="hint" id="session-note-hint">Optional. Shows at this session only.</p></section>
        {data.editable && <div className="sticky-actions">
          <button type="button" className="compact" disabled={pending} onClick={() => void publish()}>{pending ? 'Publishing…' : 'Publish changes'}</button>
          <button type="button" className="secondary compact" disabled={pending} onClick={() => navigate(planHash)}>Cancel</button>
        </div>}
      </>}
    </div>
  </section>;
}
