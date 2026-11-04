import { useEffect, useRef, useState } from 'react';

const base = '/api/v1/staff/auth';
const request = (url: string, options: RequestInit = {}) => fetch(url, { ...options, signal: AbortSignal.timeout(8000) });

export function App() {
  const [staffId, setStaffId] = useState('');
  const [password, setPassword] = useState('');
  const [visible, setVisible] = useState(false);
  const [actor, setActor] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const [message, setMessage] = useState('');
  const heading = useRef<HTMLHeadingElement>(null);
  const feedback = useRef<HTMLParagraphElement>(null);

  async function session() {
    const response = await request(`${base}/session`, { cache: 'no-store' });
    if (response.ok) {
      const body = await response.json();
      setActor(body.staffId);
      return body.staffId as string;
    }
    if (response.status === 401) {
      setActor(null);
      return null;
    }
    throw new Error('The service is unavailable. Try again later.');
  }

  useEffect(() => {
    let active = true;
    const controller = new AbortController();
    const timeout = window.setTimeout(() => controller.abort(), 8000);
    void fetch(`${base}/session`, { cache: 'no-store', signal: controller.signal }).then(async response => {
      if (response.ok) {
        const body = await response.json();
        if (active) setActor(body.staffId);
      } else if (response.status !== 401) {
        throw new Error('Service unavailable');
      }
    }).catch(() => {
      if (active) setMessage('The service is unavailable. Try again later.');
    }).finally(() => window.clearTimeout(timeout));
    return () => { active = false; controller.abort(); window.clearTimeout(timeout); };
  }, []);

  async function submit(logout = false) {
    if (pending) return;
    setPending(true);
    setMessage('');
    try {
      const csrf = await request(`${base}/csrf`, { cache: 'no-store' });
      if (!csrf.ok) throw new Error('The service is unavailable. Try again later.');
      const token = await csrf.json();
      const response = await request(`${base}/${logout ? 'logout' : 'login'}`, {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token.token },
        body: logout ? undefined : JSON.stringify({ staffId, password }),
      });
      if (!response.ok) {
        const body = await response.json();
        if (!logout && ((response.status === 400 && body.code === 'INVALID_REQUEST')
          || (response.status === 401 && body.code === 'INVALID_CREDENTIALS'))) {
          setPassword('');
          throw new Error('Sign-in failed. Check your Staff ID and password.');
        }
        if (response.status === 401) setPassword('');
        throw new Error(body.message ?? 'The service is unavailable. Try again later.');
      }
      setPassword('');
      if (logout) {
        setActor(null);
        window.setTimeout(() => heading.current?.focus(), 0);
      } else {
        const body = await response.json();
        setActor(body.staffId);
      }
    } catch (error) {
      let recovered = false;
      try {
        const current = await session();
        recovered = logout ? current === null : current !== null;
      } catch { /* Preserve the current state until an explicit retry. */ }
      if (!recovered) {
        setMessage(error instanceof Error ? error.message : 'The service is unavailable. Try again later.');
        window.setTimeout(() => feedback.current?.focus(), 0);
      }
    } finally {
      setPending(false);
    }
  }

  return <>
    <header><span>Moon Voyager</span><span>Staff Portal</span></header>
    <main>
      <h1 aria-live="polite" ref={heading} tabIndex={-1}>{actor ? 'Signed in' : 'Staff Portal'}</h1>
      {actor ? <>
        <p>Staff ID: <strong>{actor}</strong></p>
        <button disabled={pending} onClick={() => void submit(true)}>{pending ? 'Signing out…' : 'Sign out'}</button>
      </> : <form onSubmit={event => { event.preventDefault(); void submit(); }}>
        <p className="intro">Sign in with your Staff ID and password.</p>
        <label htmlFor="staff-id">Staff ID</label>
        <input id="staff-id" name="username" autoComplete="username" autoCapitalize="characters" spellCheck={false}
          required value={staffId} onChange={event => {
            const input = event.currentTarget;
            const start = input.selectionStart;
            const end = input.selectionEnd;
            setStaffId(input.value.replace(/[a-z]/g, letter => letter.toUpperCase()));
            requestAnimationFrame(() => input.setSelectionRange(start, end));
          }} />
        <label htmlFor="password">Password</label>
        <div className="password-field">
          <input id="password" name="password" autoComplete="current-password" required type={visible ? 'text' : 'password'}
            value={password} onChange={event => setPassword(event.target.value)} />
          <button type="button" className="visibility" aria-pressed={visible} onClick={() => setVisible(value => !value)}>
            {visible ? 'Hide password' : 'Show password'}
          </button>
        </div>
        <button type="submit" disabled={pending}>{pending ? 'Signing in…' : 'Sign in'}</button>
      </form>}
      <p ref={feedback} tabIndex={-1} role={message ? 'alert' : 'status'} aria-live={message ? 'assertive' : 'polite'} className="feedback">
        {message || (pending ? 'Please wait…' : '')}
      </p>
    </main>
  </>;
}
