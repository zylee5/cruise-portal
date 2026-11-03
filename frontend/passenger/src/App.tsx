import { useEffect, useState } from 'react';

type Connection = 'checking' | 'connected' | 'unavailable';

export function App() {
  const [connection, setConnection] = useState<Connection>('checking');
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    let active = true;
    const timeout = window.setTimeout(() => controller.abort(), 8000);

    async function checkConnection() {
      try {
        const response = await fetch('/api/v1/health', { signal: controller.signal, cache: 'no-store' });
        if (!response.ok) throw new Error('Health request failed');
        const body: unknown = await response.json();
        if (typeof body !== 'object' || body === null || !('status' in body) || body.status !== 'UP') {
          throw new Error('Backend is not ready');
        }
        if (active) setConnection('connected');
      } catch {
        if (active) setConnection('unavailable');
      } finally {
        window.clearTimeout(timeout);
      }
    }

    void checkConnection();
    return () => {
      active = false;
      controller.abort();
      window.clearTimeout(timeout);
    };
  }, [attempt]);

  return (
    <>
      <header><span>Cruise Portal</span></header>
      <main>
        <h1>Passenger Portal</h1>
        <p className="intro">This portal is being prepared. Passenger services are not yet available.</p>
        <section aria-labelledby="connection-heading">
          <h2 id="connection-heading">Service connection</h2>
          <p role="status" aria-live="polite">
            {connection === 'checking' && 'Checking the connection…'}
            {connection === 'connected' && 'Connected to Cruise Portal.'}
            {connection === 'unavailable' && 'Unable to connect. Please try again.'}
          </p>
          <button disabled={connection === 'checking'} onClick={() => {
            setConnection('checking');
            setAttempt(value => value + 1);
          }}>
            Check again
          </button>
        </section>
        <p className="note">Development preview · Fictional data only</p>
      </main>
    </>
  );
}
