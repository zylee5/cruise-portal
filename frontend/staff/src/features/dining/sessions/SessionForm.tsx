import { useCallback, useEffect, useRef, useState } from 'react';
import { staffApi, StaffApiError } from '../../../shared/staffApi';
import { AccountActionDialog } from '../../../shared/AccountActionDialog';
import { admissionLabel, admissionTypes, bookingDates, closingTimes, datesBetween, defaultCloses, defaultOpens, formatDateTime, formatDay,
  formatRange, mealLabel, mealPeriods, openingTimes, quarterHours, schedulable, seatsError, sessionStatus, sessionTitle, shipNow, shipToday, utcOffset } from '../diningModel';
import type { AdmissionType, MealPeriod, Restaurant, Session, Voyage } from '../diningModel';
import { ClockIcon, DiningFeedback, LockIcon, errorMessage, isCode, isDenied, restaurantHash } from '../diningShared';
import type { DiningRoute, Feedback, FeedbackItem, Navigate } from '../diningShared';
import { RepeatFacts, ReviewDialog, createBatch, relativeBooking, itemsForDates, previewBatch, repeatNotice } from './diningBatch';
import type { BatchItem, BatchResult } from './diningBatch';

type Route = Extract<DiningRoute, { view: 'session-create' | 'session-edit' }>;
type Draft = {
  sessionDate: string; mealPeriod: MealPeriod | ''; localStart: string; localEnd: string;
  customValues: boolean; seats: string; admissionType: AdmissionType;
  customBooking: boolean; opensDate: string; opensTime: string; closesDate: string; closesTime: string;
};
const fields = {
  sessionDate: { id: 's-date', label: 'Date' }, mealPeriod: { id: 's-meal-0', label: 'Meal period' },
  localStart: { id: 's-start', label: 'Start' }, localEnd: { id: 's-end', label: 'End' },
  seats: { id: 's-seats', label: 'Seats' }, admissionType: { id: 's-admission', label: 'Admission' },
  bookingOpensLocal: { id: 's-open-date', label: 'Booking opens' }, bookingClosesLocal: { id: 's-close-date', label: 'Booking closes' },
} as const;
type Field = keyof typeof fields;
type Errors = Partial<Record<Field, string>>;
const advice: Record<Field, string> = {
  sessionDate: 'Select a date of the voyage.', mealPeriod: 'Select a meal period.', localStart: 'Enter a valid start time.',
  localEnd: 'Enter an end time after the start time, on the same date.', seats: 'Enter a whole number from 1 to 1,000.',
  admissionType: 'Select an admission type.', bookingOpensLocal: 'Select an opening time before the closing time.',
  bookingClosesLocal: 'Select a closing time after the opening time and not after the session start.',
};
const ruleText = 'Bookings open at 00:00 two days before the session and close 30 minutes before it starts.';
// Amendment 3: only passengers of an active voyage can reserve (PRD §8.2), so an opening before the voyage start does not apply to them.
const preVoyageText = 'Passengers can book only after the voyage starts and they board.';

function fromSession(session: Session, restaurant: Restaurant): Draft {
  const opens = session.effectiveBookingOpensLocal ?? defaultOpens(session.sessionDate);
  const closes = session.effectiveBookingClosesLocal ?? defaultCloses(session.sessionDate, session.localStart);
  return {
    sessionDate: session.sessionDate, mealPeriod: session.mealPeriod, localStart: session.localStart, localEnd: session.localEnd,
    customValues: session.seats !== restaurant.defaultSeats || session.admissionType !== restaurant.defaultAdmissionType,
    seats: String(session.seats), admissionType: session.admissionType,
    customBooking: session.bookingOpensLocal !== null || session.bookingClosesLocal !== null,
    opensDate: opens.slice(0, 10), opensTime: opens.slice(11, 16), closesDate: closes.slice(0, 10), closesTime: closes.slice(11, 16),
  };
}
/** Values that the session receives. A clear checkbox sends the restaurant values or the default booking times. */
function effective(draft: Draft, restaurant: Restaurant) {
  const admission = draft.customValues ? draft.admissionType : restaurant.defaultAdmissionType;
  const opens = draft.opensDate && draft.opensTime ? `${draft.opensDate}T${draft.opensTime}` : '';
  const closes = draft.closesDate && draft.closesTime ? `${draft.closesDate}T${draft.closesTime}` : '';
  const booking = admission !== 'WALK_IN_ONLY' && draft.customBooking;
  return { admission, seats: draft.customValues ? draft.seats.trim() : String(restaurant.defaultSeats), booking, opens, closes };
}

function validate(draft: Draft, restaurant: Restaurant, voyage: Voyage, locked: boolean, activePlaces = 0): Errors {
  const errors: Errors = {};
  const values = effective(draft, restaurant);
  if (!locked) {
    if (!draft.sessionDate || draft.sessionDate < voyage.startDate || draft.sessionDate > voyage.endDate) errors.sessionDate = advice.sessionDate;
    if (!draft.mealPeriod) errors.mealPeriod = advice.mealPeriod;
    if (!draft.localStart) errors.localStart = 'Select the start time.';
    else if (draft.sessionDate && `${draft.sessionDate}T${draft.localStart}` <= shipNow(voyage.shipTimezone)) errors.localStart = 'Select a start time in the future.';
    if (!draft.localEnd) errors.localEnd = 'Select the end time.';
    else if (draft.localStart && draft.localEnd <= draft.localStart) errors.localEnd = 'Select an end time after the start time. A session cannot cross midnight.';
  }
  const seats = seatsError(values.seats);
  if (seats) errors.seats = seats;
  else if (Number(values.seats) < activePlaces) errors.seats = `Enter ${activePlaces} or more. Passengers hold ${activePlaces} reserved ${activePlaces === 1 ? 'place' : 'places'}.`;
  return { ...errors, ...bookingErrors(draft, restaurant) };
}

/** Booking-time errors. The form shows them at once, also after a date or start change (Amendment 5). */
function bookingErrors(draft: Draft, restaurant: Restaurant): Errors {
  const errors: Errors = {};
  const values = effective(draft, restaurant);
  if (values.booking && draft.sessionDate && draft.localStart) {
    const start = `${draft.sessionDate}T${draft.localStart}`;
    if (!values.opens) errors.bookingOpensLocal = 'Select the date and time when booking opens.';
    else if (values.opens < defaultOpens(draft.sessionDate)) errors.bookingOpensLocal = `Select ${formatDateTime(defaultOpens(draft.sessionDate))} or later.`;
    if (!values.closes) errors.bookingClosesLocal = 'Select the date and time when booking closes.';
    else if (values.closes > start) errors.bookingClosesLocal = `Select ${formatDateTime(start)} or earlier. Booking must close by the session start.`;
    if (values.opens && values.closes && values.opens >= values.closes && !errors.bookingClosesLocal) {
      errors.bookingOpensLocal = 'Select an opening time before the closing time.';
    }
  }
  return errors;
}

/** Values to compare after a revision conflict, in the words the form uses. */
function shown(session: Session): Record<Field, string> {
  return {
    sessionDate: formatDay(session.sessionDate), mealPeriod: mealLabel(session.mealPeriod), localStart: session.localStart, localEnd: session.localEnd,
    seats: String(session.seats), admissionType: admissionLabel(session.admissionType),
    bookingOpensLocal: session.effectiveBookingOpensLocal ? formatDateTime(session.effectiveBookingOpensLocal) : 'none',
    bookingClosesLocal: session.effectiveBookingClosesLocal ? formatDateTime(session.effectiveBookingClosesLocal) : 'none',
  };
}

export function SessionForm({ route, listName, navigate, onAuthenticationRequired }: {
  route: Route; listName: string; navigate: Navigate; onAuthenticationRequired: () => void;
}) {
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [voyage, setVoyage] = useState<Voyage | null>(null);
  const [opened, setOpened] = useState<Session | null>(null);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'no-access' | 'read-only' | 'failed'>('loading');
  const [errors, setErrors] = useState<Errors>({});
  const [changed, setChanged] = useState<Partial<Record<Field, string>>>({});
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [dialogFeedback, setDialogFeedback] = useState<Feedback>(null);
  const [pending, setPending] = useState(false);
  const [confirming, setConfirming] = useState(false);
  // R-01.1 repeat: other dates for a new session, and the review before the save.
  const [repeat, setRepeat] = useState(false);
  const [otherDates, setOtherDates] = useState<string[]>([]);
  const [review, setReview] = useState<{ items: BatchItem[]; results: BatchResult[] } | null>(null);
  const [reviewFeedback, setReviewFeedback] = useState<Feedback>(null);
  const title = useRef<HTMLHeadingElement>(null);
  const summary = useRef<HTMLDivElement>(null);
  const mutation = useRef<{ serialized: string; id: string } | null>(null);
  const editing = route.view === 'session-edit';
  const sessionId = route.view === 'session-edit' ? route.sessionId : null;
  const routeDate = route.view === 'session-create' ? route.date : undefined;

  const fail = useCallback((error: unknown) => {
    if (error instanceof StaffApiError && error.status === 401) onAuthenticationRequired();
  }, [onAuthenticationRequired]);
  const listSessions = useCallback(async (voyageId: string) =>
    (await staffApi(`/dining/restaurants/${route.restaurantId}/sessions?voyageId=${voyageId}`)).items as Session[], [route.restaurantId]);

  useEffect(() => {
    let active = true;
    (async () => {
      try {
        const [restaurants, voyageList] = await Promise.all([staffApi('/dining/restaurants'), staffApi('/dining/voyages')]);
        if (!active) return;
        const foundRestaurant = (restaurants.items as Restaurant[]).find(item => item.id === route.restaurantId);
        const foundVoyage = (voyageList.items as Voyage[]).find(item => item.id === route.voyageId);
        if (!foundRestaurant || !foundVoyage) { setState('missing'); return; }
        setRestaurant(foundRestaurant);
        setVoyage(foundVoyage);
        // R-07.4: staff with reservation access only can read sessions but not change them. The server still checks each write.
        if (foundRestaurant.sessionsManage === false) { setState('no-access'); return; }
        const items = await listSessions(foundVoyage.id);
        if (!active) return;
        if (sessionId) {
          const session = items.find(item => item.id === sessionId);
          if (!session) { setState('missing'); return; }
          setOpened(session);
          setDraft(fromSession(session, foundRestaurant));
          setState(session.editable && sessionStatus(session) !== 'ended' ? 'ready' : 'read-only');
        } else {
          if (!schedulable(foundVoyage)) { setState('read-only'); return; }
          const dates = datesBetween(foundVoyage.startDate, foundVoyage.endDate).filter(date => date >= shipToday(foundVoyage.shipTimezone));
          setDraft({ sessionDate: routeDate && dates.includes(routeDate) ? routeDate : dates[0] ?? '', mealPeriod: '', localStart: '', localEnd: '',
            customValues: false, seats: String(foundRestaurant.defaultSeats), admissionType: foundRestaurant.defaultAdmissionType,
            customBooking: false, opensDate: '', opensTime: '', closesDate: '', closesTime: '' });
          setState(dates.length ? 'ready' : 'read-only');
        }
      } catch (error) {
        if (!active) return;
        fail(error);
        if (isDenied(error)) setState('no-access');
        else { setFeedback({ tone: 'error', message: errorMessage(error) }); setState('failed'); }
      } finally { if (active) window.setTimeout(() => title.current?.focus(), 0); }
    })();
    return () => { active = false; };
    // The route is fixed for this page. The parent remounts the form for another route.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const focusSummary = () => window.setTimeout(() => summary.current?.focus(), 0);
  const backHash = (date?: string) => restaurantHash(route.restaurantId, voyage?.id ?? route.voyageId, date ?? draft?.sessionDate ?? routeDate);
  const started = Boolean(opened && sessionStatus(opened) !== 'scheduled');
  // R-03 Decision 8: the date, meal period, and times stay fixed while passengers hold places.
  const reserved = Boolean(opened && opened.activePlaces > 0);
  const timeLocked = started || reserved;

  function update(patch: Partial<Draft>, touched: Field[]) {
    setDraft(previous => previous && { ...previous, ...patch });
    setErrors(previous => { const next = { ...previous }; touched.forEach(field => delete next[field]); return next; });
  }
  function showErrors(next: Errors, message: string, extra: FeedbackItem[] = []) {
    setErrors(next);
    setFeedback({ tone: 'error', message, items: [...extra, ...Object.entries(next).map(([field, text]) => ({
      href: `#${fields[field as Field].id}`, text: `${fields[field as Field].label}: ${text}` }))] });
    focusSummary();
  }
  function toggleBooking(checked: boolean) {
    if (!draft) return;
    const patch: Partial<Draft> = { customBooking: checked };
    // The fields start with the default times. Typed values stay until the page closes.
    if (checked && !draft.opensDate && draft.sessionDate && draft.localStart) {
      const opens = defaultOpens(draft.sessionDate);
      const closes = defaultCloses(draft.sessionDate, draft.localStart);
      Object.assign(patch, { opensDate: opens.slice(0, 10), opensTime: opens.slice(11, 16), closesDate: closes.slice(0, 10), closesTime: closes.slice(11, 16) });
    }
    update(patch, ['bookingOpensLocal', 'bookingClosesLocal']);
  }

  async function save() {
    if (pending || !draft || !restaurant || !voyage) return;
    const invalid = validate(draft, restaurant, voyage, timeLocked, opened?.activePlaces ?? 0);
    if (Object.keys(invalid).length) {
      showErrors(invalid, Object.keys(invalid).length === 1 ? 'Correct this problem:' : 'Correct these problems:');
      return;
    }
    const values = effective(draft, restaurant);
    const body: Record<string, unknown> = {
      sessionDate: draft.sessionDate, mealPeriod: draft.mealPeriod, localStart: draft.localStart, localEnd: draft.localEnd,
      seats: Number(values.seats), admissionType: values.admission,
      bookingOpensLocal: values.booking && values.opens !== defaultOpens(draft.sessionDate) ? values.opens : null,
      bookingClosesLocal: values.booking && values.closes !== defaultCloses(draft.sessionDate, draft.localStart) ? values.closes : null,
    };
    const others = repeatDates();
    if (!opened && others.length > 0) {
      await reviewRepeat(body as unknown as BatchItem, others);
      return;
    }
    if (opened) body.expectedRevision = opened.revision;
    else body.voyageId = voyage.id;
    const path = opened ? `/dining/sessions/${opened.id}` : `/dining/restaurants/${restaurant.id}/sessions`;
    const method = opened ? 'PUT' : 'POST';
    const serialized = JSON.stringify({ path, method, body });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    setPending(true);
    setFeedback(null);
    setChanged({});
    try {
      const saved: Session = await staffApi(path, method, { ...body, mutationId: mutation.current.id });
      navigate(backHash(saved.sessionDate), `${opened ? 'Session saved' : 'Session added'}: ${sessionTitle(saved)}–${saved.localEnd}.`);
    } catch (error) { await handleWriteError(error, draft); }
    finally { setPending(false); }
  }

  /** The selected other dates that still apply: never the main date, and only dates that the form still offers. */
  function repeatDates() {
    if (!repeat || !draft || !voyage || opened) return [];
    const today = shipToday(voyage.shipTimezone);
    return otherDates.filter(date => date !== draft.sessionDate && date >= today && date >= voyage.startDate && date <= voyage.endDate).sort();
  }
  async function reviewRepeat(source: BatchItem, others: string[]) {
    if (!restaurant || !voyage) return;
    const items = itemsForDates(source, [source.sessionDate, ...others].sort());
    setPending(true);
    setFeedback(null);
    setReviewFeedback(null);
    try {
      setReview({ items, results: await previewBatch(restaurant.id, voyage.id, items) });
    } catch (error) { batchFailed(error, false); }
    finally { setPending(false); }
  }
  async function confirmRepeat() {
    if (pending || !review || !restaurant || !voyage) return;
    const serialized = JSON.stringify({ path: 'batch', voyage: voyage.id, items: review.items });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    setPending(true);
    setReviewFeedback(null);
    try {
      const results = await createBatch(restaurant.id, voyage.id, review.items, mutation.current.id);
      const added = results.filter(result => result.outcome === 'ADDED');
      if (added.length === 0) {
        // Every item became invalid after the review. Show the new reasons; nothing was saved.
        setReview({ items: review.items, results });
        setReviewFeedback({ tone: 'warning', message: 'Nothing was added. The sessions changed after the review.' });
        return;
      }
      const first = review.items[Math.min(...added.map(result => result.index))].sessionDate;
      navigate(backHash(first), repeatNotice(review.items, results));
    } catch (error) { batchFailed(error, true); }
    finally { setPending(false); }
  }
  /** A request error stops the whole batch. Nothing is saved. */
  function batchFailed(error: unknown, inDialog: boolean) {
    fail(error);
    const message = error instanceof StaffApiError && error.status === 400
      ? 'Nothing was saved. One or more session values are not valid. Check the form, then review again.'
      : isDenied(error) ? 'Nothing was saved. You do not have permission to manage sessions at this restaurant.'
      : `Nothing was saved. ${errorMessage(error)}`;
    if (inDialog) setReviewFeedback({ tone: 'error', message });
    else { setFeedback({ tone: 'error', message }); focusSummary(); }
  }

  async function handleWriteError(error: unknown, attempted: Draft) {
    fail(error);
    if (isCode(error, 'REVISION_CONFLICT')) { await reloadAfterConflict(); return; }
    if (isCode(error, 'SESSION_OVERLAP') && voyage && restaurant) {
      let other: Session | undefined;
      try {
        const latest = await listSessions(voyage.id);
        other = latest.find(item => item.id !== opened?.id && item.sessionDate === attempted.sessionDate
          && item.localStart < attempted.localEnd && attempted.localStart < item.localEnd);
      } catch { /* The message below still explains the problem. */ }
      setErrors({ localStart: 'This time overlaps another session.', localEnd: 'This time overlaps another session.' });
      setFeedback({ tone: 'error', message: `Nothing was saved. This session overlaps another session at ${restaurant.name}:`, items: [{ href: '#s-start',
        text: `${other ? `${mealLabel(other.mealPeriod)}, ${formatDay(other.sessionDate)}, ${other.localStart}–${other.localEnd}.` : 'Another session at this time.'} Change the start or end time. A session can start when another one ends.` }] });
      focusSummary();
      return;
    }
    if (error instanceof StaffApiError && error.status === 400 && error.fields.length) {
      const next: Errors = {};
      for (const field of error.fields) if (field in fields) next[field as Field] = advice[field as Field];
      showErrors(next, Object.keys(next).length === 1 ? 'Nothing was saved. Correct this problem:' : 'Nothing was saved. Correct these problems:');
      return;
    }
    if (isCode(error, 'SESSION_NOT_FOUND')) {
      setFeedback({ tone: 'error', message: 'Nothing was saved. This session no longer exists. Another staff member deleted it.' });
      setState('missing');
    } else if (isDenied(error)) {
      setFeedback({ tone: 'error', message: 'Nothing was saved. You do not have permission to manage sessions at this restaurant.' });
    } else {
      setFeedback({ tone: 'error', message: `Nothing was saved. ${errorMessage(error)}` });
    }
    focusSummary();
  }

  async function reloadAfterConflict() {
    if (!voyage || !restaurant || !opened) return;
    setConfirming(false);
    try {
      const latest = (await listSessions(voyage.id)).find(item => item.id === opened.id);
      if (!latest) {
        setFeedback({ tone: 'error', message: 'Nothing was saved. This session no longer exists. Another staff member deleted it.' });
        setState('missing');
        focusSummary();
        return;
      }
      const before = shown(opened);
      const after = shown(latest);
      const notes: Partial<Record<Field, string>> = {};
      (Object.keys(fields) as Field[]).forEach(field => {
        if (before[field] !== after[field]) notes[field] = `Changed to ${after[field]}. It was ${before[field]} when you opened this page.`;
      });
      const next = fromSession(latest, restaurant);
      if (notes.seats || notes.admissionType) next.customValues = true;
      if ((notes.bookingOpensLocal || notes.bookingClosesLocal) && latest.admissionType !== 'WALK_IN_ONLY') next.customBooking = true;
      setOpened(latest);
      setDraft(next);
      setChanged(notes);
      setErrors({});
      mutation.current = null;
      const items = Object.keys(notes).map(field => ({ href: `#${fields[field as Field].id}`, text: fields[field as Field].label }));
      setFeedback({ tone: 'warning', items, message: items.length
        ? 'Nothing was saved. Another staff member changed this session while you were editing. The form now shows their values:'
        : 'Nothing was saved. Another staff member saved this session while you were editing. The form now shows the latest values.' });
      if (!latest.editable || sessionStatus(latest) === 'ended') setState('read-only');
      focusSummary();
    } catch (error) {
      fail(error);
      setFeedback({ tone: 'error', message: errorMessage(error) });
      focusSummary();
    }
  }

  async function remove() {
    if (pending || !opened) return;
    const body = { expectedRevision: opened.revision, confirmed: true };
    const serialized = JSON.stringify({ path: 'delete', id: opened.id, body });
    if (mutation.current?.serialized !== serialized) mutation.current = { serialized, id: crypto.randomUUID() };
    setPending(true);
    setDialogFeedback(null);
    try {
      await staffApi(`/dining/sessions/${opened.id}/delete`, 'POST', { ...body, mutationId: mutation.current.id });
      navigate(backHash(opened.sessionDate), `Session deleted: ${sessionTitle(opened)}–${opened.localEnd}.`);
    } catch (error) {
      fail(error);
      if (isCode(error, 'REVISION_CONFLICT')) await reloadAfterConflict();
      else if (isCode(error, 'SESSION_NOT_FOUND')) navigate(backHash(opened.sessionDate), 'This session was already deleted.');
      else setDialogFeedback({ tone: 'error', message: `Nothing was deleted. ${errorMessage(error)}` });
    } finally { setPending(false); }
  }

  const heading = editing ? (opened ? `Edit ${sessionTitle(opened).replace(/^\w+/u, word => word.toLowerCase())}` : 'Edit session') : 'Add session';
  const breadcrumb = <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
    <li><a href="#/restaurants">{listName}</a></li>
    {restaurant && <li><a href={backHash(opened?.sessionDate)}>{restaurant.name}</a></li>}
    <li><span aria-current="page">{heading}</span></li>
  </ol></nav>;
  if (state !== 'ready' || !draft || !restaurant || !voyage) {
    return <section aria-busy={state === 'loading'} className="account-workspace form-page">
      {breadcrumb}<div className="venue-head"><div>
      <h1 ref={title} tabIndex={-1}>{heading}</h1>
      {voyage && <p className="venue-sub">{voyage.name} · {formatRange(voyage.startDate, voyage.endDate)}</p>}
    </div></div>
      <DiningFeedback feedback={feedback} summaryRef={summary} />
      {state === 'loading' && <><p role="status" className="sr-only">Loading session…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /><span /></div></>}
      {state === 'missing' && <p>This session or voyage does not exist. <a href={backHash()}>Return to the restaurant</a>.</p>}
      {state === 'no-access' && <p>You can’t add or change sessions at this restaurant. <a href="#/restaurants">Return to restaurants</a>.</p>}
      {state === 'read-only' && <p className="readonly-note"><LockIcon /><span>{editing ? 'This session has ended or its voyage is completed. You cannot change it.'
        : 'You cannot add a session to this voyage. It is completed, or no voyage date is left.'} <a href={backHash()}>Return to the restaurant</a>.</span></p>}
    </section>;
  }

  const values = effective(draft, restaurant);
  const today = shipToday(voyage.shipTimezone);
  const dateOptions = datesBetween(voyage.startDate, voyage.endDate).filter(date => date >= today || date === opened?.sessionDate);
  const start = draft.sessionDate && draft.localStart ? `${draft.sessionDate}T${draft.localStart}` : '';
  const defaultOpen = draft.sessionDate ? defaultOpens(draft.sessionDate) : '';
  const defaultClose = start ? defaultCloses(draft.sessionDate, draft.localStart) : '';
  // Submit errors, plus booking-time errors that the current values cause now.
  const shownErrors: Errors = { ...bookingErrors(draft, restaurant), ...errors };
  const describe = (field: Field, ...hints: (string | false | undefined)[]) => [changed[field] ? `${fields[field].id}-changed` : undefined, ...hints,
    shownErrors[field] ? `${fields[field].id}-error` : undefined].filter(Boolean).join(' ') || undefined;
  const fieldClass = (field: Field) => changed[field] ? 'changed-field' : undefined;
  const notes = (field: Field) => <>
    {changed[field] && <p className="changed-note" id={`${fields[field].id}-changed`}>{changed[field]}</p>}
    {shownErrors[field] && <p className="field-error" id={`${fields[field].id}-error`}>{shownErrors[field]}</p>}
  </>;
  const repeatOthers = repeatDates();
  // The custom booking times as the rule that each repeated date uses (mock A3).
  const customRule = values.booking && draft.sessionDate && draft.localStart ? relativeBooking({ sessionDate: draft.sessionDate,
    bookingOpensLocal: values.opens && values.opens !== defaultOpens(draft.sessionDate) ? values.opens : null,
    bookingClosesLocal: values.closes && values.closes !== defaultCloses(draft.sessionDate, draft.localStart) ? values.closes : null }) : '';
  const withCurrent = (list: string[], current: string) => current && !list.includes(current) ? [...list, current].sort() : list;
  // Start and end lists use 15-minute steps (Amendment 5). A saved time off the steps stays in its list.
  const now = shipNow(voyage.shipTimezone);
  const startTimes = withCurrent(quarterHours.filter(time => !draft.sessionDate || `${draft.sessionDate}T${time}` > now), draft.localStart);
  const endTimes = withCurrent(quarterHours.filter(time => !draft.localStart || time > draft.localStart), draft.localEnd);

  const closes = values.closes || defaultClose;
  const opens = values.opens || defaultOpen;
  const openDates = start ? bookingDates(draft.sessionDate).filter(date => date <= (closes.slice(0, 10) || draft.sessionDate)) : [];
  // The opening is before the voyage start, so passengers cannot book at that time.
  const shownOpening = draft.customBooking ? opens : defaultOpen;
  const preVoyage = Boolean(shownOpening) && shownOpening.slice(0, 10) < voyage.startDate;
  const closeDates = start ? bookingDates(draft.sessionDate).filter(date => date >= (opens.slice(0, 10) || '')) : [];
  const openTimes = draft.opensDate && start ? withCurrent(openingTimes(draft.sessionDate, draft.opensDate, closes), draft.opensTime) : [];
  const closeTimes = draft.closesDate && start ? withCurrent(closingTimes(draft.sessionDate, draft.localStart, draft.closesDate, opens), draft.closesTime) : [];

  return <section aria-busy={pending} className="account-workspace form-page">
    {breadcrumb}<div className="venue-head"><div>
      <h1 ref={title} tabIndex={-1}>{heading}</h1>
      <p className="venue-sub">{voyage.name} · {formatRange(voyage.startDate, voyage.endDate)}</p>
    </div></div>
    <DiningFeedback feedback={feedback} summaryRef={summary} />
    <form className="session-form" noValidate onSubmit={event => { event.preventDefault(); void save(); }}>
      <fieldset disabled={pending}><legend>When</legend>
        {timeLocked && opened ? <>
          <p className="hint fieldset-hint">{started
            ? `This session has started. You can change seats, admission, and booking times until it ends at ${opened.localEnd}.`
            : 'Passengers have reserved places, so the time cannot change.'}</p>
          <div className="when-grid">
            <div><p className="static-label">Date</p><div className="locked-value"><LockIcon />{formatDay(opened.sessionDate)}</div></div>
            <div><p className="static-label">Meal period</p><div className="locked-value"><LockIcon />{mealLabel(opened.mealPeriod)}</div></div>
            <div><p className="static-label">Time</p><div className="locked-value"><LockIcon />{opened.localStart}–{opened.localEnd}</div></div>
          </div>
        </> : <>
          <div className="field-grid"><div className={fieldClass('sessionDate')}>
            <label htmlFor="s-date">Date</label>
            <select id="s-date" value={draft.sessionDate} aria-invalid={errors.sessionDate ? true : undefined} aria-describedby={describe('sessionDate')}
              onChange={event => update({ sessionDate: event.target.value }, ['sessionDate', 'localStart', 'bookingOpensLocal', 'bookingClosesLocal'])}>
              {dateOptions.map(date => <option key={date} value={date}>{date === today ? `Today, ${formatDay(date)}` : formatDay(date)}</option>)}
            </select>{notes('sessionDate')}
          </div></div>
          <div className="field-grid">
            <div className={fieldClass('localStart')}><label htmlFor="s-start">Start</label>
              <select id="s-start" required value={draft.localStart} aria-invalid={errors.localStart ? true : undefined}
                aria-describedby={describe('localStart', 's-ship-time')}
                onChange={event => update({ localStart: event.target.value }, ['localStart', 'localEnd', 'bookingClosesLocal'])}>
                {!draft.localStart && <option value="">Select a time</option>}
                {startTimes.map(time => <option key={time} value={time}>{time}</option>)}
              </select>{notes('localStart')}</div>
            <div className={fieldClass('localEnd')}><label htmlFor="s-end">End</label>
              <select id="s-end" required value={draft.localEnd} aria-invalid={errors.localEnd ? true : undefined}
                aria-describedby={describe('localEnd', 's-ship-time')}
                onChange={event => update({ localEnd: event.target.value }, ['localStart', 'localEnd'])}>
                {!draft.localEnd && <option value="">Select a time</option>}
                {endTimes.map(time => <option key={time} value={time}>{time}</option>)}
              </select>{notes('localEnd')}</div>
          </div>
          <p className="ship-time" id="s-ship-time"><ClockIcon /><span>Ship time {utcOffset(voyage.shipTimezone, draft.sessionDate || voyage.startDate)} ({voyage.shipTimezone})</span></p>
          <fieldset className={`nested-fieldset ${fieldClass('mealPeriod') ?? ''}`} aria-describedby={describe('mealPeriod')}>
            <legend className="field-legend">Meal period</legend>
            <div className="meal-row">{mealPeriods.map((period, index) => <label className="radio-card" key={period}>
              <input id={`s-meal-${index}`} type="radio" name="meal" value={period} checked={draft.mealPeriod === period}
                aria-invalid={errors.mealPeriod ? true : undefined} onChange={() => update({ mealPeriod: period }, ['mealPeriod'])} />
              <span>{mealLabel(period)}</span></label>)}</div>
            {notes('mealPeriod')}
          </fieldset>
        </>}
      </fieldset>

      <fieldset disabled={pending}><legend>Seats and admission</legend>
        {!draft.customValues && <div className="default-box"><dl><dt>Seats</dt><dd>{restaurant.defaultSeats}</dd>
          <dt>Admission</dt><dd>{admissionLabel(restaurant.defaultAdmissionType)}</dd></dl><p>Uses the restaurant defaults.</p></div>}
        <label className="check-label custom-toggle"><input type="checkbox" checked={draft.customValues} aria-controls="s-values"
          onChange={event => update({ customValues: event.target.checked }, ['seats', 'admissionType'])} />Set different seats or admission</label>
        {draft.customValues && <div className="field-grid custom-values" id="s-values">
          <div className={fieldClass('seats')}>
            <div className="label-row"><label htmlFor="s-seats">Seats</label>
              {draft.seats.trim() !== String(restaurant.defaultSeats) && <span className="label-source" id="s-seats-source">Default: {restaurant.defaultSeats}</span>}</div>
            <input id="s-seats" type="number" inputMode="numeric" min={1} max={1000} step={1} value={draft.seats} aria-invalid={errors.seats ? true : undefined}
              aria-describedby={describe('seats', draft.seats.trim() !== String(restaurant.defaultSeats) && 's-seats-source', 's-seats-hint')}
              onChange={event => update({ seats: event.target.value }, ['seats'])} />
            {changed.seats && <p className="changed-note" id="s-seats-changed">{changed.seats}</p>}
            <p className="hint" id="s-seats-hint">1 to 1,000.</p>
            {errors.seats && <p className="field-error" id="s-seats-error">{errors.seats}</p>}
          </div>
          <div className={fieldClass('admissionType')}>
            <div className="label-row"><label htmlFor="s-admission">Admission</label>
              {draft.admissionType !== restaurant.defaultAdmissionType && <span className="label-source" id="s-admission-source">Default: {admissionLabel(restaurant.defaultAdmissionType)}</span>}</div>
            <select id="s-admission" value={draft.admissionType}
              aria-describedby={describe('admissionType', draft.admissionType !== restaurant.defaultAdmissionType && 's-admission-source')}
              onChange={event => update({ admissionType: event.target.value as AdmissionType }, ['admissionType', 'bookingOpensLocal', 'bookingClosesLocal'])}>
              {admissionTypes.map(type => <option key={type} value={type}>{admissionLabel(type)}</option>)}
            </select>{notes('admissionType')}
          </div>
        </div>}
      </fieldset>

      <fieldset disabled={pending}><legend>Booking times</legend>
        {values.admission === 'WALK_IN_ONLY' ? <p className="notice booking-notice">Walk-in only sessions take no reservations. Booking times do not apply.</p> : <>
          {!draft.customBooking && <div className="default-box"><dl>
            <dt>Opens</dt><dd>{defaultOpen ? formatDateTime(defaultOpen) : '—'}</dd>
            <dt>Closes</dt><dd>{defaultClose ? formatDateTime(defaultClose) : 'Enter the start time'}</dd></dl>
            <p>{ruleText}</p>{preVoyage && <p className="pre-voyage-note">{preVoyageText}</p>}</div>}
          <label className="check-label custom-toggle"><input type="checkbox" checked={draft.customBooking} disabled={!start && !draft.customBooking}
            aria-controls="s-booking" onChange={event => toggleBooking(event.target.checked)} />Set different booking times</label>
          {draft.customBooking && <div className="booking-grid" id="s-booking">
            <div className={fieldClass('bookingOpensLocal')}>
              <label id="l-open" htmlFor="s-open-date">Booking opens</label>
              <span id="l-open-date" className="sr-only">date</span><span id="l-open-time" className="sr-only">time</span>
              <div className="date-time">
                <select id="s-open-date" aria-labelledby="l-open l-open-date" value={draft.opensDate} aria-invalid={shownErrors.bookingOpensLocal ? true : undefined}
                  aria-describedby={describe('bookingOpensLocal')} onChange={event => update({ opensDate: event.target.value }, ['bookingOpensLocal', 'bookingClosesLocal'])}>
                  {withCurrent(openDates, draft.opensDate).map(date => <option key={date} value={date}>{formatDay(date)}</option>)}
                </select>
                <select id="s-open-time" aria-labelledby="l-open l-open-time" value={draft.opensTime} aria-invalid={shownErrors.bookingOpensLocal ? true : undefined}
                  onChange={event => update({ opensTime: event.target.value }, ['bookingOpensLocal', 'bookingClosesLocal'])}>
                  {openTimes.map(time => <option key={time} value={time}>{time}</option>)}
                </select>
              </div>{notes('bookingOpensLocal')}
            </div>
            <div className={fieldClass('bookingClosesLocal')}>
              <div className="label-row"><label id="l-close" htmlFor="s-close-date">Booking closes</label>
                {defaultClose && values.closes !== defaultClose && <span className="label-source" id="s-close-source">Default: {formatDateTime(defaultClose)}</span>}</div>
              <span id="l-close-date" className="sr-only">date</span><span id="l-close-time" className="sr-only">time</span>
              <div className="date-time">
                <select id="s-close-date" aria-labelledby="l-close l-close-date" value={draft.closesDate} aria-invalid={shownErrors.bookingClosesLocal ? true : undefined}
                  aria-describedby={describe('bookingClosesLocal', defaultClose && values.closes !== defaultClose && 's-close-source')}
                  onChange={event => update({ closesDate: event.target.value }, ['bookingOpensLocal', 'bookingClosesLocal'])}>
                  {withCurrent(closeDates, draft.closesDate).map(date => <option key={date} value={date}>{formatDay(date)}</option>)}
                </select>
                <select id="s-close-time" aria-labelledby="l-close l-close-time" value={draft.closesTime} aria-invalid={shownErrors.bookingClosesLocal ? true : undefined}
                  onChange={event => update({ closesTime: event.target.value }, ['bookingOpensLocal', 'bookingClosesLocal'])}>
                  {closeTimes.map(time => <option key={time} value={time}>{time}</option>)}
                </select>
              </div>{notes('bookingClosesLocal')}
            </div>
          </div>}
          {draft.customBooking && preVoyage && <p className="hint pre-voyage-hint">{preVoyageText}</p>}
        </>}
      </fieldset>
      {!opened && <fieldset disabled={pending}><legend>Other dates</legend>
        <label className="check-label custom-toggle"><input type="checkbox" checked={repeat} aria-controls="s-repeat"
          onChange={event => setRepeat(event.target.checked)} />Also add this session on other dates</label>
        {repeat && <div className="repeat-body" id="s-repeat">
          <ul className="date-choices" aria-label="Other dates">{dateOptions.map(date => {
            const main = date === draft.sessionDate;
            return <li key={date}><label className={main ? 'date-choice is-source' : 'date-choice'}>
              <input type="checkbox" checked={main || repeatOthers.includes(date)} disabled={main} onChange={event => setOtherDates(previous =>
                event.target.checked ? [...previous.filter(item => item !== date), date] : previous.filter(item => item !== date))} />
              <span>{formatDay(date)}{main ? <small>Included</small> : date === today ? <small>Today</small> : null}</span></label></li>;
          })}</ul>
          <p className="choice-tools">
            <button type="button" className="text-button" onClick={() => setOtherDates(dateOptions.filter(date => date !== draft.sessionDate))}>Select all</button>
            <button type="button" className="text-button" onClick={() => setOtherDates([])}>Clear</button>
            <span className="count" aria-live="polite">{repeatOthers.length + 1} {repeatOthers.length === 0 ? 'session' : 'sessions'} in total</span></p>
          <p className="hint">Each date gets its own session with the same times, seats, and admission. You can change or delete each one later.</p>
          {customRule && <p className="rule-note">Custom booking times move with each date: booking {customRule}.</p>}
        </div>}
      </fieldset>}
      <div className="inline-actions">
        <button type="submit" disabled={pending}>{editing ? (pending ? 'Saving…' : 'Save changes')
          : repeatOthers.length > 0 ? (pending ? 'Preparing review…' : `Review ${repeatOthers.length + 1} sessions`)
          : (pending ? 'Adding session…' : 'Add session')}</button>
        <button type="button" className="secondary" disabled={pending} onClick={() => navigate(backHash(opened?.sessionDate))}>Cancel</button>
      </div>
    </form>

    {opened && !started && <section className="delete-zone" aria-labelledby="delete-session-title"><h2 id="delete-session-title">Delete session</h2>
      {opened.hadReservations ? <p className="hint">This session has had reservations, so it cannot be deleted.</p>
        : <button type="button" className="danger compact" disabled={pending} onClick={() => { setDialogFeedback(null); setConfirming(true); }}>Delete session</button>}
    </section>}

    {review && <ReviewDialog title={`Review ${mealLabel(review.items[0].mealPeriod).toLowerCase()}, ${review.items[0].localStart}–${review.items[0].localEnd}`}
      facts={<RepeatFacts item={review.items[0]} />} items={review.items} results={review.results} withSession={false} unit="date" pending={pending} feedback={reviewFeedback}
      onBack={() => { if (!pending) setReview(null); }} onConfirm={() => void confirmRepeat()} />}

    {confirming && opened && <AccountActionDialog title="Delete this session?" pending={pending} onDismiss={() => setConfirming(false)}>
      <DiningFeedback feedback={dialogFeedback} />
      <dl className="dialog-facts"><dt>Restaurant</dt><dd>{restaurant.name}</dd><dt>Session</dt><dd>{mealLabel(opened.mealPeriod)}, {formatDay(opened.sessionDate)}</dd>
        <dt>Time</dt><dd>{opened.localStart}–{opened.localEnd}</dd></dl>
      <p id="account-action-description">Passengers will no longer see this session. You cannot undo this.</p>
      <div className="action-row dialog-actions">
        <button type="button" className="secondary compact" data-initial-focus disabled={pending} onClick={() => setConfirming(false)}>Cancel</button>
        <button type="button" className="danger compact" disabled={pending} onClick={() => void remove()}>{pending ? 'Deleting session…' : 'Delete session'}</button>
      </div>
    </AccountActionDialog>}
  </section>;
}
