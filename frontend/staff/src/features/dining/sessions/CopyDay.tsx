import { useEffect, useRef, useState } from 'react';
import { staffApi, StaffApiError } from '../../../shared/staffApi';
import { admissionLabel, datesBetween, formatDay, mealLabel, schedulable, shipToday } from '../diningModel';
import type { Restaurant, Session, Voyage } from '../diningModel';
import { DiningFeedback, errorMessage, isDenied, restaurantHash } from '../diningShared';
import type { DiningRoute, Feedback, Navigate } from '../diningShared';
import { ReviewDialog, copyNotice, createBatch, itemFromSession, itemsForDates, previewBatch, relativeBooking } from './diningBatch';
import type { BatchItem, BatchResult } from './diningBatch';

/** The dates that can receive copies: later voyage dates on which a session can start. The source date is not a target. */
export function copyTargets(voyage: Voyage, source: string) {
  const today = shipToday(voyage.shipTimezone);
  return schedulable(voyage) ? datesBetween(voyage.startDate, voyage.endDate).filter(date => date >= today && date !== source) : [];
}

/** R-01.1 mock B: copy the sessions of one date to other dates of the same voyage. */
export function CopyDay({ route, listName, navigate, onAuthenticationRequired }: {
  route: Extract<DiningRoute, { view: 'copy' }>; listName: string; navigate: Navigate; onAuthenticationRequired: () => void;
}) {
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [voyage, setVoyage] = useState<Voyage | null>(null);
  const [sources, setSources] = useState<Session[]>([]);
  const [selected, setSelected] = useState<string[]>([]);
  const [targets, setTargets] = useState<string[]>([]);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'no-access' | 'unavailable' | 'failed'>('loading');
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [review, setReview] = useState<{ items: BatchItem[]; results: BatchResult[] } | null>(null);
  const [reviewFeedback, setReviewFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const title = useRef<HTMLHeadingElement>(null);
  const summary = useRef<HTMLDivElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  const source = route.date ?? '';
  const backHash = (date = source) => restaurantHash(route.restaurantId, voyage?.id ?? route.voyageId, date || undefined);

  const fail = (error: unknown) => { if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired(); };
  useEffect(() => {
    let active = true;
    (async () => {
      try {
        const [restaurants, voyageList] = await Promise.all([staffApi('/dining/restaurants'), staffApi('/dining/voyages')]);
        if (!active) return;
        const foundRestaurant = (restaurants.items as Restaurant[]).find(item => item.id === route.restaurantId);
        const foundVoyage = (voyageList.items as Voyage[]).find(item => item.id === route.voyageId);
        if (!foundRestaurant || !foundVoyage || !source) { setState('missing'); return; }
        setRestaurant(foundRestaurant);
        setVoyage(foundVoyage);
        // R-07.4: staff with reservation access only can read sessions but not change them. The server still checks each write.
        if (foundRestaurant.sessionsManage === false) { setState('no-access'); return; }
        const sessions: Session[] = (await staffApi(`/dining/restaurants/${foundRestaurant.id}/sessions?voyageId=${foundVoyage.id}`)).items;
        if (!active) return;
        const day = sessions.filter(session => session.sessionDate === source);
        const dates = copyTargets(foundVoyage, source);
        setSources(day);
        // Sessions and target dates start selected (mock B2).
        setSelected(day.map(session => session.id));
        setTargets(dates);
        setState(day.length > 0 && dates.length > 0 ? 'ready' : 'unavailable');
      } catch (error) {
        if (!active) return;
        fail(error);
        if (isDenied(error)) setState('no-access');
        else { setFeedback({ tone: 'error', message: errorMessage(error) }); setState('failed'); }
      } finally { if (active) window.setTimeout(() => title.current?.focus(), 0); }
    })();
    return () => { active = false; };
    // The route is fixed for this page. The parent remounts the page for another route.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const allTargets = voyage ? copyTargets(voyage, source) : [];
  const chosenSources = sources.filter(session => selected.includes(session.id));
  const chosenTargets = allTargets.filter(date => targets.includes(date));
  const copies = chosenSources.length * chosenTargets.length;
  const items = (): BatchItem[] => chosenTargets.flatMap(date => chosenSources.flatMap(session => itemsForDates(itemFromSession(session), [date])));

  function failed(error: unknown, inDialog: boolean) {
    fail(error);
    const message = error instanceof StaffApiError && error.status === 400
      ? 'Nothing was saved. One or more copies are not valid. Check the selection, then review again.'
      : isDenied(error) ? 'Nothing was saved. You do not have permission to manage sessions at this restaurant.'
      : `Nothing was saved. ${errorMessage(error)}`;
    if (inDialog) setReviewFeedback({ tone: 'error', message });
    else { setFeedback({ tone: 'error', message }); window.setTimeout(() => summary.current?.focus(), 0); }
  }
  async function startReview() {
    if (pending || copies === 0 || !restaurant || !voyage) return;
    const batch = items();
    setPending(true);
    setFeedback(null);
    setReviewFeedback(null);
    try { setReview({ items: batch, results: await previewBatch(restaurant.id, voyage.id, batch) }); }
    catch (error) { failed(error, false); }
    finally { setPending(false); }
  }
  async function confirm() {
    if (pending || !review || !restaurant || !voyage) return;
    const serialized = JSON.stringify({ path: 'copy', voyage: voyage.id, items: review.items });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    setPending(true);
    setReviewFeedback(null);
    try {
      const results = await createBatch(restaurant.id, voyage.id, review.items, mutation.current.id);
      const added = results.filter(result => result.outcome === 'ADDED');
      if (added.length === 0) {
        setReview({ items: review.items, results });
        setReviewFeedback({ tone: 'warning', message: 'Nothing was added. The sessions changed after the review.' });
        return;
      }
      const first = [...added].map(result => review.items[result.index].sessionDate).sort()[0];
      navigate(backHash(first), copyNotice(source, review.items, results));
    } catch (error) { failed(error, true); }
    finally { setPending(false); }
  }

  const heading = source ? `Copy sessions from ${formatDay(source)}` : 'Copy sessions';
  return <section aria-busy={state === 'loading' || pending} className="account-workspace form-page">
    <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/restaurants">{listName}</a></li>
      {restaurant && <li><a href={backHash()}>{restaurant.name}</a></li>}
      <li><span aria-current="page">Copy sessions</span></li>
    </ol></nav>
    <h1 ref={title} tabIndex={-1}>{heading}</h1>
    <DiningFeedback feedback={feedback} summaryRef={summary} />
    {state === 'loading' && <><p role="status" className="sr-only">Loading sessions…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /></div></>}
    {state === 'missing' && <p>This restaurant, voyage, or date does not exist. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'no-access' && <p>You can’t copy sessions at this restaurant. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'unavailable' && <p>You cannot copy this date. It has no sessions, or no other voyage date can take a session. <a href={backHash()}>Return to the restaurant</a>.</p>}
    {state === 'ready' && <form className="session-form" noValidate onSubmit={event => { event.preventDefault(); void startReview(); }}>
      <fieldset disabled={pending}><legend>Sessions to copy</legend>
        <p className="hint fieldset-hint">Each copy is its own session with the same times, seats, and admission. You can change or delete each one later.</p>
        <ul className="source-list">{sources.map(session => {
          const custom = relativeBooking(itemFromSession(session));
          return <li key={session.id}><label className="source-option">
            <input type="checkbox" checked={selected.includes(session.id)} onChange={event => setSelected(previous =>
              event.target.checked ? [...previous, session.id] : previous.filter(id => id !== session.id))} />
            <span><span className="s-name">{mealLabel(session.mealPeriod)}, {session.localStart}–{session.localEnd}</span>
              <span className="s-meta">{session.seats} seats · {admissionLabel(session.admissionType)}{custom && ` · Custom booking times: ${custom}`}</span></span>
          </label></li>;
        })}</ul>
      </fieldset>
      <fieldset disabled={pending}><legend>Copy to</legend>
        <ul className="date-choices" aria-label="Copy to">{allTargets.map(date => <li key={date}><label className="date-choice">
          <input type="checkbox" checked={targets.includes(date)} onChange={event => setTargets(previous =>
            event.target.checked ? [...previous, date] : previous.filter(item => item !== date))} />
          <span>{formatDay(date)}{date === shipToday(voyage!.shipTimezone) && <small>Today</small>}</span></label></li>)}</ul>
        <p className="choice-tools">
          <button type="button" className="text-button" onClick={() => setTargets(allTargets)}>Select all</button>
          <button type="button" className="text-button" onClick={() => setTargets([])}>Clear</button>
          <span className="count" aria-live="polite">{copies} {copies === 1 ? 'copy' : 'copies'}</span></p>
        <p className="rule-note">Custom booking times move with each date. Sessions with default booking times use the default times on each date.</p>
      </fieldset>
      <div className="inline-actions">
        <button type="submit" disabled={pending || copies === 0}>{pending ? 'Preparing review…' : `Review ${copies} ${copies === 1 ? 'copy' : 'copies'}`}</button>
        <button type="button" className="secondary" disabled={pending} onClick={() => navigate(backHash())}>Cancel</button>
      </div>
    </form>}
    {review && <ReviewDialog title={`Review copies from ${formatDay(source)}`} items={review.items} results={review.results} withSession unit="session"
      pending={pending} feedback={reviewFeedback} onBack={() => { if (!pending) setReview(null); }} onConfirm={() => void confirm()} />}
  </section>;
}
