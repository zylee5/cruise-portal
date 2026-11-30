import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReactNode, RefObject } from 'react';
import { staffApi, StaffApiError } from '../../../shared/staffApi';
import { addDays, datesBetween, formatDay, formatRange, mealLabel, mealPeriods, schedulable, shipToday, utcOffset, voyageStatusLabel } from '../diningModel';
import type { MealPeriod, Restaurant, Voyage } from '../diningModel';
import { DiningFeedback, errorMessage, isCode, isDenied, menusHash, restaurantHash } from '../diningShared';
import type { DiningRoute, Feedback, MenusTab, Navigate, Notice } from '../diningShared';
import { AccountActionDialog } from '../../../shared/AccountActionDialog';
import { Icon } from '../../../shared/m3Icons';
import { SectionsEditor } from './MenuEditors';
import { cleanSections, dateList, dishCountLabel, failureText, fileSize, LIMITS, menuMeta, menuNameError, noteError, RESERVED_NAME, sectionErrors, sessionMenuText, timeList } from './menuModel';
import type { Cell, Change, EditorErrors, FileSummary, Menu, MenuFormat, MenuSummary, Permanent, Plan, RotationItem, Section, SessionMenu, SessionMode } from './menuModel';
import { LoadError } from '../../../shared/LoadError';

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
function StateMessage({ state }: { state: string }) {
  if (state === 'missing') return <p>This restaurant does not exist, or you cannot see it. <a href="#/restaurants">Return to restaurants</a>.</p>;
  if (state === 'no-access') return <div className="empty-card"><h2>You can’t manage menus here</h2>
    <p>You need a role at this restaurant with Menu management.</p></div>;
  if (state === 'failed') return <LoadError>This page could not load. Try again later.</LoadError>;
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
    <StateMessage state={state} />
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
  const permanentDishes = permanent?.sections.reduce((sum, section) => sum + section.dishes.length, 0) ?? 0;
  // Passengers also see the permanent menu's sections for a meal: under a planned menu, or alone when no menu is set.
  const permanentMeals = new Set(mealPeriods.filter(period => permanent?.sections.some(section => section.meals?.includes(period) && section.dishes.length > 0)));
  return <>
    <DoneNotice notice={done} />
    {/* The same voyage bar as the Sessions tab: one place to choose the voyage, with its dates and ship time. */}
    <div className="voyage-bar has-action">
      <div className="voyage-field"><label htmlFor="plan-voyage">Voyage</label>
        <select id="plan-voyage" value={voyage.id} onChange={event => onVoyage(event.target.value)}>
          {voyages.map(item => <option key={item.id} value={item.id}>{item.name} ({voyageStatusLabel(item.status)})</option>)}</select></div>
      <dl className="voyage-meta">
        <div><dt>Dates</dt><dd>{formatRange(voyage.startDate, voyage.endDate)}</dd></div>
        <div><dt>Ship time</dt><dd>{utcOffset(voyage.shipTimezone, voyage.startDate)} <span className="sub">{voyage.shipTimezone}</span></dd></div>
      </dl>
      {schedulable(voyage) && <div className="voyage-action"><button type="button" className="secondary compact"
        onClick={() => navigate(`#/restaurants/${restaurant.id}/menus/rotation?voyage=${voyage.id}`)}>Apply a rotation</button></div>}
    </div>
    <DiningFeedback feedback={feedback} />
    {!plan ? <Loading label="Loading the menu plan…" /> : <>
      {/* A status line above the plan, not a second card: the table below already shows every empty cell,
          and each cell links to its sessions' own changes. */}
      {!planned && <p className="addendum-note plan-note" role="note"><Icon name="info" />
        {permanentDishes > 0
          ? <span><strong>No daily menus planned.</strong> Every session uses the permanent menu: {permanent!.sections.length} {permanent!.sections.length === 1 ? 'section' : 'sections'}, {dishCountLabel(permanentDishes)}.</span>
          : <span><strong>No menu set.</strong> Passengers see “No menu yet”. Set a menu for a date, or add dishes to the permanent menu.</span>}
      </p>}
      <section className="panel" style={{ padding: '18px 10px 10px' }}><div className="table-scroll"><table className="plan">
        <thead><tr><th scope="col" style={{ paddingLeft: 20 }}>Date</th>{mealPeriods.map(period => <th scope="col" key={period}>{mealLabel(period)}
          {permanentMeals.has(period) && <span className="col-sub">+ permanent menu</span>}</th>)}</tr></thead>
        <tbody>{plan.rows.map(row => {
          const past = row.date < plan.today;
          const inWindow = !past && row.date <= plan.windowEnd;
          return <tr key={row.date} className={past ? 'past' : row.date === plan.today ? 'today' : undefined}>
            <th scope="row"><span className="d">{formatDay(row.date)}{row.date === plan.today ? ' · Today' : ''}</span>
              <span className={past ? 'w past' : inWindow ? 'w in' : 'w later'}>{past ? 'Past' : inWindow ? 'Passengers see' : `Passengers see from ${formatDay(addDays(row.date, -2)).replaceAll(' ', '\u00a0')}`}</span></th>
            {mealPeriods.map(period => {
              const cell = row.meals[period];
              const key = `${row.date}:${period}`;
              const open = () => setPicking({ date: row.date, meal: period, cell });
              const label = `${mealLabel(period)}, ${formatDay(row.date)}`;
              if (!cell) return <td key={period} />;
              if (!cell.menu && !cell.hasSessions) return <td key={period}><div className="mc none">No sessions</div></td>;
              // A session can have its own menu changes on a date with no planned menu (it then changes the permanent menu).
              // Its link shows in the cell either way.
              const subs = cell.sessionsWithChanges.map(item => <a key={item.sessionId} className="fl" href={`#/restaurants/${restaurant.id}/sessions/${item.sessionId}/menu?voyage=${voyage.id}`}>
                <Icon name="info" />{sessionMenuText(mealLabel(period), item, Boolean(cell.menu))}</a>);
              if (!cell.menu) {
                // "Not set" alone would read as "nothing served". Say what passengers see when the permanent menu covers this meal.
                const fallback = permanentMeals.has(period) ? <span className="mt">Permanent menu only</span> : null;
                if (!cell.editable) return <td key={period}><div className="mc past none">Not set{fallback}{subs}</div></td>;
                const empty = fresh.includes(key) ? 'mc empty new' : 'mc empty';
                if (subs.length) return <td key={period}><div className={`${empty} has-sub`}>
                  <a className="mc-cover" href="#" onClick={event => { event.preventDefault(); open(); }}>Not set<span className="sr-only">, {label}, choose a menu</span></a>{fallback}{subs}</div></td>;
                return <td key={period}><a className={empty} href="#" onClick={event => { event.preventDefault(); open(); }}>Not set{fallback}<span className="sr-only">, {label}, choose a menu</span></a></td>;
              }
              const className = ['mc', cell.editable ? '' : 'past', cell.menu.format === 'FILE' ? 'is-file' : '', fresh.includes(key) ? 'new' : ''].filter(Boolean).join(' ');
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
      permanentHasMeal={Boolean(permanent?.sections.some(section => section.meals?.includes(picking.meal) && section.dishes.length > 0))}
      onAuthenticationRequired={onAuthenticationRequired} onClose={() => setPicking(null)}
      onSaved={(message, removed) => { setPicking(null); setDone({ message }); setFresh(removed ? [] : [`${picking.date}:${picking.meal}`]); void load(); }} />}
  </>;
}

function PickerDialog({ restaurant, voyage, plan, library, picking, permanentHasMeal, navigate, onAuthenticationRequired, onClose, onSaved }: {
  restaurant: Restaurant; voyage: Voyage; plan: Plan; library: MenuSummary[]; picking: { date: string; meal: MealPeriod; cell: Cell }; permanentHasMeal: boolean;
  navigate: Navigate; onAuthenticationRequired: () => void; onClose: () => void; onSaved: (message: string, removed: boolean) => void;
}) {
  const { date, meal, cell } = picking;
  const options = library.filter(menu => menu.mealPeriod === meal);
  const [choice, setChoice] = useState(cell.menu?.id ?? '');
  const [note, setNote] = useState(cell.note ?? '');
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const mutation = useMutation();
  const inWindow = date <= plan.windowEnd;
  // Sessions with dish changes on the current base. Another menu, or no menu, removes those changes.
  const changedTimes = cell.sessionsWithChanges.filter(item => item.mode === 'CHANGED').map(item => item.localStart);
  // Sessions that already use the chosen menu as their different menu. They follow the plan from then on.
  const followTimes = (remove: boolean) => remove || !choice || choice === (cell.menu?.id ?? '') ? []
    : cell.sessionsWithChanges.filter(item => item.mode === 'DIFFERENT' && item.menuId === choice).map(item => item.localStart);
  // The selected dish menu, loaded for its preview. It shows only while it matches the current choice.
  const [preview, setPreview] = useState<Menu | null>(null);
  const chosen = options.find(item => item.id === choice);
  const choiceLoadable = Boolean(chosen && (chosen.format === 'DISHES' || chosen.hasNote));
  useEffect(() => {
    if (!choice || !choiceLoadable) return;
    let active = true;
    staffApi(`/dining/menus/${choice}`).then((body: Menu) => { if (active) setPreview(body); }, error => authCheck(error, onAuthenticationRequired));
    return () => { active = false; };
  }, [choice, choiceLoadable, onAuthenticationRequired]);
  // A change of base deletes the session changes, so it asks first in its own dialog, in place of the picker.
  const [confirming, setConfirming] = useState<'set' | 'remove' | null>(null);
  async function send(remove: boolean, confirmed = false) {
    const noteProblem = noteError(note);
    if (!remove && !choice) { setError('Choose a menu.'); return; }
    if (!remove && noteProblem) { setError(noteProblem); return; }
    const baseChanges = remove || choice !== (cell.menu?.id ?? '');
    if (!confirmed && ((changedTimes.length && baseChanges) || followTimes(remove).length)) { setError(''); setConfirming(remove ? 'remove' : 'set'); return; }
    const body = remove ? { voyageId: voyage.id, date, mealPeriod: meal, expectedRevision: cell.revision }
      : { voyageId: voyage.id, date, mealPeriod: meal, menuId: choice, note: note.trim() || null, expectedRevision: cell.revision };
    const path = `/dining/restaurants/${restaurant.id}/menu-plan/cells${remove ? '/remove' : ''}`;
    setPending(true); setError('');
    try {
      await staffApi(path, remove ? 'POST' : 'PUT', { ...body, mutationId: mutation(JSON.stringify({ path, body })) });
      const name = options.find(item => item.id === choice)?.name;
      // A removal states what passengers see instead (decision of 12 November 2026).
      const fallback = permanentHasMeal ? 'Passengers see the permanent menu.' : 'Passengers see “No menu yet”.';
      const follows = followTimes(remove);
      const removed = (changedTimes.length && baseChanges ? ` The session changes at ${timeList(changedTimes)} were removed.` : '')
        + (follows.length ? ` The ${timeList(follows)} ${follows.length === 1 ? 'session now follows' : 'sessions now follow'} the plan.` : '');
      onSaved(remove ? `Menu removed from ${lower(meal)} on ${formatDay(date)}. ${fallback}${removed}` : `${name} set for ${lower(meal)} on ${formatDay(date)}.${removed}`, remove);
    } catch (problem) {
      authCheck(problem, onAuthenticationRequired);
      setConfirming(null);
      setError(isCode(problem, 'MEAL_SERVED') ? 'Nothing was saved. This meal was served, so its menu can no longer change.'
        : isCode(problem, 'REVISION_CONFLICT') ? 'Nothing was saved. Another staff member changed this date. Close this window to see the latest plan.'
        : isCode(problem, 'MENU_HAS_NO_FILE') ? 'Nothing was saved. This file menu has no published file yet.'
        : `Nothing was saved. ${errorMessage(problem)}`);
    } finally { setPending(false); }
  }
  if (confirming) {
    const one = changedTimes.length === 1;
    const sessions = one ? `The ${changedTimes[0]} session has` : `The ${timeList(changedTimes)} sessions have`;
    const after = confirming === 'remove' && !permanentHasMeal ? 'They will be deleted, and passengers will see “No menu yet”.'
      : `They will be deleted, and ${one ? 'the session' : 'the sessions'} will use ${confirming === 'remove' ? 'the permanent menu' : chosen?.name ?? 'the new menu'}.`;
    const follows = followTimes(confirming === 'remove');
    // Following the plan changes nothing that passengers see, so it alone needs no danger action.
    const deletes = changedTimes.length > 0;
    // A different key closes the picker and opens this dialog. Each returns focus to the plan cell when it closes.
    return <AccountActionDialog key="confirm" title={confirming === 'remove' ? `Remove the menu from ${formatDay(date)}?` : `Set ${chosen?.name ?? 'this menu'} for ${formatDay(date)}?`}
      pending={pending} onDismiss={() => setConfirming(null)} className="m3-dialog">
      {/* "The 18:00 session has its own changes to Italian night. They will be deleted, and the session will use Farewell dinner." */}
      <div id="account-action-description">
        {deletes && <p>{sessions} {one ? 'its' : 'their'} own changes to {cell.menu?.name ?? 'the permanent menu'}. {after}</p>}
        {/* "The 08:00 session already uses Farewell dinner. It will follow the plan from now on." */}
        {follows.length > 0 && <p>The {timeList(follows)} {follows.length === 1 ? 'session already uses' : 'sessions already use'} {chosen?.name ?? 'this menu'}. {follows.length === 1 ? 'It' : 'They'} will follow the plan from now on.</p>}
      </div>
      <div className="dlg-actions">
        <button type="button" className="secondary" disabled={pending} onClick={() => setConfirming(null)} data-initial-focus>Back</button>
        <button type="button" className={deletes ? 'danger' : undefined} disabled={pending} onClick={() => void send(confirming === 'remove', true)}>
          {pending ? 'Saving…' : !deletes ? 'Set menu' : confirming === 'remove' ? 'Remove and delete changes' : 'Set and delete changes'}</button>
      </div>
    </AccountActionDialog>;
  }
  return <AccountActionDialog key="pick" title={`${mealLabel(meal)} menu for ${formatDay(date)}`} pending={pending} onDismiss={onClose} className="m3-dialog">
    <p id="account-action-description">{inWindow ? 'Passengers see the change at once.' : `Passengers see it from ${formatDay(addDays(date, -2))}.`}</p>
    {error && <p className="field-error" role="alert">{error}</p>}
    {options.length === 0 ? <p>No {lower(meal)} menus in the library yet.</p>
      : <fieldset style={{ margin: 0 }} disabled={pending}><legend>{mealLabel(meal)} menus in the library</legend>
        <ul className="pick">{options.map(menu => {
          const others = menu.plannedDates.filter(item => item !== date);
          const noFile = menu.format === 'FILE' && menu.file?.status !== 'PASSED';
          return <li key={menu.id}><label className={noFile ? 'radio-card is-disabled' : 'radio-card'}>
            <input type="radio" name="menu-pick" value={menu.id} checked={choice === menu.id} disabled={noFile} onChange={() => setChoice(menu.id)} />
            <span>{menu.name}<small>{noFile ? 'No published file yet' : `${menuMeta(menu)}${others.length ? ` · also on ${dateList(others)}` : ''}`}</small>
              {choice === menu.id && <PickPreview menu={menu} detail={preview?.id === menu.id ? preview : null} />}</span>
          </label></li>;
        })}</ul></fieldset>}
    <p style={{ marginTop: '.75rem' }}><a href={`#/restaurants/${restaurant.id}/menus/new?meal=${meal}&voyage=${voyage.id}`}
      onClick={event => { event.preventDefault(); onClose(); navigate(`#/restaurants/${restaurant.id}/menus/new?meal=${meal}&voyage=${voyage.id}`); }}>New {lower(meal)} menu</a></p>
    <label htmlFor="pick-note" style={{ marginTop: '1rem' }}>Note for {formatDay(date)} <span className="label-note">(optional)</span></label>
    <input id="pick-note" value={note} disabled={pending} placeholder="For example, the grill station closes early" aria-describedby="pick-note-hint" onChange={event => setNote(event.target.value)} />
    <p className="hint" id="pick-note-hint">Shows with this {lower(meal)} only.</p>
    <div className="dlg-actions">
      {cell.menu && <button type="button" className="secondary dlg-remove" disabled={pending} onClick={() => void send(true)}>Remove from {formatDay(date)}</button>}
      <button type="button" className="secondary" disabled={pending} onClick={onClose}>Cancel</button>
      <button type="button" disabled={pending || options.length === 0} onClick={() => void send(false)} data-initial-focus>{pending ? 'Saving…' : 'Set menu'}</button>
    </div>
  </AccountActionDialog>;
}

/** What passengers get from the selected menu: each section with its first dish names, or the file's page count, then the menu's own note. */
function PickPreview({ menu, detail }: { menu: MenuSummary; detail: Menu | null }) {
  const shown = 5;
  const pages = menu.file?.pages;
  const lines = menu.format === 'FILE'
    ? (pages ? [<span key="file">{menu.file?.detectedType === 'PDF' ? `${pages} ${pages === 1 ? 'page' : 'pages'}` : 'One image'}</span>] : [])
    : (detail?.sections ?? []).map(section => {
      const names = section.dishes.map(dish => dish.name);
      const more = names.length - shown;
      return <span key={section.id ?? section.name}><b>{section.name}:</b> {names.slice(0, shown).join(', ')}{more > 0 ? `, and ${more} more` : ''}</span>;
    });
  // The menu's own note shows on every date. Staff see it here before they add a note for this date.
  if (detail?.note) lines.push(<span key="note"><b>Menu note:</b> {detail.note}</span>);
  return lines.length ? <span className="pick-preview" aria-label={`${menu.name} preview`}>{lines}</span> : null;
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
    <div className="tab-head"><div><h2>Menu library</h2></div>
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

/** Brings the result banner into view and focuses it, so screen readers read it. Smooth unless staff reduce motion. */
function showBanner(banner: RefObject<HTMLDivElement | null>) {
  window.setTimeout(() => {
    const smooth = !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    banner.current?.scrollIntoView?.({ behavior: smooth ? 'smooth' : 'auto', block: 'center' });
    banner.current?.focus({ preventScroll: true });
  }, 0);
}

function PermanentMenu({ restaurant, notice, onAuthenticationRequired }: Common & { restaurant: Restaurant; voyage: Voyage | null; notice: Notice | null }) {
  const [menu, setMenu] = useState<Permanent | null>(null);
  const [sections, setSections] = useState<Section[]>([]);
  const [errors, setErrors] = useState<EditorErrors>({});
  const [feedback, setFeedback] = useState<Feedback>(notice ? { tone: 'success', message: notice.message } : null);
  const [pending, setPending] = useState(false);
  const [version, setVersion] = useState(0);
  const mutation = useMutation();
  const banner = useRef<HTMLDivElement>(null);
  // Unpublished changes: leaving the page asks first. The page has no Cancel: it is not a form opened from another page.
  const dirty = Boolean(menu) && JSON.stringify(cleanSections(sections, true)) !== JSON.stringify(cleanSections(menu!.sections, true));
  const [asking, setAsking] = useState<string | null>(null);
  const leavingRef = useLeaveGuard(dirty && !pending, to => setAsking(to));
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
    // The button stays enabled and says why nothing happens (a disabled button gives no reason).
    if (!dirty) { setErrors({}); setFeedback({ tone: 'info', message: 'Nothing was published. There are no changes.' }); showBanner(banner); return; }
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
    <div className="tab-head"><div><h2>Permanent menu</h2></div></div>
    <DiningFeedback feedback={feedback} summaryRef={banner} />
    {!menu ? <Loading label="Loading the permanent menu…" /> : <>
      <section className="panel"><div className="panel-head"><div><h2>Sections and dishes</h2></div></div>
        <SectionsEditor key={version} sections={sections} onChange={setSections} permanent errors={errors} disabled={pending} />
      </section>
      <div className="sticky-actions">
        <button type="button" className="compact" disabled={pending} onClick={() => void publish()}>{pending ? 'Publishing…' : 'Publish changes'}</button>
      </div>
    </>}
    {asking !== null && <LeaveDialog title="Leave without publishing?"
      text="Your changes to the permanent menu are not published. Passengers still see the published permanent menu."
      action="Leave without publishing" onKeep={() => setAsking(null)}
      onLeave={() => { const to = asking; setAsking(null); leavingRef.current = true; window.location.assign(to); }} />}
  </>;
}

/** Uploads to `/dining/menus/{id}/file` for a replacement, or to `/dining/restaurants/{id}/menu-files` for a new menu's file. */
async function uploadMenuFile(path: string, file: File, mutationId: string): Promise<FileSummary> {
  const csrf = await fetch('/api/v1/staff/auth/csrf', { cache: 'no-store', signal: AbortSignal.timeout(15000) });
  if (!csrf.ok) throw new StaffApiError('SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.', csrf.status);
  const token = await csrf.json();
  const form = new FormData();
  form.append('mutationId', mutationId);
  form.append('file', file);
  const response = await fetch(`/api/v1/staff${path}`, { method: 'POST', body: form, cache: 'no-store',
    headers: { 'X-CSRF-TOKEN': token.token }, signal: AbortSignal.timeout(60000) });
  const result = await response.json().catch(() => ({}));
  if (!response.ok) throw new StaffApiError(result.code ?? 'SERVICE_UNAVAILABLE', result.message ?? 'The upload failed. Try again.', response.status);
  return result;
}
// Back and Forward fire popstate and hashchange on window, and window listeners run in the order they were added.
// This one is added when the module loads, before any router, so a page with unpublished work can stop the others.
let historyGuard: ((event: Event) => void) | null = null;
if (typeof window !== 'undefined') {
  const dispatch = (event: Event) => historyGuard?.(event);
  window.addEventListener('popstate', dispatch);
  window.addEventListener('hashchange', dispatch);
}

/**
 * Asks before a page with unpublished work is left (developer decision, 23 November 2026). It stops a link click and
 * Back or Forward, keeps the page, and calls ask with the destination. Closing or reloading the tab gets the browser prompt.
 * Set the returned ref's current to true before a confirmed leave. Navigation that the page starts itself (navigate) is not stopped.
 */
function useLeaveGuard(dirty: boolean, ask: (to: string) => void) {
  const leaving = useRef(false);
  const asker = useRef(ask);
  useEffect(() => { asker.current = ask; });
  useEffect(() => {
    if (!dirty) return;
    const here = window.location.href;
    const unload = (event: BeforeUnloadEvent) => { if (!leaving.current) { event.preventDefault(); event.returnValue = ''; } };
    const click = (event: MouseEvent) => {
      if (leaving.current || event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
      const link = event.target instanceof Element ? event.target.closest<HTMLAnchorElement>('a[href]') : null;
      if (!link || link.target === '_blank' || link.hasAttribute('download') || link.closest('dialog')) return;
      const to = new URL(link.href, window.location.href);
      if (to.origin !== window.location.origin || to.href === here || link.getAttribute('href') === '#') return;
      event.preventDefault();
      event.stopPropagation();
      asker.current(to.href);
    };
    // Back and Forward change the address first. Put this page back, stop the routers, and ask.
    const history = (event: Event) => {
      if (leaving.current) return;
      event.stopImmediatePropagation();
      if (window.location.href === here) return;
      const to = window.location.href;
      window.history.pushState(null, '', here);
      asker.current(to);
    };
    window.addEventListener('beforeunload', unload);
    document.addEventListener('click', click, true);
    historyGuard = history;
    return () => {
      window.removeEventListener('beforeunload', unload);
      document.removeEventListener('click', click, true);
      if (historyGuard === history) historyGuard = null;
    };
  }, [dirty]);
  return leaving;
}

/** The leave reminder of a page with unpublished changes. Keep editing has the first focus. */
function LeaveDialog({ title, text, action, onKeep, onLeave }: { title: string; text: string; action: string; onKeep: () => void; onLeave: () => void }) {
  return <AccountActionDialog title={title} pending={false} onDismiss={onKeep} className="m3-dialog">
    <p id="account-action-description">{text}</p>
    <div className="dlg-actions">
      <button type="button" className="secondary" onClick={onKeep} data-initial-focus>Keep editing</button>
      <button type="button" className="danger" onClick={onLeave}>{action}</button>
    </div>
  </AccountActionDialog>;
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
  // A new menu has no meal until staff choose one, unless the plan picker passed it. A silent default could file a menu under the wrong meal.
  const [meal, setMeal] = useState<MealPeriod | ''>(route.view === 'menu-new' ? route.meal ?? '' : '');
  const [format, setFormat] = useState<MenuFormat>('DISHES');
  const [sections, setSections] = useState<Section[]>([{ name: '', dishes: [{ name: '', description: '' }] }]);
  const [note, setNote] = useState('');
  // The file of a new file menu. Its check starts when staff choose it. Save to library needs a file that passed
  // (a file menu is saved only with a checked file: developer decisions, 15 and 23 November 2026).
  const [staged, setStaged] = useState<FileSummary | null>(null);
  const [errors, setErrors] = useState<EditorErrors>({});
  const [fileAlert, setFileAlert] = useState('');
  // A file that can't be used: refused in the browser, not uploaded, or failed its check during this visit.
  // It is not kept: leaving the page clears it, because a failed file changes nothing that passengers see.
  const [rejected, setRejected] = useState<{ name: string; reason: string } | null>(null);
  // The banner says the result and its cause. A failed file shows its own reason in the file panel.
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const [confirm, setConfirm] = useState<'publish' | 'delete' | 'leave' | null>(null);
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
          setErrors(current => { const rest = { ...current }; delete rest['menu-file']; return rest; });
          if (body.lastFailedFile && body.lastFailedFile.id === pendingId) {
            // The file panel shows the reason as an alert.
            setRejected({ name: body.lastFailedFile.originalName, reason: failureText[body.lastFailedFile.failureReason ?? ''] ?? 'The file did not pass the checks.' });
          } else if (body.readyFile?.id === pendingId) {
            // A replacement waits for Publish changes (developer decision, 23 November 2026).
            setFeedback({ tone: 'info', message: 'The new file passed the checks. Passengers see it after you publish changes.' });
          }
        }
      }).catch(() => undefined);
    }, 2000);
    return () => window.clearInterval(timer);
  }, [checking, menuPath, pendingId]);
  // The same for the file of a new menu.
  const stagedId = staged?.status === 'CHECKING' ? staged.id : null;
  useEffect(() => {
    if (!stagedId) return;
    const timer = window.setInterval(() => {
      staffApi(`/dining/menu-files/${stagedId}/status`).then((body: FileSummary) => {
        if (body.status === 'CHECKING') return;
        // "Wait for the file check to finish." no longer applies.
        setErrors(current => { const rest = { ...current }; delete rest['menu-file']; return rest; });
        if (body.status === 'PASSED') { setStaged(body); setFileAlert('The file passed the checks.'); return; }
        setStaged(null);
        if (body.status === 'FAILED') {
          const reason = failureText[body.failureReason ?? ''] ?? 'The file did not pass the checks.';
          setRejected({ name: body.originalName, reason });
        }
      }).catch(() => undefined);
    }, 2000);
    return () => window.clearInterval(timer);
  }, [stagedId]);

  const inUse = (menu?.usage.length ?? 0) > 0;
  // Unpublished or unsaved work. Cancel asks first when there is some.
  const filled = (list: Section[]) => JSON.stringify(cleanSections(list, false));
  const dirty = editing
    ? Boolean(menu) && (name !== menu!.name || meal !== menu!.mealPeriod || note !== (menu!.note ?? '') || Boolean(menu!.readyFile)
      || (menu!.format === 'DISHES' && filled(sections) !== filled(menu!.sections)))
    : Boolean(name.trim() || note.trim() || staged || (format === 'DISHES' && sections.some(section => section.name.trim()
      || section.dishes.some(dish => dish.name.trim() || dish.description.trim()))));
  // Where a confirmed leave goes. Cancel goes to the library; a link or Back goes where staff pointed.
  const [leaveTo, setLeaveTo] = useState<string | null>(null);
  const leavingRef = useLeaveGuard(dirty && !pending, to => { setLeaveTo(to); setConfirm('leave'); });
  function leave() {
    leavingRef.current = true;
    if (!leaveTo || leaveTo === libraryHash) navigate(libraryHash);
    else window.location.assign(leaveTo);
  }
  const thisVoyage = menu?.usage.filter(item => item.voyageId === voyage?.id) ?? [];
  const otherCount = (menu?.usage.length ?? 0) - thisVoyage.length;
  const WAIT = 'Wait for the file check to finish.';
  function validate(): boolean {
    const found: EditorErrors = {};
    const nameProblem = menuNameError(name);
    if (nameProblem) found['menu-name'] = nameProblem;
    if (!meal) found['menu-meal'] = 'Choose a meal.';
    const noteProblem = noteError(note);
    if (noteProblem) found['menu-note'] = noteProblem;
    if (format === 'DISHES') Object.assign(found, sectionErrors(sections, false));
    if (!editing && format === 'FILE') {
      // A file problem shows in its file card. Only a missing or unchecked file is a field error.
      if (!staged) found['menu-file'] = 'Choose a PDF, PNG or JPEG file.';
      else if (staged.status === 'CHECKING') found['menu-file'] = WAIT;
    }
    // Publish changes would publish the name, meal, and note without the file that is still checking.
    if (editing && checking) found['menu-file'] = WAIT;
    setErrors(found);
    if (Object.keys(found).length) {
      // A new menu says the menu itself was not saved. An existing menu keeps its published version.
      const onlyWaiting = Object.keys(found).length === 1 && found['menu-file'] === WAIT;
      setFeedback({ tone: onlyWaiting ? 'info' : 'error', message: `${editing ? 'Nothing was published.' : 'The menu was not saved.'} ${onlyWaiting ? WAIT : 'Correct the marked fields.'}` });
      window.setTimeout(() => summary.current?.focus(), 0);
      return false;
    }
    return true;
  }
  function problem(error: unknown, verb = 'saved', lead = `Nothing was ${verb}.`) {
    authCheck(error, onAuthenticationRequired);
    if (isCode(error, 'MENU_NAME_TAKEN')) { setErrors({ 'menu-name': `A menu named “${name.trim()}” is already in the library.` }); setFeedback({ tone: 'error', message: `${lead} Correct the marked fields.` }); }
    else if (isCode(error, 'MENU_NAME_RESERVED')) { setErrors({ 'menu-name': RESERVED_NAME }); setFeedback({ tone: 'error', message: `${lead} Correct the marked fields.` }); }
    else if (isCode(error, 'MENU_IN_USE')) setFeedback({ tone: 'error', message: `${lead} A current or future date, or a session, uses this menu.` });
    else if (isCode(error, 'REVISION_CONFLICT')) setFeedback({ tone: 'warning', message: `${lead} Another staff member changed this menu. Reload the page to see their version.` });
    else if (isDenied(error)) setFeedback({ tone: 'error', message: `${lead} You do not have permission to manage menus here.` });
    else setFeedback({ tone: 'error', message: `${lead} ${errorMessage(error)}` });
    window.setTimeout(() => summary.current?.focus(), 0);
  }
  async function create() {
    if (pending || !validate()) return;
    const body = { name: name.trim(), mealPeriod: meal, format, note: note.trim() || null,
      ...(format === 'DISHES' ? { sections: cleanSections(sections, false) } : { fileId: staged!.id }) };
    setPending(true); setFeedback(null);
    try {
      const saved: Menu = await staffApi(`/dining/restaurants/${route.restaurantId}/menus`, 'POST', { ...body, mutationId: mutation(JSON.stringify(body)) });
      navigate(libraryHash, `${saved.name} saved to the library. Choose it for a date in the menu plan to show it to passengers.`);
    } catch (error) {
      if (isCode(error, 'FILE_NOT_READY')) {
        // The file was removed, or it waited too long. Staff choose it again.
        setStaged(null); setErrors({ 'menu-file': 'The file is no longer available. Choose it again.' });
        setFeedback({ tone: 'error', message: 'The menu was not saved. Correct the marked fields.' });
        window.setTimeout(() => summary.current?.focus(), 0);
      } else problem(error, 'saved', 'The menu was not saved.');
    } finally { setPending(false); }
  }
  // One Publish changes saves the name, meal, and note of both formats, and the dishes of a dish menu.
  // A file publishes on its own when it passes the checks.
  async function publish() {
    if (!menu || pending) return;
    if (!validate()) return;
    const body = { expectedRevision: menu.revision, name: name.trim(), mealPeriod: meal, note: note.trim() || null,
      ...(menu.format === 'DISHES' ? { sections: cleanSections(sections, false) } : menu.readyFile ? { fileId: menu.readyFile.id } : {}) };
    setPending(true); setFeedback(null); setConfirm(null);
    try {
      const saved: Menu = await staffApi(`/dining/menus/${menu.id}`, 'PUT', { ...body, mutationId: mutation(JSON.stringify(body)) });
      navigate(libraryHash, `${saved.name} published. ${thisVoyage.length ? `${dateList(thisVoyage.map(item => item.date))} ${thisVoyage.length === 1 ? 'shows' : 'show'} the change.` : ''}`.trim());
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
    // A file problem shows in the file panel, next to the file, not as a page error.
    if (local) { setRejected({ name: next.name, reason: local }); return; }
    setRejected(null);
    setErrors(current => { const next = { ...current }; delete next['menu-file']; return next; });
    setPending(true); setFeedback(null); setFileAlert('');
    try { await uploadMenuFile(`/dining/menus/${menu.id}/file`, next, crypto.randomUUID()); await load(); }
    catch (error) {
      authCheck(error, onAuthenticationRequired);
      setRejected({ name: next.name, reason: isCode(error, 'FILE_CHECK_RUNNING') ? 'Another file is being checked. Wait for the result.' : errorMessage(error) });
    }
    finally { setPending(false); }
  }
  async function cancelCheck(fileId: string) {
    setPending(true);
    try {
      await staffApi(`/dining/menu-files/${fileId}/cancel`, 'POST', { mutationId: crypto.randomUUID() });
      if (menuPath) {
        setMenu(await staffApi(menuPath));
        setFeedback({ tone: 'info', message: 'The check was cancelled. Passengers still see the earlier file.' });
      } else { setStaged(null); setFileAlert('The check was cancelled.'); }
    }
    catch (error) { authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); }
    finally { setPending(false); }
  }
  // A new menu's file: a problem the browser finds shows at once. Else the upload starts the checks on the server.
  async function choose(next: File | null) {
    if (pending) return;
    const earlier = staged;
    setStaged(null); setRejected(null); setFileAlert('');
    setErrors(current => { const rest = { ...current }; delete rest['menu-file']; return rest; });
    // The earlier file is not used. A file still checking stops; a checked file is removed. The cleanup also deletes it.
    if (earlier) void staffApi(`/dining/menu-files/${earlier.id}/${earlier.status === 'CHECKING' ? 'cancel' : 'dismiss'}`, 'POST', { mutationId: crypto.randomUUID() }).catch(() => undefined);
    if (!next) return;
    const local = localFileProblem(next);
    if (local) { setRejected({ name: next.name, reason: local }); return; }
    setPending(true);
    try { setStaged(await uploadMenuFile(`/dining/restaurants/${route.restaurantId}/menu-files`, next, crypto.randomUUID())); }
    catch (error) { authCheck(error, onAuthenticationRequired); setRejected({ name: next.name, reason: errorMessage(error) }); }
    finally { setPending(false); }
  }
  // Remove hides a ready replacement for all staff. The published file stays.
  async function dismissFailed(fileId: string) {
    setPending(true); setFileAlert('');
    try {
      await staffApi(`/dining/menu-files/${fileId}/dismiss`, 'POST', { mutationId: crypto.randomUUID() });
      if (menuPath) setMenu(await staffApi(menuPath));
    }
    catch (error) { authCheck(error, onAuthenticationRequired); setFeedback({ tone: 'error', message: errorMessage(error) }); }
    finally { setPending(false); }
  }

  const everyDay = meal ? permanent?.sections.filter(section => section.meals?.includes(meal)).flatMap(section => section.dishes) ?? [] : [];
  const everyDayBox = <div className="msec locked"><div className="locked-head"><h3><Icon name="repeat" />Available every day</h3>
      <a href={menusHash(route.restaurantId, 'permanent', voyage?.id)}>Edit permanent menu</a></div>
      {everyDay.length ? <ul className="locked-list">{everyDay.map((dish, index) => <li key={index}>{dish.name}</li>)}</ul>
        : <p className="hint" style={{ margin: '8px 0 6px' }}>{meal ? `The permanent menu has nothing for ${lower(meal)}.` : 'Choose a meal to see the dishes that are always available.'}</p>}</div>;
  const heading = editing ? menu?.name ?? 'Menu' : 'New menu';
  const ready = state === 'ready' && restaurant && (!editing || menu) && !missing;
  return <section aria-busy={state === 'loading' || pending} className="account-workspace">
    <Breadcrumb listName={listName} restaurant={restaurant} voyageId={voyage?.id} trail={[{ label: 'Menu library', href: libraryHash }, { label: heading }]} />
    <div className="editor">
      <div className="venue-head"><div><h1 ref={title} tabIndex={-1}>{heading}</h1>
        {meal && <p className="venue-sub">{mealLabel(meal)} menu</p>}</div></div>
      {inUse && <p className="used-banner" id="used-banner"><Icon name="eye" /><span>Used on {[thisVoyage.length ? dateList(thisVoyage.map(item => item.date)) : '',
        otherCount ? `${otherCount} ${otherCount === 1 ? 'date' : 'dates'} on other voyages` : ''].filter(Boolean).join(' and ')}.</span></p>}
      <DiningFeedback feedback={feedback} summaryRef={summary} />
      {state === 'loading' && <Loading label="Loading the menu…" />}
      <StateMessage state={state} />
      {missing && <p>This menu does not exist. <a href={libraryHash}>Return to the library</a>.</p>}
      {ready && <>
        <section className="panel"><div className="field-grid menu-head-grid">
          <div><label htmlFor="menu-name">Menu name</label>
            <input id="menu-name" value={name} disabled={pending} aria-invalid={errors['menu-name'] ? true : undefined} aria-describedby="menu-name-hint"
              onChange={event => setName(event.target.value)} />
            <p className="hint" id="menu-name-hint">Up to 80 characters.</p>
            {errors['menu-name'] && <p className="field-error">{errors['menu-name']}</p>}</div>
          <div><label htmlFor="menu-meal">Meal</label>
            <select id="menu-meal" value={meal} required disabled={pending || inUse || (menu?.sessionsWithChanges.length ?? 0) > 0}
              aria-invalid={errors['menu-meal'] ? true : undefined} aria-describedby={errors['menu-meal'] ? 'menu-meal-error' : undefined}
              onChange={event => setMeal(event.target.value as MealPeriod)}>
              {!meal && <option value="" disabled>Choose a meal</option>}
              {mealPeriods.map(period => <option key={period} value={period}>{mealLabel(period)}</option>)}</select>
            {errors['menu-meal'] && <p className="field-error" id="menu-meal-error">{errors['menu-meal']}</p>}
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
          {everyDayBox}
        </section>
          : <FilePanel menu={menu} staged={staged} onChoose={next => void choose(next)} error={errors['menu-file']} rejected={rejected} pending={pending}
            onReplace={next => void replace(next)} onCancelCheck={fileId => void cancelCheck(fileId)}
            onDismiss={fileId => { if (fileId) void dismissFailed(fileId); else setRejected(null); }}>{/* null: close the message only */}
            {/* Passengers also see the permanent dishes under a file menu (contract: everyDay for any planned menu). */}
            {everyDayBox}
            {/* Inside the panel: an element between panels breaks the panel spacing. */}
            <p className="sr-only" role="alert">{fileAlert}</p></FilePanel>}
        <section className="panel">
          <label htmlFor="menu-note">Menu note <span className="label-note">(optional)</span></label>
          <textarea id="menu-note" rows={2} value={note} disabled={pending} aria-describedby="menu-note-hint" aria-invalid={errors['menu-note'] ? true : undefined}
            onChange={event => setNote(event.target.value)} />
          <p className="hint" id="menu-note-hint">Shows on every date that uses this menu.</p>
          {errors['menu-note'] && <p className="field-error">{errors['menu-note']}</p>}
        </section>
        <div className="sticky-actions">
          {!editing ? <button type="button" className="compact" disabled={pending} onClick={() => void create()}>{pending ? 'Saving…' : 'Save to library'}</button>
            : menu && <button type="button" className="compact" disabled={pending} onClick={() => { if (!validate()) return; if (!dirty) { setFeedback({ tone: 'info', message: 'Nothing was published. There are no changes.' }); showBanner(summary); return; }
              if (inUse || (menu?.sessionsWithChanges.length ?? 0) > 0) setConfirm('publish'); else void publish(); }}>Publish changes</button>}
          <button type="button" className="secondary compact" disabled={pending} onClick={() => { if (dirty) { setLeaveTo(libraryHash); setConfirm('leave'); } else navigate(libraryHash); }}>Cancel</button>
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
    {confirm === 'leave' && <AccountActionDialog title={editing ? 'Leave without publishing?' : 'Leave without saving?'} pending={pending} onDismiss={() => setConfirm(null)} className="m3-dialog">
      <p id="account-action-description">{editing ? 'Your changes are not published. Passengers still see the published menu.' : 'The new menu is not saved.'}</p>
      {editing && menu?.readyFile && <p>{menu.readyFile.originalName} stays ready to publish.</p>}
      <div className="dlg-actions">
        <button type="button" className="secondary" onClick={() => setConfirm(null)} data-initial-focus>Keep editing</button>
        <button type="button" className="danger" onClick={leave}>{editing ? 'Leave without publishing' : 'Leave without saving'}</button>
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

/** "PDF, 1.2 MB, 2 pages". */
const fileDetails = (file: FileSummary) => [file.detectedType, fileSize(file.sizeBytes), file.pages ? `${file.pages} ${file.pages === 1 ? 'page' : 'pages'}` : ''].filter(Boolean).join(', ');
function FileCard({ file, tone, children, label }: { file: Pick<FileSummary, 'detectedType' | 'originalName'>; tone?: 'pending' | 'bad'; children?: ReactNode; label: ReactNode }) {
  return <div className={['file-card', tone].filter(Boolean).join(' ')}>
    <span className="thumb">{file.detectedType ?? (/\.pdf$/i.test(file.originalName) ? 'PDF' : 'IMG')}</span>
    <span className="fn">{file.originalName}</span>
    {label}
    {children && <span className="fa">{children}</span>}
  </div>;
}
function FilePanel({ menu, staged, onChoose, error, rejected, pending, onReplace, onCancelCheck, onDismiss, children }: {
  menu: Menu | null; staged: FileSummary | null; onChoose: (file: File | null) => void; error?: string; rejected?: { name: string; reason: string } | null; pending: boolean;
  onReplace: (file: File) => void; onCancelCheck: (fileId: string) => void; onDismiss: (fileId: string | null) => void; children?: ReactNode;
}) {
  const input = useRef<HTMLInputElement>(null);
  const published = menu?.file?.status === 'PASSED' ? menu.file : null;
  const pendingFile = menu?.pendingFile?.status === 'CHECKING' ? menu.pendingFile : null;
  const chooser = (label: string) => <>
    <input ref={input} type="file" id="menu-file" className="sr-only" accept=".pdf,.png,.jpg,.jpeg,application/pdf,image/png,image/jpeg"
      onChange={event => { const next = event.target.files?.[0] ?? null; event.target.value = ''; if (!next) return; if (menu) onReplace(next); else onChoose(next); }} />
    <button type="button" className="secondary compact" disabled={pending} aria-describedby="menu-file-limits" onClick={() => input.current?.click()}>{label}</button>
  </>;
  // One limit on each line, as one compact list, so the limits read as a group and the button stands apart.
  const limits = <ul className="drop-limits" id="menu-file-limits"><li>PDF, PNG, or JPEG, up to 5 MB</li><li>A PDF can have up to 10 pages</li><li>An image can be up to 6000 px on its long side</li></ul>;
  // A new menu's file is checked as soon as staff choose it. Save to library then needs the file that passed.
  if (!menu) return <section className="panel"><h2>Menu file</h2>
    {staged?.status === 'CHECKING' ? <FileCard file={staged} tone="pending" label={<span className="fm checking" role="status"><span className="track is-indeterminate" aria-hidden="true"><i /></span><span>Checking the file</span></span>}>
        <button type="button" className="secondary compact" disabled={pending} onClick={() => onCancelCheck(staged.id)}>Cancel check</button></FileCard>
      : staged ? <FileCard file={staged} label={<><span className="fm">{fileDetails(staged)}</span><span className="fm ready">Passed the checks</span></>}>
        <a className="secondary compact button-link" href={`/api/v1/staff/dining/menu-files/${staged.id}`} target="_blank" rel="noopener noreferrer">Open{' '}<span className="sr-only">{staged.originalName} (opens in a new tab)</span></a>
        {chooser('Choose another file')}
        <button type="button" className="secondary compact" disabled={pending} onClick={() => onChoose(null)}>Remove{' '}<span className="sr-only">{staged.originalName}</span></button></FileCard>
      : rejected ? <><FileCard file={{ originalName: rejected.name, detectedType: null }} tone="bad"
        label={<span className="fm" role="alert">{rejected.reason}</span>}>{chooser('Choose another file')}</FileCard>{limits}</>
      : <div className="drop">{limits}{chooser('Choose file')}</div>}
    {error && <p className="field-error">{error}</p>}
    {children}
  </section>;
  // The file that is checking, or one that can't be used. The refused card offers the next file, with the limits under it.
  const incoming = pendingFile ? <FileCard file={pendingFile} tone="pending" label={<span className="fm checking" role="status"><span className="track is-indeterminate" aria-hidden="true"><i /></span><span>Checking the file</span></span>}>
      <button type="button" className="secondary compact" disabled={pending} onClick={() => onCancelCheck(pendingFile.id)}>Cancel check</button></FileCard>
    : rejected ? <><FileCard file={{ originalName: rejected.name, detectedType: null }} tone="bad"
      label={<span className="fm" role="alert">{rejected.reason}</span>}>{chooser('Choose another file')}</FileCard>{limits}</>
    : null;
  const problem = error && <p className="field-error" id="menu-file-error" role="alert">{error}</p>;
  // With no published file there is nothing to compare, so one file area shows, as in the mock. The plan picker says why the menu cannot be set yet.
  if (!published) return <section className="panel"><h2>Menu file</h2>
    <div className="file-solo">{incoming ?? <div className="drop" style={{ marginTop: 0 }}>{limits}{chooser('Choose file')}</div>}</div>
    {problem}
    {children}
  </section>;
  // A published file carries Replace file next to Open, with the limits under the card. Replacing is rare, so it gets no
  // upload area of its own. The Replacement slot shows only while a new file is checking: a swap is then in progress.
  // A replacement that can't be used shows as one error line under the card, like a field error: the file panel is the field.
  // It names the file and the reason in one sentence. The × closes it (DESIGN.md: The Dismiss Exception).
  const checking = pendingFile ? incoming : null;
  // A replacement that passed the checks. It shows to passengers only after Publish changes.
  const ready = !pendingFile ? menu?.readyFile ?? null : null;
  const readyCard = ready && <FileCard file={ready} label={<><span className="fm">{fileDetails(ready)}</span>
    <span className="fm ready">Passengers see it after you publish changes</span></>}>
    <a className="secondary compact button-link" href={`/api/v1/staff/dining/menu-files/${ready.id}`} target="_blank" rel="noopener noreferrer">Open{' '}<span className="sr-only">{ready.originalName} (opens in a new tab)</span></a>
    <button type="button" className="secondary compact" disabled={pending} onClick={() => onDismiss(ready.id)}>Remove{' '}<span className="sr-only">{ready.originalName}</span></button>
  </FileCard>;
  return <section className="panel"><h2>Menu file</h2>
    <div className="swap">
      <div className="swap-slot"><p className="slot-label">What passengers see</p>
        <FileCard file={published} label={<><span className="fm">{fileDetails(published)}</span>
          <span className="fm">Published {formatDay(published.createdAt.slice(0, 10)).split(' ').slice(1).join(' ')} by {published.createdByName}</span></>}>
          <a className="secondary compact button-link" href={`/api/v1/staff/dining/menu-files/${published.id}`} target="_blank" rel="noopener noreferrer">Open{' '}<span className="sr-only">{published.originalName} (opens in a new tab)</span></a>
          {!checking && chooser('Replace file')}
        </FileCard>
        {!checking && rejected && <div className="file-result">
          <Icon name="alert" />
          <p role="alert"><b>{rejected.name} can’t be used.</b> {rejected.reason}</p>
          <button type="button" className="dismiss-x" aria-label={`Dismiss the message about ${rejected.name}`} onClick={() => onDismiss(null)}><Icon name="x" /></button>
        </div>}
        {!checking && !ready && limits}
        {!checking && problem}
      </div>
      {checking && <div className="swap-slot"><p className="slot-label">Replacement</p>{checking}{problem}</div>}
      {readyCard && <div className="swap-slot"><p className="slot-label">Ready to publish</p>{readyCard}{limits}</div>}
    </div>
    {children}
  </section>;
}

/** Apply a rotation (D-01 contract Decision 5). */
export function Rotation({ route, navigate, onAuthenticationRequired, listName }: Common & { route: Extract<DiningRoute, { view: 'rotation' }> }) {
  const { restaurant, voyages, state } = useRestaurant(route.restaurantId, onAuthenticationRequired);
  const voyage = pickVoyage(voyages, route.voyageId);
  const [library, setLibrary] = useState<MenuSummary[]>([]);
  // No meal is preselected, so a rotation is never applied to a meal that staff did not choose.
  const [meal, setMeal] = useState<MealPeriod | ''>('');
  const [start, setStart] = useState('');
  // Each entry keeps its own key, so a menu used twice still drags and announces as one row.
  const [entries, setEntries] = useState<{ key: string; id: string }[]>([]);
  const [dragKey, setDragKey] = useState<string | null>(null);
  const [moved, setMoved] = useState('');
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
  // Start on today (ship time) during the voyage, so the rotation does not begin on dates that have passed.
  const shipDay = voyage ? shipToday(voyage.shipTimezone) : '';
  const startDate = start || (voyage ? (shipDay > voyage.startDate && shipDay <= voyage.endDate ? shipDay : voyage.startDate) : '');
  const options = !meal ? [] : library.filter(menu => menu.mealPeriod === meal && (menu.format === 'DISHES' || menu.file?.status === 'PASSED'));
  const nameOf = (id: string) => library.find(menu => menu.id === id)?.name ?? 'Menu';
  const order = entries.map(entry => entry.id);
  const setOrderEntries = (next: { key: string; id: string }[]) => { setEntries(next); setReview(null); };
  function move(key: string, to: number, announce: boolean) {
    const from = entries.findIndex(entry => entry.key === key);
    if (from < 0 || to < 0 || to >= entries.length || from === to) return;
    const next = [...entries];
    const [item] = next.splice(from, 1);
    next.splice(to, 0, item);
    setOrderEntries(next);
    if (announce) {
      setMoved(`${nameOf(item.id)} moved to day ${to + 1}.`);
      window.setTimeout(() => document.getElementById(`rot-handle-${key}`)?.focus(), 0);
    }
  }
  const dates = voyage ? datesBetween(voyage.startDate, voyage.endDate) : [];
  const body = () => ({ voyageId: voyage!.id, mealPeriod: meal as MealPeriod, startDate, menuIds: order });
  const stale = () => setReview(null);
  async function preview() {
    if (!meal) { setFeedback({ tone: 'error', message: 'Choose a meal.' }); return; }
    if (!voyage || order.length === 0) { setFeedback({ tone: 'error', message: `Nothing to review. Add at least one ${lower(meal)} menu.` }); return; }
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
      navigate(menusHash(route.restaurantId, 'plan', voyage.id), { message: `Rotation applied. ${set.length} ${lower(meal as MealPeriod)} ${set.length === 1 ? 'date is' : 'dates are'} set.`,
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
      <div className="venue-head"><div><h1 ref={title} tabIndex={-1}>Apply a rotation</h1>
        {voyage && <p className="venue-sub">{voyage.name} · {formatRange(voyage.startDate, voyage.endDate)}</p>}</div></div>
      <DiningFeedback feedback={feedback} />
      {state === 'loading' && <Loading label="Loading…" />}
      <StateMessage state={state} />
      {state === 'ready' && voyage && <>
        <section className="panel"><div className="field-grid rotation-grid">
          <div><label htmlFor="rot-meal">Meal</label><select id="rot-meal" value={meal} disabled={pending} onChange={event => { setMeal(event.target.value as MealPeriod | ''); setOrderEntries([]); setFeedback(null); }}>
            <option value="">Choose a meal</option>{mealPeriods.map(period => <option key={period} value={period}>{mealLabel(period)}</option>)}</select></div>
          <div><label htmlFor="rot-start">Start on</label><select id="rot-start" value={startDate} disabled={pending} onChange={event => { setStart(event.target.value); stale(); }}>
            {dates.map((date, index) => <option key={date} value={date}>{formatDay(date)} (day {index + 1})</option>)}</select></div>
        </div></section>
        <section className="panel"><div className="panel-head"><div><h2>Menu order</h2></div></div>
          {entries.length > 0 && <ol className="rot">{entries.map((entry, index) => <li key={entry.key}
            className={dragKey === entry.key ? 'is-dragging' : undefined}
            onDragOver={event => { if (!dragKey) return; event.preventDefault(); if (dragKey !== entry.key) move(dragKey, index, false); }}
            onDrop={event => { event.preventDefault(); setDragKey(null); }}>
            {/* Drag the handle, or focus it and use the up and down arrow keys. */}
            <button type="button" id={`rot-handle-${entry.key}`} className="rot-handle" draggable={!pending} disabled={pending}
              aria-label={`Reorder ${nameOf(entry.id)}, day ${index + 1} of ${entries.length}`} aria-describedby="rot-handle-help"
              onDragStart={event => { setDragKey(entry.key); event.dataTransfer.effectAllowed = 'move'; event.dataTransfer.setData('text/plain', entry.key); }}
              onDragEnd={() => setDragKey(null)}
              onKeyDown={event => {
                if (event.key === 'ArrowUp') { event.preventDefault(); move(entry.key, index - 1, true); }
                if (event.key === 'ArrowDown') { event.preventDefault(); move(entry.key, index + 1, true); }
              }}><Icon name="handle" /></button>
            <span className="k">Day {index + 1}</span><span>{nameOf(entry.id)}</span>
            <button type="button" className="text-button" disabled={pending} aria-label={`Remove ${nameOf(entry.id)}, day ${index + 1}`}
              onClick={() => setOrderEntries(entries.filter(item => item.key !== entry.key))}>Remove</button>
          </li>)}</ol>}
          <p id="rot-handle-help" className="sr-only">Use the up and down arrow keys to move this menu.</p>
          <p className="sr-only" role="status" aria-live="polite">{moved}</p>
          {!meal ? <p className="rot-pick-empty">Choose a meal to add its menus.</p>
            : options.length === 0 ? <p className="rot-pick-empty">No {lower(meal)} menus in the library.</p>
            : <div className={entries.length ? 'rot-pick' : 'rot-pick is-first'} role="group" aria-label={`Add a ${lower(meal)} menu`}>
              {options.map(menu => <button key={menu.id} type="button" className="secondary compact" disabled={pending || entries.length >= LIMITS.rotation}
                aria-label={`Add ${menu.name}`}
                onClick={() => { setOrderEntries([...entries, { key: crypto.randomUUID(), id: menu.id }]); setMoved(''); }}><Icon name="plus" />{menu.name}</button>)}
            </div>}
        </section>
        {review && <section className="panel"><div className="panel-head"><div><h2>Review</h2></div></div>
          {skipCount > 0 && <p className="review-skip"><Icon name="alert" /><span>{skipCount} {skipCount === 1 ? 'date is' : 'dates are'} skipped. See the reasons in the list.</span></p>}
          <div className="table-scroll"><table className="lib review-table">
            <thead><tr><th scope="col">Date</th><th scope="col">Menu</th><th scope="col">Result</th></tr></thead>
            <tbody>{review.map(item => <tr key={item.date}><th scope="row">{formatDay(item.date)}</th><td>{item.menuName}</td>
              <td>{item.result === 'SET' ? <span className="result add"><Icon name="check" /><span>Will be set{item.removesChangesAt?.length
                ? <small>Deletes the session changes at {timeList(item.removesChangesAt)}</small> : null}
                {item.followsPlanAt?.length ? <small>{timeList(item.followsPlanAt)} will follow the plan</small> : null}</span></span>
                : <span className="result skip"><Icon name="alert" /><span>Skipped<small>{item.reason}</small></span></span>}</td></tr>)}</tbody>
          </table></div></section>}
        <div className="sticky-actions">
          {review ? <button type="button" className="compact" disabled={pending || setCount === 0} onClick={() => void apply()}>{pending ? 'Applying…' : setCount === 0 ? 'No dates to set' : `Apply to ${setCount} ${setCount === 1 ? 'date' : 'dates'}`}</button>
            : <button type="button" className="compact" disabled={pending} onClick={() => void preview()}>{pending ? 'Checking…' : 'Review'}</button>}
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
  // The chosen different menu, loaded for the preview. It shows only while it matches the current choice.
  const [preview, setPreview] = useState<Menu | null>(null);
  const [adding, setAdding] = useState<{ sectionId: string; name: string; description: string } | null>(null);
  const [open, setOpen] = useState<Set<string>>(new Set());
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const [missing, setMissing] = useState(false);
  const mutation = useMutation();
  const banner = useRef<HTMLDivElement>(null);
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
  useEffect(() => {
    if (mode !== 'DIFFERENT' || !menuId) return;
    let active = true;
    staffApi(`/dining/menus/${menuId}`).then((body: Menu) => { if (active) setPreview(body); }, error => authCheck(error, onAuthenticationRequired));
    return () => { active = false; };
  }, [mode, menuId, onAuthenticationRequired]);
  const shownPreview = mode === 'DIFFERENT' && preview && preview.id === menuId ? preview : null;
  const others = library.filter(menu => session && menu.mealPeriod === session.mealPeriod && menu.id !== base?.menu?.id && (menu.format === 'DISHES' || menu.file?.status === 'PASSED'));
  const replaceOf = (dishId: string) => changes.find((change): change is Extract<Change, { type: 'REPLACE' }> => change.type === 'REPLACE' && change.dishId === dishId);
  const removed = (dishId: string) => changes.some(change => change.type === 'REMOVE' && change.dishId === dishId);
  const undo = (dishId: string) => setChanges(changes.filter(change => change.type === 'ADD' || change.dishId !== dishId));
  const sectionChangeCount = (section: Section) => changes.filter(change => change.type === 'ADD' ? change.sectionId === section.id : section.dishes.some(dish => dish.id === change.dishId)).length;
  const planHash = menusHash(route.restaurantId, 'plan', voyage?.id);
  // Unpublished changes: Cancel, a link, or Back asks first.
  const dirty = Boolean(data?.editable) && (mode !== data!.mode || (mode === 'DIFFERENT' && menuId !== (data!.menuId ?? ''))
    || note !== (data!.note ?? '') || (mode === 'CHANGED' && JSON.stringify(changes) !== JSON.stringify(data!.changes)));
  const [asking, setAsking] = useState<string | null>(null);
  const leavingRef = useLeaveGuard(dirty && !pending, to => setAsking(to));
  async function publish() {
    if (!data || pending) return;
    if (!dirty) { setFeedback({ tone: 'info', message: 'Nothing was published. There are no changes.' }); showBanner(banner); return; }
    const noteProblem = noteError(note);
    if (noteProblem) { setFeedback({ tone: 'error', message: `Nothing was published. Note for this session: ${noteProblem}` }); return; }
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
      <div className="venue-head"><div><h1 ref={title} tabIndex={-1}>{heading}</h1>
        {session && <p className="venue-sub">{formatDay(session.sessionDate)} {session.sessionDate.slice(0, 4)}</p>}</div></div>
      <DiningFeedback feedback={feedback} summaryRef={banner} />
      {state === 'loading' && <Loading label="Loading the session menu…" />}
      <StateMessage state={state} />
      {missing && <p>This session does not exist. <a href={planHash}>Return to the menu plan</a>.</p>}
      {data && session && base && <>
        {!data.editable && <p className="readonly-note"><Icon name="history" /><span>This session has ended. Its menu is read-only.</span></p>}
        <section className="panel mode-panel">
          {/* The edit link names where the base dishes live. The selected card already names the menu, so the dishes need no second heading. */}
          {mode !== 'DIFFERENT' && base.kind === 'PLANNED' && base.menu?.id && <a className="text-link mode-edit" href={`#/restaurants/${route.restaurantId}/menus/${base.menu.id}${voyage ? `?voyage=${voyage.id}` : ''}`}>Edit in library</a>}
          {mode !== 'DIFFERENT' && base.kind === 'PERMANENT' && <a className="text-link mode-edit" href={menusHash(route.restaurantId, 'permanent', voyage?.id)}>Edit permanent menu</a>}
          <fieldset style={{ margin: 0 }} disabled={pending || !data.editable}><legend>What this session uses</legend>
          <div className="format-row">
            {base.menu && <label className="radio-card"><input type="radio" name="mode" checked={mode === 'PLANNED'} onChange={() => setMode('PLANNED')} /><span>{baseName}</span></label>}
            {canChange && <label className="radio-card"><input type="radio" name="mode" checked={mode === 'CHANGED'} onChange={() => setMode('CHANGED')} /><span>{baseName} with changes</span></label>}
            <label className="radio-card"><input type="radio" name="mode" checked={mode === 'DIFFERENT'} onChange={() => setMode('DIFFERENT')} /><span>A different menu</span></label>
          </div>
          {!base.menu && <p className="hint" style={{ marginTop: '.75rem' }}>No menu is planned for this date and the permanent menu has nothing for {lower(session.mealPeriod)}.</p>}
        </fieldset></section>
        {mode === 'PLANNED' && base.menu?.format === 'FILE' && <section className="panel"><p className="hint" style={{ margin: 0 }}>A {base.menu.fileType ?? 'file'} menu. Passengers open the file.</p></section>}
        {mode === 'DIFFERENT' && <section className="panel"><label htmlFor="different-menu">{mealLabel(session.mealPeriod)} menu</label>
          <select id="different-menu" value={menuId} disabled={pending || !data.editable} onChange={event => setMenuId(event.target.value)}>
            <option value="">{others.length ? `Choose a ${lower(session.mealPeriod)} menu` : `No other ${lower(session.mealPeriod)} menus in the library`}</option>
            {others.map(menu => <option key={menu.id} value={menu.id}>{menu.name} ({menuMeta(menu)})</option>)}</select>
          <p className="hint">Other sessions on this date keep the planned menu.</p>
          {/* The same preview as the planned menu, so staff see what passengers will get before they publish. */}
          {shownPreview && <div className="different-preview" aria-label={`${shownPreview.name} preview`}>
            <div className="panel-head"><div><h2>{shownPreview.name}</h2></div>
              <a className="text-link" href={`#/restaurants/${route.restaurantId}/menus/${shownPreview.id}${voyage ? `?voyage=${voyage.id}` : ''}`}>Edit in library</a></div>
            {shownPreview.format === 'FILE' ? <p className="hint">A {shownPreview.file?.detectedType ?? 'file'} menu. Passengers open the file.</p>
              : shownPreview.sections.map(section => <div className="preview-sec" key={section.id}><h3>{section.name}</h3>
                <ul className="preview-list">{section.dishes.map(dish => <li key={dish.id}><span className="nm">{dish.name}</span>{dish.description && <span className="ds">{dish.description}</span>}</li>)}</ul></div>)}
          </div>}
        </section>}
        {/* Both modes show the same section panels. With changes, the rows add Replace, Remove, and Add a dish. */}
        {((mode === 'CHANGED' && canChange) || (mode === 'PLANNED' && base.menu?.format === 'DISHES')) && base.menu!.sections.map(section => {
          const changing = mode === 'CHANGED';
          const count = changing ? sectionChangeCount(section) : 0;
          const expanded = open.has(section.id!);
          return <section className="panel" key={section.id}>
            <div className="panel-head"><div><h2>{section.name}{count > 0 && <span className="status-chip status-late" style={{ marginLeft: 8, verticalAlign: 3 }}>{count} {count === 1 ? 'change' : 'changes'}</span>}</h2></div>
              {/* Expand and Collapse change only this editor view. Passengers see the published menu either way. */}
              {expanded
                ? <button type="button" className="text-button" aria-expanded="true" aria-label={`Collapse ${section.name}`}
                  onClick={() => { const next = new Set(open); next.delete(section.id!); setOpen(next); }}>Collapse</button>
                : <button type="button" className="text-button" aria-expanded="false" aria-label={`Expand ${section.name}`}
                  onClick={() => setOpen(new Set([...open, section.id!]))}>Expand</button>}</div>
            {expanded && !changing && <ul className="ov-list">{section.dishes.map(dish =>
              <li key={dish.id}><span className="nm">{dish.name}</span>{dish.description && <span className="ds">{dish.description}</span>}</li>)}</ul>}
            {expanded && changing && <>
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
                    <span className="edit-acts"><button type="button" className="secondary compact" disabled={!adding.name.trim()} onClick={() => { const draft = adding; setChanges([...changes, { type: 'ADD', sectionId: section.id!, name: draft.name, description: draft.description }]); setAdding(null); }}>Add</button>
                      <button type="button" className="text-button" aria-label="Cancel new dish" onClick={() => setAdding(null)}>Cancel</button></span>
                  </div></li>}
              </ul>
              {data.editable && adding?.sectionId !== section.id && <div className="add-line"><button type="button" className="text-button"
                onClick={() => { setAdding({ sectionId: section.id!, name: '', description: '' }); window.setTimeout(() => document.getElementById(`add-${section.id}`)?.focus(), 0); }}>Add a dish to {section.name}</button></div>}
            </>}
          </section>;
        })}
        <section className="panel"><label htmlFor="session-note">Note for this session <span className="label-note">(optional)</span></label>
          <textarea id="session-note" rows={2} value={note} disabled={pending || !data.editable} onChange={event => setNote(event.target.value)} /></section>
        {data.editable && <div className="sticky-actions">
          <button type="button" className="compact" disabled={pending} onClick={() => void publish()}>{pending ? 'Publishing…' : 'Publish changes'}</button>
          <button type="button" className="secondary compact" disabled={pending} onClick={() => { if (dirty) setAsking(planHash); else navigate(planHash); }}>Cancel</button>
        </div>}
        {asking !== null && <LeaveDialog title="Leave without publishing?" text="Your changes to this session menu are not published. Passengers still see the published menu."
          action="Leave without publishing" onKeep={() => setAsking(null)}
          onLeave={() => { const to = asking; setAsking(null); leavingRef.current = true; if (to === planHash) navigate(planHash); else window.location.assign(to); }} />}
      </>}
    </div>
  </section>;
}
