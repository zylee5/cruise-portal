import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { staffApi, StaffApiError } from '../../../shared/staffApi';
import { admissionLabel, formatDay, mealLabel } from '../diningModel';
import type { AdmissionType, MealPeriod, PriceType, Restaurant } from '../diningModel';
import { DiningFeedback, errorMessage, isCode, isDenied, restaurantHash } from '../diningShared';
import type { DiningRoute, Feedback } from '../diningShared';
import { AccountActionDialog } from '../../../shared/AccountActionDialog';
import { Icon } from '../../../shared/m3Icons';
import type { IconName } from '../../../shared/m3Icons';
import { ScannerBadge, simulatedScanner } from './scanner';
import { LoadError } from '../../../shared/LoadError';

/* D-03-D-05 contract §3. Times are instants; the page shows them in the session time zone. */
type Name = { givenName: string; surname: string };
export type EntryPerson = Name & { minor: boolean };
type PartyState = 'ARRIVED' | 'NOT_ARRIVED' | 'RELEASED';
export type Party = { manager: Name; size: number; arrivedCount: number; people: (EntryPerson & { state: PartyState })[] };
type Admission = 'ON_TIME' | 'LATE' | 'WALK_IN' | 'EXCEPTION';
type Conflict = { restaurantName: string; sessionDate: string; localStart: string; localEnd: string; kind: 'RESERVATION' | 'ENTRY' };
export type EntrySession = { id: string; restaurantId: string; restaurantName: string; priceType: PriceType; sessionDate: string; mealPeriod: MealPeriod;
  localStart: string; localEnd: string; timezone: string; startsAt: string; endsAt: string; admissionType: AdmissionType; seats: number };
export type EntryPage = {
  session: EntrySession; serverNow: string; scanOpensAt: string; graceEndsAt: string; lateCutoffAt: string; state: 'NOT_OPEN' | 'OPEN' | 'CLOSED';
  counts: { entries: number; reservationEntries: number; walkInEntries: number; expected: number; released: number; seatsLeft: number };
  notArrived: { attendeeId: string; person: EntryPerson; reservation: Party }[];
  arrived: { person: EntryPerson; recordedAt: string; admission: Admission; lateMinutes: number | null; reason: string | null }[];
  released: { attendeeId: string; person: EntryPerson; reservation: Party; releasedAt: string; releasedByName: string }[];
};
type Base = { person?: EntryPerson };
export type ScanResult = Base & (
  | { result: 'ADMITTED'; admission: Admission; lateMinutes: number | null; placeWasReleased: boolean; mealLimitApplies: boolean;
      reservation: Party | null; seatsLeft: number; recordedAt: string }
  | { result: 'ALREADY_RECORDED'; recordedAt: string; recordedByName: string }
  | { result: 'CAN_ADMIT_WALK_IN'; scanId: string; seatsLeft: number; mealLimitApplies: boolean }
  | { result: 'CANNOT_ADMIT_WALK_IN'; reason: 'RESERVATION_ONLY' | 'MEAL_LIMIT' | 'OVERLAP' | 'NO_SEATS'; conflict: Conflict | null }
  | { result: 'CAN_ADMIT_LATE'; scanId: string; releasedAt: string; seatsLeft: number; reservation: Party | null }
  | { result: 'CANNOT_ADMIT_LATE'; releasedAt: string; reservation: Party | null; reason?: 'NO_SEATS' | 'MEAL_LIMIT' | 'OVERLAP'; conflict?: Conflict | null }
  | { result: 'CAN_ADMIT_EXCEPTION'; scanId: string; placeHeld: boolean; releasedAt: string | null; seatsLeft: number; reservation: Party | null }
  | { result: 'CANNOT_ADMIT'; reason: 'NO_SEATS' | 'MEAL_LIMIT' | 'OVERLAP'; conflict?: Conflict | null; releasedAt: string | null; reservation: Party | null }
  | { result: 'CARD_NOT_VALID' }
  | { result: 'CARD_NOT_RECOGNISED' }
  | { result: 'SCAN_NOT_OPEN'; opensAt: string }
  | { result: 'SCAN_CLOSED' });

const fullName = (person: Name) => `${person.givenName} ${person.surname}`;
const timeIn = (instant: string, timezone: string) => new Intl.DateTimeFormat('en-GB', { timeZone: timezone, hour: '2-digit', minute: '2-digit', hourCycle: 'h23' })
  .format(new Date(instant));
const seatWord = (count: number) => count === 1 ? 'seat' : 'seats';
const listNames = (names: string[]) => names.length <= 1 ? names.join('') : `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
const lower = (period: MealPeriod) => mealLabel(period).toLowerCase();

/** One Entry page for each session (D-03 to D-05). The server decides every rule; the page shows its results. */
export function Entry({ route, listName, onAuthenticationRequired }: {
  route: Extract<DiningRoute, { view: 'entry' }>; listName: string; onAuthenticationRequired: () => void;
}) {
  const [page, setPage] = useState<EntryPage | null>(null);
  const [restaurant, setRestaurant] = useState<Restaurant | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'missing' | 'no-access' | 'failed'>('loading');
  const [offset, setOffset] = useState(0);
  const [now, setNow] = useState(() => Date.now());
  const [result, setResult] = useState<ScanResult | null>(null);
  const [feedback, setFeedback] = useState<Feedback>(null);
  const [busy, setBusy] = useState(false);
  const [tab, setTab] = useState<'waiting' | 'arrived' | 'released'>('waiting');
  const [query, setQuery] = useState('');
  const [releaseFor, setReleaseFor] = useState<EntryPage['notArrived'][number] | null>(null);
  const [exceptionFor, setExceptionFor] = useState<Extract<ScanResult, { result: 'CAN_ADMIT_EXCEPTION' }> | null>(null);
  const [notice, setNotice] = useState('');
  const title = useRef<HTMLHeadingElement>(null);
  const failure = useCallback((error: unknown) => {
    if (error instanceof StaffApiError && error.status === 401) { onAuthenticationRequired(); return true; }
    return false;
  }, [onAuthenticationRequired]);

  const load = useCallback(async () => {
    try {
      const body = await staffApi(`/dining/sessions/${route.sessionId}/entry`) as EntryPage;
      setPage(body);
      setOffset(new Date(body.serverNow).getTime() - Date.now());
      setNow(Date.now());
      setState('ready');
    } catch (error) {
      if (failure(error)) return;
      setState(current => current === 'ready' ? current : isDenied(error) ? 'no-access'
        : error instanceof StaffApiError && error.status === 404 ? 'missing' : 'failed');
    }
  }, [route.sessionId, failure]);

  useEffect(() => {
    let active = true;
    staffApi('/dining/restaurants').then(list => { if (active) setRestaurant((list.items as Restaurant[]).find(item => item.id === route.restaurantId) ?? null); })
      .catch(() => undefined);
    void load().finally(() => { if (active) window.setTimeout(() => title.current?.focus(), 0); });
    // Reload the lists and numbers every 15 seconds, and move the clock every 5 seconds.
    const data = window.setInterval(() => void load(), 15000);
    const clock = window.setInterval(() => setNow(Date.now()), 5000);
    return () => { active = false; window.clearInterval(data); window.clearInterval(clock); };
  }, [route.restaurantId, load]);

  const session = page?.session;
  const serverTime = now + offset;
  const reservable = session ? session.admissionType !== 'WALK_IN_ONLY' : false;
  const releaseOpen = page ? serverTime >= new Date(page.graceEndsAt).getTime() && page.state !== 'CLOSED' : false;
  const tabs = useMemo(() => {
    if (!page || !reservable) return ['arrived'] as const;
    return releaseOpen || page.counts.released > 0 ? ['waiting', 'arrived', 'released'] as const : ['waiting', 'arrived'] as const;
  }, [page, reservable, releaseOpen]);
  const shownTab = (tabs as readonly string[]).includes(tab) ? tab : tabs[0];

  async function scan(credential: string) {
    if (busy) return;
    setBusy(true);
    setResult(null);
    setFeedback(null);
    setNotice('');
    try {
      const body = await staffApi(`/dining/sessions/${route.sessionId}/entry/scan`, 'POST', { credential }) as ScanResult;
      setResult(body);
      if (body.result === 'ADMITTED') void load();
    } catch (error) {
      if (failure(error)) return;
      setFeedback({ tone: 'error', message: isDenied(error) ? 'You can’t record entry at this restaurant.' : `The scan was not processed. ${errorMessage(error)}` });
    } finally { setBusy(false); }
  }
  async function admit(scanId: string, reason?: string) {
    if (busy) return;
    setBusy(true);
    setFeedback(null);
    try {
      const body = await staffApi(`/dining/sessions/${route.sessionId}/entry/admit`, 'POST', { scanId, reason: reason?.trim() || null }) as ScanResult;
      setResult({ ...body, person: body.person ?? result?.person } as ScanResult);
      setExceptionFor(null);
      void load();
    } catch (error) {
      if (failure(error)) return;
      setExceptionFor(null);
      setResult(null);
      setFeedback({ tone: 'error', message: isCode(error, 'SCAN_EXPIRED') ? 'Nothing was recorded. This scan expired. Scan the card again.'
        : `Nothing was recorded. ${errorMessage(error)}` });
    } finally { setBusy(false); }
  }
  const releaseMutation = useRef<{ attendeeId: string; id: string } | null>(null);
  async function release(item: EntryPage['notArrived'][number]) {
    if (busy) return;
    if (releaseMutation.current?.attendeeId !== item.attendeeId) releaseMutation.current = { attendeeId: item.attendeeId, id: crypto.randomUUID() };
    setBusy(true);
    setFeedback(null);
    try {
      await staffApi(`/dining/sessions/${route.sessionId}/entry/release`, 'POST', { mutationId: releaseMutation.current.id, attendeeId: item.attendeeId });
      releaseMutation.current = null;
      setReleaseFor(null);
      setNotice(`${fullName(item.person)}’s place released`);
      await load();
    } catch (error) {
      if (failure(error)) return;
      setReleaseFor(null);
      setFeedback({ tone: 'error', message: isCode(error, 'ATTENDEE_NOT_RELEASABLE') ? `Nothing was released. ${fullName(item.person)} entered or was released already.`
        : isCode(error, 'RELEASE_NOT_OPEN') ? 'Nothing was released. Release opens after the grace period.' : `Nothing was released. ${errorMessage(error)}` });
      await load();
    } finally { setBusy(false); }
  }

  const back = restaurantHash(route.restaurantId, route.voyageId, session?.sessionDate);
  const heading = session ? `${mealLabel(session.mealPeriod)}, ${session.localStart}–${session.localEnd}` : 'Entry';
  const closed = page?.state === 'CLOSED';
  const match = (person: EntryPerson) => !query.trim() || fullName(person).toLowerCase().includes(query.trim().toLowerCase());
  return <section aria-busy={state === 'loading'} className="account-workspace entry-page">
    <nav className="breadcrumb" aria-label="Breadcrumb"><ol>
      <li><a href="#/restaurants">{listName}</a></li>
      <li><a href={back}>{restaurant?.name ?? session?.restaurantName ?? 'Restaurant'}</a></li>
      <li><span aria-current="page">{closed ? 'Entry history' : 'Entry'}</span></li>
    </ol></nav>
    <div className="entry-head">
      <div><h1 ref={title} tabIndex={-1}>{heading}</h1>{session && <p className="venue-sub">{formatDay(session.sessionDate)}</p>}</div>
      {session && !closed && <div className="clock"><span className="t">{timeIn(new Date(serverTime).toISOString(), session.timezone)}</span><span className="l">Ship time</span></div>}
    </div>
    <DiningFeedback feedback={feedback} />
    {state === 'loading' && <><p role="status" className="sr-only">Loading entry…</p><div className="skeleton" aria-hidden="true"><span /><span /><span /></div></>}
    {state === 'missing' && <p>This session does not exist. <a href="#/restaurants">Return to restaurants</a>.</p>}
    {state === 'no-access' && <div className="empty-card"><h2>You can’t record entry here</h2>
      <p>To record entry, you need a role at this restaurant with Attendance scans.</p></div>}
    {state === 'failed' && <LoadError>The entry page could not load. Try again later.</LoadError>}
    {state === 'ready' && page && session && <>
      {closed ? <p className="readonly-note"><Icon name="history" /><span>This session ended at {session.localEnd}. Scanning is closed. The lists show the entry history.</span></p> : null}
      <div className={closed ? 'entry-grid is-history' : 'entry-grid'}>
        {!closed && <section className="panel scan" aria-labelledby="scan-h">
          <div className="scan-head"><h2 id="scan-h">Scan a cruise card</h2><ScannerBadge adapter={simulatedScanner} /></div>
          {page.state === 'NOT_OPEN' && <p className="hint">Scanning opens at {timeIn(page.scanOpensAt, session.timezone)}.</p>}
          <simulatedScanner.Field onScan={credential => void scan(credential)} disabled={busy} />
          <div aria-live="polite">{result && <ScanResultBox result={result} session={session} lateCutoffAt={page.lateCutoffAt} serverTime={serverTime} busy={busy}
            onAdmit={scanId => void admit(scanId)} onException={value => setExceptionFor(value)} onDismiss={() => setResult(null)} />}</div>
        </section>}
        <Tally page={page} serverTime={serverTime} />
      </div>
      <section className="panel list-panel" aria-label="Attendees">
        <nav className="list-tabs" aria-label="Lists">{tabs.map(item => {
          const count = item === 'waiting' ? page.counts.expected : item === 'arrived' ? page.counts.entries : page.counts.released;
          const label = item === 'waiting' ? 'Not arrived' : item === 'arrived' ? 'Arrived' : 'Released';
          return <a key={item} href={`#${item}`} aria-current={shownTab === item ? 'page' : undefined}
            onClick={event => { event.preventDefault(); setTab(item); }}>{label} <span className="n">{count}</span></a>;
        })}</nav>
        <div className="list-tools">
          <div className="search"><Icon name="search" /><input type="search" aria-label="Find a passenger" placeholder="Find by name" value={query}
            onChange={event => setQuery(event.target.value)} /></div>
          {notice ? <p className="done-notice" style={{ margin: 0 }} role="status"><Icon name="check" /><span><b>{notice}</b></span></p>
            : shownTab === 'waiting' && !releaseOpen && !closed && <p className="hint release-hint"><Icon name="clock" /><span>Release opens at <b>{timeIn(page.graceEndsAt, session.timezone)}</b></span></p>}
        </div>
        {shownTab === 'waiting' && <WaitingTable items={page.notArrived.filter(item => match(item.person))} canRelease={releaseOpen && !busy}
          showAction={releaseOpen} onRelease={item => setReleaseFor(item)} />}
        {shownTab === 'arrived' && <ArrivedTable items={page.arrived.filter(item => match(item.person))} timezone={session.timezone} reservable={reservable} />}
        {shownTab === 'released' && <ReleasedTable items={page.released.filter(item => match(item.person))} timezone={session.timezone} />}
      </section>
      {releaseFor && <ReleaseDialog item={releaseFor} pending={busy} onCancel={() => setReleaseFor(null)} onConfirm={() => void release(releaseFor)} />}
      {exceptionFor && <ExceptionDialog value={exceptionFor} person={exceptionFor.person ?? result?.person} session={session} lateCutoffAt={page.lateCutoffAt}
        pending={busy} onCancel={() => setExceptionFor(null)} onConfirm={reason => void admit(exceptionFor.scanId, reason)} />}
    </>}
  </section>;
}

function Tally({ page, serverTime }: { page: EntryPage; serverTime: number }) {
  const { session, counts } = page;
  const percent = (value: number) => `${session.seats > 0 ? Math.min(100, (value / session.seats) * 100).toFixed(1) : 0}%`;
  const cutoff = new Date(page.lateCutoffAt).getTime();
  const minutesLeft = Math.max(0, Math.ceil((cutoff - serverTime) / 60000));
  const cutoffText = timeIn(page.lateCutoffAt, session.timezone);
  return <section className="panel tally" aria-label="Session numbers">
    <div className="capacity-tags"><span className="capacity-admission">{admissionLabel(session.admissionType)}</span></div>
    <dl><div><dt>Entries recorded</dt><dd>{counts.entries}</dd></div></dl>
    {session.admissionType === 'WALK_IN_ONLY' ? <>
      <p className="capacity-text"><strong>{counts.seatsLeft} of {session.seats}</strong> seats left</p>
      <div className="meter" aria-hidden="true"><span style={{ width: percent(session.seats - counts.seatsLeft) }} /></div>
    </> : <>
      <p className="capacity-text seats"><strong>{counts.seatsLeft} of {session.seats}</strong> seats left</p>
      <div className="room-bar" aria-hidden="true">
        <span className="seg in" style={{ width: percent(counts.reservationEntries) }} />
        <span className="seg walk" style={{ width: percent(counts.walkInEntries) }} />
        <span className="seg held" style={{ width: percent(counts.expected) }} />
      </div>
      <dl className="room-key" aria-label="How seats are used">
        <div><dt>Reservations</dt><dd><i className="sw in" /><b>{counts.reservationEntries}</b> arrived</dd><dd><i className="sw held" /><b>{counts.expected}</b> expected</dd></div>
        <div><dt>Walk-ins</dt><dd><i className="sw walk" /><b>{counts.walkInEntries}</b> admitted</dd></div>
      </dl>
      {page.state !== 'CLOSED' && (serverTime < cutoff
        ? <p className="late-line"><Icon name="clock" /><span>Late admission for reservations <span className="nw">until <b>{cutoffText}</b></span>
          <span className="late-now">{minutesLeft} min left</span></span></p>
        : <p className="late-line is-closed"><Icon name="alert" /><span>Late admission <span className="nw">closed at <b>{cutoffText}</b></span>
          <span className="late-now">Admit as exception</span></span></p>)}
    </>}
  </section>;
}

function partyLine(party: Party, person?: Name) {
  const manager = fullName(party.manager);
  if (person && fullName(person) === manager) return `Manages a reservation for ${party.size}`;
  return `In ${manager}’s reservation for ${party.size}`;
}
function partyMeta(party: Party) {
  return party.arrivedCount > 0 ? `${party.arrivedCount} of ${party.size} arrived` : `${party.size} ${seatWord(party.size)}`;
}

type BoxTone = 'ok' | 'dup' | 'ask' | 'stop';
type Line = { icon: IconName; text: ReactNode };
function ScanResultBox({ result, session, lateCutoffAt, serverTime, busy, onAdmit, onException, onDismiss }: {
  result: ScanResult; session: EntrySession; lateCutoffAt: string; serverTime: number; busy: boolean;
  onAdmit: (scanId: string) => void; onException: (value: Extract<ScanResult, { result: 'CAN_ADMIT_EXCEPTION' }>) => void; onDismiss: () => void;
}) {
  const tz = session.timezone;
  const person = result.person;
  const name = person ? fullName(person) : '';
  const meal = lower(session.mealPeriod);
  const seats = (count: number): Line => ({ icon: 'seat', text: <><b>{count}</b> {count === 1 ? 'seat' : 'seats'} left</> });
  const conflictText = (conflict: Conflict | null) => conflict
    ? `${conflict.kind === 'ENTRY' ? 'Entered' : 'Reserved at'} ${conflict.restaurantName}, ${conflict.sessionDate !== session.sessionDate ? `${formatDay(conflict.sessionDate)}, ` : ''}${conflict.localStart}–${conflict.localEnd}` : '';
  let tone: BoxTone = 'ok';
  let mark: IconName = 'check';
  let what = '';
  let headline = name;
  let lines: Line[] = [];
  let party: Party | null = null;
  let actions: ReactNode = null;
  const dismiss = <button type="button" className="secondary" disabled={busy} onClick={onDismiss}>Do not admit</button>;
  switch (result.result) {
    case 'ADMITTED':
      party = result.reservation;
      if (result.admission === 'WALK_IN') {
        what = 'Admitted as walk-in';
        lines = [...(result.mealLimitApplies && person ? [{ icon: 'check' as const, text: `Counts as ${person.givenName}’s complimentary ${meal} today` }] : []), seats(result.seatsLeft)];
        party = null;
      } else if (result.admission === 'EXCEPTION') {
        what = 'Admitted as exception';
        lines = [{ icon: 'user', text: `Logged under your name at ${timeIn(result.recordedAt, tz)}` }, seats(result.seatsLeft)];
        party = null;
      } else if (result.admission === 'LATE') {
        what = `Admitted ${result.lateMinutes ?? 0} min late`;
        lines = result.placeWasReleased ? [...(result.reservation ? [{ icon: 'group' as const, text: partyLine(result.reservation, person) }] : []),
          { icon: 'seat', text: <>Took 1 seat, <b>{result.seatsLeft}</b> left</> }]
          : [{ icon: 'check', text: 'Place was still held' }];
        party = null;
      } else {
        what = 'Admitted with reservation';
        lines = party ? [{ icon: 'group', text: partyLine(party, person) }] : [];
      }
      break;
    case 'ALREADY_RECORDED':
      tone = 'dup'; mark = 'repeat'; what = 'Already recorded';
      lines = [{ icon: 'history', text: `Scanned at ${timeIn(result.recordedAt, tz)} by ${result.recordedByName}` }];
      break;
    case 'CAN_ADMIT_WALK_IN':
      tone = 'ask'; mark = 'walk'; what = 'Can admit as walk-in';
      lines = [
        ...(session.admissionType !== 'WALK_IN_ONLY' ? [{ icon: 'info' as const, text: 'No reservation for this session' }] : []),
        ...(result.mealLimitApplies ? [{ icon: 'check' as const, text: `No other ${meal} today` }] : []),
        ...(session.admissionType !== 'WALK_IN_ONLY' && serverTime > new Date(lateCutoffAt).getTime() ? [{ icon: 'clock' as const, text: `Walk-ins allowed until ${session.localEnd}` }] : []),
        seats(result.seatsLeft)];
      actions = <><button type="button" disabled={busy} onClick={() => onAdmit(result.scanId)}>Admit as walk-in</button>{dismiss}</>;
      break;
    case 'CANNOT_ADMIT_WALK_IN':
      tone = 'stop'; mark = 'stop'; what = 'Cannot admit as walk-in';
      lines = result.reason === 'RESERVATION_ONLY' ? [{ icon: 'info', text: 'Reservations only for this session' }]
        : result.reason === 'MEAL_LIMIT' ? [{ icon: 'group', text: conflictText(result.conflict) }, { icon: 'info', text: `One complimentary ${meal} per day` }]
        : result.reason === 'OVERLAP' ? [{ icon: 'group', text: conflictText(result.conflict) }, { icon: 'info', text: 'Overlaps this session' }]
        : [{ icon: 'seat', text: `All ${session.seats} seats are taken` }];
      break;
    case 'CAN_ADMIT_LATE':
      tone = 'ask'; mark = 'clock'; what = `Place released at ${timeIn(result.releasedAt, tz)}`;
      lines = [...(result.reservation ? [{ icon: 'group' as const, text: partyLine(result.reservation, person) }] : []),
        { icon: 'seat', text: <>Needs 1 of the <b>{result.seatsLeft}</b> seats left</> }];
      actions = <><button type="button" disabled={busy} onClick={() => onAdmit(result.scanId)}>Admit late</button>{dismiss}</>;
      break;
    case 'CANNOT_ADMIT_LATE':
      tone = 'stop'; mark = 'stop'; what = 'Cannot admit late';
      lines = [{ icon: 'clock', text: `Place released at ${timeIn(result.releasedAt, tz)}` },
        ...(result.reason === 'MEAL_LIMIT'
          ? [{ icon: 'group' as const, text: conflictText(result.conflict ?? null) }, { icon: 'info' as const, text: `One complimentary ${meal} per day` }]
          : result.reason === 'OVERLAP'
            ? [{ icon: 'group' as const, text: conflictText(result.conflict ?? null) }, { icon: 'info' as const, text: 'Overlaps this session' }]
            : [{ icon: 'seat' as const, text: 'No seats left' }])];
      break;
    case 'CAN_ADMIT_EXCEPTION':
      tone = 'ask'; mark = 'alert'; what = `Late admission closed at ${timeIn(lateCutoffAt, tz)}`;
      lines = [...(result.reservation ? [{ icon: 'group' as const, text: partyLine(result.reservation, person) }] : []),
        result.placeHeld ? { icon: 'check', text: 'Place still held' } : { icon: 'clock', text: `Place released at ${timeIn(result.releasedAt!, tz)}` },
        ...(result.placeHeld ? [] : [{ icon: 'seat' as const, text: <>Needs 1 of the <b>{result.seatsLeft}</b> seats left</> }])];
      actions = <><button type="button" disabled={busy} onClick={() => onException(result)}>Admit as exception</button>{dismiss}</>;
      break;
    case 'CANNOT_ADMIT':
      tone = 'stop'; mark = 'stop'; what = 'Cannot admit';
      lines = [{ icon: 'alert', text: `Late admission closed at ${timeIn(lateCutoffAt, tz)}` },
        ...(result.releasedAt ? [{ icon: 'clock' as const, text: `Place released at ${timeIn(result.releasedAt, tz)}` }] : []),
        ...(result.reason === 'MEAL_LIMIT'
          ? [{ icon: 'group' as const, text: conflictText(result.conflict ?? null) }, { icon: 'info' as const, text: `One complimentary ${meal} per day` }]
          : result.reason === 'OVERLAP'
            ? [{ icon: 'group' as const, text: conflictText(result.conflict ?? null) }, { icon: 'info' as const, text: 'Overlaps this session' }]
            : [{ icon: 'seat' as const, text: 'No seats left' }])];
      break;
    case 'CARD_NOT_VALID':
      tone = 'stop'; mark = 'stop'; what = 'Card not valid';
      lines = [{ icon: 'info', text: 'Not active on this voyage' }];
      break;
    case 'CARD_NOT_RECOGNISED':
      tone = 'stop'; mark = 'stop'; what = 'Card not recognised'; headline = 'No passenger on this voyage';
      lines = [{ icon: 'card', text: 'Scan the card again' }];
      break;
    case 'SCAN_NOT_OPEN':
      tone = 'dup'; mark = 'clock'; what = `Scanning opens at ${timeIn(result.opensAt, tz)}`;
      headline = `${mealLabel(session.mealPeriod)} ${session.localStart}–${session.localEnd}`;
      lines = [{ icon: 'clock', text: `Closes at ${session.localEnd}` }];
      break;
    case 'SCAN_CLOSED':
      tone = 'dup'; mark = 'clock'; what = `Scanning closed at ${session.localEnd}`;
      headline = `${mealLabel(session.mealPeriod)} ${session.localStart}–${session.localEnd}`;
      break;
  }
  return <div className={`result ${tone}`}>
    <span className="mark"><Icon name={mark} /></span>
    <span className="what">{what}</span>
    <h3>{headline}{person?.minor && <span className="minor-tag">Minor</span>}</h3>
    {lines.length > 0 && <ul className="lines">{lines.map((line, index) => <li key={index}><Icon name={line.icon} /><span>{line.text}</span></li>)}</ul>}
    {party && <div className="party">{party.people.map((member, index) => member.state === 'ARRIVED'
      ? <span key={index} className="status-chip status-arrived"><Icon name="check" />{member.givenName}</span>
      : <span key={index} className={member.state === 'RELEASED' ? 'status-chip status-released' : 'status-chip status-waiting'}>
        {member.givenName}{member.minor ? ' (minor)' : ''}, {member.state === 'RELEASED' ? 'released' : 'not arrived'}</span>)}</div>}
    {actions && <div className="acts">{actions}</div>}
  </div>;
}

function WaitingTable({ items, canRelease, showAction, onRelease }: {
  items: EntryPage['notArrived']; canRelease: boolean; showAction: boolean; onRelease: (item: EntryPage['notArrived'][number]) => void;
}) {
  if (items.length === 0) return <p className="reservation-empty">Nobody is still expected.</p>;
  return <table className="people-table is-waiting">
    <thead><tr><th scope="col">Passenger</th><th scope="col">Reservation</th>
      {showAction && <th scope="col" className="col-act"><span className="sr-only">Action</span></th>}</tr></thead>
    <tbody>{items.map(item => <tr key={item.attendeeId}>
      <th scope="row" className="who">{fullName(item.person)}{item.person.minor && <span className="minor-tag">Minor</span>}</th>
      <td className="col-party">{fullName(item.reservation.manager)}<span className="row-meta">{partyMeta(item.reservation)}</span></td>
      {showAction && <td className="col-act"><button type="button" className="secondary compact" disabled={!canRelease}
        aria-label={`Release place, ${fullName(item.person)}`} onClick={() => onRelease(item)}>Release place</button></td>}
    </tr>)}</tbody>
  </table>;
}

function admissionText(item: EntryPage['arrived'][number]) {
  return item.admission === 'ON_TIME' ? 'On time' : item.admission === 'LATE' ? `${item.lateMinutes ?? 0} min late`
    : item.admission === 'WALK_IN' ? 'Walk-in' : 'Exception';
}
function ArrivedTable({ items, timezone, reservable }: { items: EntryPage['arrived']; timezone: string; reservable: boolean }) {
  if (items.length === 0) return <p className="reservation-empty">No entries recorded yet.</p>;
  return <table className={reservable ? 'people-table is-arrived is-admit' : 'people-table is-walkin-only'}>
    <thead><tr><th scope="col">Passenger</th><th scope="col" className="col-time">Entry</th>
      {reservable && <th scope="col" className="col-admit">Admission</th>}</tr></thead>
    <tbody>{items.map((item, index) => <tr key={index}>
      <th scope="row" className="who">{fullName(item.person)}{item.person.minor && <span className="minor-tag">Minor</span>}</th>
      <td className="col-time num">{timeIn(item.recordedAt, timezone)}</td>
      {reservable && <td className="col-admit"><span className={item.admission === 'EXCEPTION' ? 'admit is-strong' : 'admit'}>{admissionText(item)}</span>
        {item.reason && <small className="admit-note">{item.reason}</small>}</td>}
    </tr>)}</tbody>
  </table>;
}

function ReleasedTable({ items, timezone }: { items: EntryPage['released']; timezone: string }) {
  if (items.length === 0) return <p className="reservation-empty">No places released.</p>;
  return <table className="people-table is-released">
    <thead><tr><th scope="col">Passenger</th><th scope="col">Reservation</th><th scope="col" className="col-time">Released</th></tr></thead>
    <tbody>{items.map(item => <tr key={item.attendeeId}>
      <th scope="row" className="who">{fullName(item.person)}{item.person.minor && <span className="minor-tag">Minor</span>}</th>
      <td className="col-party">{fullName(item.reservation.manager)}<span className="row-meta">{partyMeta(item.reservation)}</span></td>
      <td className="col-time">{timeIn(item.releasedAt, timezone)} by {item.releasedByName}</td>
    </tr>)}</tbody>
  </table>;
}

function ReleaseDialog({ item, pending, onCancel, onConfirm }: {
  item: EntryPage['notArrived'][number]; pending: boolean; onCancel: () => void; onConfirm: () => void;
}) {
  const given = item.person.givenName;
  const others = item.reservation.people.filter(person => fullName(person) !== fullName(item.person) && person.state !== 'RELEASED').map(person => person.givenName);
  const managerIsSelf = fullName(item.reservation.manager) === fullName(item.person);
  return <AccountActionDialog title={`Release ${fullName(item.person)}’s place?`} pending={pending} onDismiss={onCancel} className="m3-dialog">
    <ul className="dlg-facts" id="account-action-description">
      {others.length > 0 && <li><Icon name="group" /><span><b>{listNames(others)} {others.length === 1 ? 'keeps their place' : 'keep their places'}</b></span></li>}
      <li><Icon name="seat" /><span>{given}’s seat goes back to seats left</span></li>
      <li><Icon name="clock" /><span>{given} can still enter late while seats are left</span></li>
      <li><Icon name="history" /><span>{managerIsSelf ? `${given} sees the release on the reservation`
        : `${given} and ${item.reservation.manager.givenName} see the release on their reservation`}</span></li>
    </ul>
    <div className="dlg-actions">
      <button type="button" className="secondary" disabled={pending} onClick={onCancel} data-initial-focus>Keep place</button>
      <button type="button" disabled={pending} onClick={onConfirm}>{pending ? 'Releasing…' : 'Release place'}</button>
    </div>
  </AccountActionDialog>;
}

function ExceptionDialog({ value, person, session, lateCutoffAt, pending, onCancel, onConfirm }: {
  value: Extract<ScanResult, { result: 'CAN_ADMIT_EXCEPTION' }>; person?: EntryPerson; session: EntrySession; lateCutoffAt: string;
  pending: boolean; onCancel: () => void; onConfirm: (reason: string) => void;
}) {
  const [reason, setReason] = useState('');
  const tooLong = [...reason].length > 200;
  return <AccountActionDialog title={`Admit ${person ? fullName(person) : 'this passenger'} as an exception`} pending={pending} onDismiss={onCancel} className="m3-dialog">
    <ul className="dlg-facts" id="account-action-description">
      <li><Icon name="alert" /><span>Late admission closed at {timeIn(lateCutoffAt, session.timezone)}</span></li>
      {value.placeHeld ? <li><Icon name="check" /><span>Place still held</span></li>
        : <><li><Icon name="clock" /><span>Place released at {timeIn(value.releasedAt!, session.timezone)}</span></li>
          <li><Icon name="seat" /><span>Uses 1 of <b>{value.seatsLeft}</b> seats left</span></li></>}
    </ul>
    <label htmlFor="exception-reason">Reason <span className="label-note">(optional)</span></label>
    <textarea id="exception-reason" rows={3} value={reason} aria-describedby="exception-reason-hint" aria-invalid={tooLong || undefined}
      onChange={event => setReason(event.target.value)} />
    {tooLong && <p className="field-error">Use 200 characters or fewer.</p>}
    <p id="exception-reason-hint" className="audit-line"><Icon name="user" /><span>Will be logged under your name</span></p>
    <div className="dlg-actions">
      <button type="button" className="secondary" disabled={pending} onClick={onCancel}>Cancel</button>
      <button type="button" disabled={pending || tooLong} onClick={() => onConfirm(reason)} data-initial-focus>{pending ? 'Admitting…' : 'Admit as exception'}</button>
    </div>
  </AccountActionDialog>;
}
