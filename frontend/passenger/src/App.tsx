import { useCallback, useEffect, useRef, useState } from 'react';
import { DiningPage, forgetDiningDay } from './features/dining/Dining';
import { PlansPage } from './features/plans/Plans';
import { ReservationPage } from './features/dining/Reservation';
import { SessionMenuPage } from './features/dining/SessionMenu';
import { Deadlines, ReservationActions, RowAction } from './features/dining/ReservationActions';
import { HorizonArt } from './shell/HorizonArt';
import { Icon } from './shared/icons';
import { PassengerApiError, passengerApi, unavailable } from './shared/passengerApi';
import type { VoyageSummary } from './shared/passengerApi';
import { initials, utcOffset, voyageDate } from './shared/voyageFormat';

type View = 'checking' | 'signed-out' | 'signed-in';
type Route = 'dining' | 'voyage' | 'reservation' | 'plans' | 'managed' | 'menu';

/** The signed-in page comes from the URL hash, so the browser Back button works. */
const routeOf = (hash: string): Route => hash === '#/voyage' ? 'voyage' : hash.startsWith('#/reservations/') ? 'reservation'
  : /^#\/dining\/sessions\/[^/]+\/menu$/u.test(hash) ? 'menu'
  : hash === '#/plans/managed' ? 'managed' : hash === '#/plans' ? 'plans' : 'dining';
const listHash: Partial<Record<Route, string>> = { dining: '#/dining', plans: '#/plans', managed: '#/plans/managed' };
const reservationId = () => decodeURIComponent(window.location.hash.slice('#/reservations/'.length));
const menuSessionId = () => decodeURIComponent(window.location.hash.split('/')[3] ?? '');
type Focus = 'sign-in' | 'summary' | 'feedback' | 'errors' | null;

const signInFailed = 'Sign-in failed. Check your booking reference and PIN.';
const sessionEnded = 'Sign in to continue.';
const invalidDetails = "Some details aren't valid. Check the highlighted fields.";
const pinAdvice = 'Enter 6 digits.';

const messageOf = (error: unknown) => error instanceof PassengerApiError ? error.message : unavailable;
const isAuthenticationRequired = (error: unknown) => error instanceof PassengerApiError && error.status === 401;

export function App() {
  const [view, setView] = useState<View>('checking');
  const [route, setRoute] = useState<Route>(() => routeOf(window.location.hash));
  // A message for the next page, for example after the viewer loses access to a reservation (R-05, R-06).
  const [flash, setFlash] = useState('');
  // The list page that the viewer came from, for Back on the reservation and voyage pages (R-07).
  const [lastList, setLastList] = useState(() => listHash[routeOf(window.location.hash)] ?? '#/plans');
  const [givenName, setGivenName] = useState('');
  const [voyage, setVoyage] = useState<VoyageSummary | null>(null);
  const [voyageError, setVoyageError] = useState('');
  const [reference, setReference] = useState('');
  const [pin, setPin] = useState('');
  const [pinError, setPinError] = useState('');
  const [visible, setVisible] = useState(false);
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState('');
  const [notice, setNotice] = useState('');
  const [focus, setFocus] = useState<Focus>(null);
  const signInHeading = useRef<HTMLHeadingElement>(null);
  const summaryHeading = useRef<HTMLHeadingElement>(null);
  const feedback = useRef<HTMLParagraphElement>(null);
  const errors = useRef<HTMLDivElement>(null);
  const mounted = useRef(true);
  const flashLanding = useRef(false);

  useEffect(() => {
    const target = { 'sign-in': signInHeading, summary: summaryHeading, feedback, errors }[focus ?? 'sign-in'];
    if (focus && target.current) { target.current.focus(); setFocus(null); }
  }, [focus, view, route]);

  useEffect(() => {
    const follow = () => {
      const next = routeOf(window.location.hash);
      setRoute(next);
      const list = listHash[next];
      if (list) setLastList(list);
      // The message shows once, on the list page that follows it. The next navigation clears it.
      if (flashLanding.current) flashLanding.current = false;
      else setFlash('');
      setFocus('summary');
    };
    window.addEventListener('hashchange', follow);
    return () => window.removeEventListener('hashchange', follow);
  }, []);

  const endSession = useCallback((withNotice: boolean) => {
    setView('signed-out');
    setVoyage(null);
    setVoyageError('');
    setPin('');
    setMessage('');
    setNotice(withNotice ? sessionEnded : '');
    setFocus('sign-in');
    forgetDiningDay();
    if (window.location.hash) window.history.replaceState(null, '', window.location.pathname + window.location.search);
    setRoute('plans');
    setLastList('#/plans');
  }, []);

  const signedOut = useCallback(() => endSession(true), [endSession]);
  /** The viewer can no longer read or change the reservation: go back to the list with the message (R-05, R-06, R-07 Decision 5). */
  const leaveReservation = (text: string, to?: 'managed') => {
    const target = to ? '#/plans/managed' : lastList;
    setFlash(text);
    flashLanding.current = window.location.hash !== target;
    window.location.hash = target;
  };

  const loadVoyage = useCallback(async () => {
    setVoyageError('');
    try {
      const summary = await passengerApi<VoyageSummary>('/me/voyage');
      if (!mounted.current) return;
      setVoyage(summary);
      if (summary) setGivenName(summary.givenName);
    } catch (error) {
      if (!mounted.current) return;
      if (isAuthenticationRequired(error)) endSession(true);
      else setVoyageError(messageOf(error));
    }
  }, [endSession]);

  const enter = useCallback((name: string) => {
    setGivenName(name);
    setView('signed-in');
    // Sign-in lands on My plans, Itinerary (R-07 contract, Decision 5).
    window.history.replaceState(null, '', '#/plans');
    setRoute('plans');
    setLastList('#/plans');
    setFocus('summary');
    void loadVoyage();
  }, [loadVoyage]);

  /** Asks the server for the current session. Returns the given name, null when signed out, or throws. */
  async function currentSession() {
    try {
      const body = await passengerApi<{ givenName: string }>('/auth/session');
      return body?.givenName ?? null;
    } catch (error) {
      if (isAuthenticationRequired(error)) return null;
      throw error;
    }
  }

  useEffect(() => {
    mounted.current = true;
    void currentSession().then(name => {
      if (!mounted.current) return;
      if (name === null) setView('signed-out');
      else { setGivenName(name); setView('signed-in'); void loadVoyage(); }
    }).catch(() => {
      if (!mounted.current) return;
      setView('signed-out');
      setMessage(unavailable);
    });
    return () => { mounted.current = false; };
  // The session check runs once, when the portal opens.
  }, []);

  async function signIn() {
    if (pending) return;
    setMessage('');
    setNotice('');
    if (!/^[0-9]{6}$/u.test(pin)) {
      setPinError(pinAdvice);
      setFocus('errors');
      return;
    }
    setPinError('');
    setPending(true);
    try {
      const body = await passengerApi<{ givenName: string }>('/auth/login', 'POST', { bookingReference: reference, pin });
      setPin('');
      enter(body?.givenName ?? '');
    } catch (error) {
      const code = error instanceof PassengerApiError ? error.code : '';
      if (code === 'INVALID_REQUEST' || code === 'INVALID_CREDENTIALS') {
        setPin('');
        setMessage(signInFailed);
        setFocus('feedback');
        return;
      }
      if (isAuthenticationRequired(error)) setPin('');
      // The request can succeed on the server and fail on the way back. Ask the server before showing a failure.
      let name: string | null = null;
      try { name = await currentSession(); } catch { /* Keep the original failure. */ }
      if (name !== null) { setPin(''); enter(name); return; }
      setMessage(messageOf(error));
      setFocus('feedback');
    } finally {
      setPending(false);
    }
  }

  async function signOut() {
    if (pending) return;
    setPending(true);
    setMessage('');
    try {
      await passengerApi('/auth/logout', 'POST');
      endSession(false);
    } catch (error) {
      let ended = isAuthenticationRequired(error);
      if (!ended) { try { ended = await currentSession() === null; } catch { /* Keep the original failure. */ } }
      if (ended) endSession(false);
      else { setMessage(messageOf(error)); setFocus('feedback'); }
    } finally {
      setPending(false);
    }
  }

  const status = <p ref={feedback} tabIndex={-1} role={message ? 'alert' : 'status'} aria-live={message ? 'assertive' : 'polite'}
    className={`feedback${message ? ' alert' : notice ? ' notice' : ''}`}>
    {message || notice || (pending ? <span className="sr-only">Please wait…</span> : '')}
  </p>;

  if (view === 'checking') return <div className="session-check"><p role="status" className="sr-only">Checking your session…</p></div>;

  if (view === 'signed-in') {
    return <div className="portal">
      <header className="band">
        <div className="band-row">
          <div className="wm"><span className="wm-name">Moon Voyager</span><span className="wm-portal">Passenger portal</span></div>
          <div className="band-actions">
            <a className="avatar" href="#/voyage" aria-label="Your voyage and sign out" aria-current={route === 'voyage' ? 'page' : undefined}>
              {voyage ? initials(voyage.givenName, voyage.surname) : initials(givenName, '')}</a>
          </div>
        </div>
        {(route === 'plans' || route === 'managed' || route === 'dining') && <nav className="modes" aria-label="Portal">
          <a href="#/plans" aria-current={route === 'dining' ? undefined : 'page'}>My plans</a>
          <a href="#/dining" aria-current={route === 'dining' ? 'page' : undefined}>What's on</a>
        </nav>}
      </header>
      {route === 'voyage' ? <main className="page">
        <div className="back"><a className="iconbtn" href={lastList} aria-label="Back"><Icon name="back" /></a>
          <h1 ref={summaryHeading} tabIndex={-1}>Your voyage</h1></div>
        {voyage ? <VoyageCard voyage={voyage} />
          : voyageError ? <section className="card load-error">
            <p role="alert">{voyageError}</p>
            <button type="button" className="secondary compact" onClick={() => void loadVoyage()}>Try again</button>
          </section>
          : <section className="card"><p role="status" className="loading">Loading your voyage…</p></section>}
        <button type="button" className="secondary" disabled={pending} onClick={() => void signOut()}>
          {pending ? 'Signing out…' : 'Sign out'}</button>
        {message && status}
      </main> : route === 'menu' ? <SessionMenuPage key={menuSessionId()} sessionId={menuSessionId()} heading={summaryHeading}
        onSignedOut={signedOut} backHref="#/dining" />
        : route === 'reservation' ? <ReservationPage key={reservationId()} id={reservationId()} heading={summaryHeading}
        onSignedOut={signedOut} backHref={lastList} deadlines={reservation => <Deadlines reservation={reservation} />}
        rowAction={(reservation, person, update) => <RowAction reservation={reservation} person={person} update={update} onGone={leaveReservation} />}
        actions={(reservation, update) => <ReservationActions reservation={reservation} update={update} onGone={leaveReservation} />} />
        : route === 'plans' || route === 'managed' ? <PlansPage key={route} tab={route === 'managed' ? 'managed' : 'itinerary'} heading={summaryHeading}
          onSignedOut={signedOut} flash={flash} voyage={voyage} /> : <>
        <nav className="subtabs" aria-label="What's on"><a href="#/dining" aria-current="page">Dining</a></nav>
        <DiningPage heading={summaryHeading} onSignedOut={signedOut} flash={flash}
          onPlans={tab => { window.location.hash = tab === 'managed' ? '#/plans/managed' : '#/plans'; }} me={voyage ? { givenName: voyage.givenName, surname: voyage.surname } : null} />
      </>}
    </div>;
  }

  return <div className="auth">
    <header className="auth-brand">
      <div><span className="wm-name">Moon Voyager</span><span className="wm-portal">Passenger portal</span></div>
      <HorizonArt className="auth-art" />
    </header>
    <main className="auth-main"><div className="auth-card">
      <h1 ref={signInHeading} tabIndex={-1}>Sign in</h1>
      <p className="intro">Use your booking reference and your personal PIN.</p>
      <form noValidate onSubmit={event => { event.preventDefault(); void signIn(); }}>
        {pinError && <div ref={errors} tabIndex={-1} role="alert" className="error-summary">
          <p>{invalidDetails}</p>
          <ul><li><a href="#pin" onClick={event => { event.preventDefault(); document.getElementById('pin')?.focus(); }}>
            PIN: {pinError}</a></li></ul>
        </div>}
        <label htmlFor="booking-reference">Booking reference</label>
        <input id="booking-reference" name="username" className="reference" autoComplete="username" autoCapitalize="characters"
          spellCheck={false} disabled={pending} value={reference} onChange={event => {
            const input = event.currentTarget;
            const start = input.selectionStart;
            const end = input.selectionEnd;
            setReference(input.value.replace(/[a-z]/gu, letter => letter.toUpperCase()));
            requestAnimationFrame(() => input.setSelectionRange(start, end));
          }} />
        <PinField value={pin} visible={visible} disabled={pending} error={pinError}
          onChange={setPin} onToggle={() => setVisible(value => !value)} />
        <button type="submit" disabled={pending}>{pending ? 'Signing in…' : 'Sign in'}</button>
      </form>
      {status}
    </div></main>
  </div>;
}

/** Keeps up to 6 digits. A browser password manager can offer a saved password here; letters never reach the PIN. */
const digitsOnly = (value: string) => value.replace(/[^0-9]/gu, '').slice(0, 6);

function PinField({ value, visible, disabled, error, onChange, onToggle }: {
  value: string; visible: boolean; disabled: boolean; error: string; onChange: (value: string) => void; onToggle: () => void;
}) {
  const [focused, setFocused] = useState(false);
  const characters = Array.from(value);
  const current = Math.min(characters.length, 5);
  const box = (index: number) => <span key={index} className={`box${index < characters.length ? ' filled' : ''}${index === current ? ' current' : ''}`}>
    {visible && index < characters.length ? characters[index] : null}</span>;
  return <>
    <div className="pin-label">
      <label htmlFor="pin">PIN</label>
      <button type="button" className="text-toggle" aria-pressed={visible} aria-controls="pin" disabled={disabled} onClick={onToggle}>
        {visible ? 'Hide PIN' : 'Show PIN'}</button>
    </div>
    <div className={`pin-boxes${focused ? ' is-focus' : ''}${error ? ' is-invalid' : ''}${disabled ? ' is-disabled' : ''}${visible ? ' is-visible' : ''}`}>
      <input id="pin" name="password" type={visible ? 'text' : 'password'} inputMode="numeric" autoComplete="current-password"
        spellCheck={false} disabled={disabled} value={value}
        aria-invalid={error ? true : undefined} aria-describedby={error ? 'pin-error' : undefined}
        onFocus={() => setFocused(true)} onBlur={() => setFocused(false)} onChange={event => onChange(digitsOnly(event.target.value))} />
      <span className="boxes" aria-hidden="true">{[0, 1, 2].map(box)}<span className="sep" />{[3, 4, 5].map(box)}</span>
    </div>
    {error && <p className="field-error" id="pin-error">{error}</p>}
  </>;
}

function VoyageCard({ voyage }: { voyage: VoyageSummary }) {
  const start = voyageDate(voyage.startDate);
  const end = voyageDate(voyage.endDate);
  const offset = utcOffset(voyage.shipTimezone);
  return <section className="card" aria-labelledby="voyage-name">
    <div className="voyage-head"><p className="ship-line">{voyage.shipName}</p><span className="pill active">Active</span></div>
    <h2 id="voyage-name" className="voyage-title">{voyage.voyageName}</h2>
    <div className="dates">
      <div><span className="d-label">Starts</span><span className="d-day">{start.day}</span><span className="d-rest">{start.year}</span></div>
      <svg className="wake" width="40" height="16" viewBox="0 0 40 16" aria-hidden="true" focusable="false">
        <path d="M2 8h30M26 3l6 5-6 5" fill="none" stroke="currentColor" strokeWidth="2.25" strokeLinecap="round" strokeLinejoin="round" />
      </svg>
      <div className="end"><span className="d-label">Ends</span><span className="d-day">{end.day}</span><span className="d-rest">{end.year}</span></div>
    </div>
    <dl className="facts">
      <div><dt>Passenger</dt><dd>{voyage.givenName} {voyage.surname}</dd></div>
      <div><dt>Booking reference</dt><dd>{voyage.bookingReference}</dd></div>
      <div><dt>Cabin</dt>{voyage.cabinLabel ? <dd>{voyage.cabinLabel}</dd> : <dd className="none">No cabin assigned</dd>}</div>
      <div><dt>Ship time</dt><dd>{offset ?? voyage.shipTimezone}{offset && <span className="sub">{voyage.shipTimezone}</span>}</dd></div>
    </dl>
  </section>;
}
