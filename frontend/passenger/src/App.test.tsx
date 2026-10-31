import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { App } from './App';

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.useRealTimers(); });

function response(body: unknown, ok = true) {
  return { ok, json: async () => body } as Response;
}

describe('service connection', () => {
  it('calls the same-origin backend and shows its successful response', async () => {
    const fetch = vi.fn().mockResolvedValue(response({ status: 'UP' }));
    vi.stubGlobal('fetch', fetch);
    render(<App />);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Passenger Portal');
    await screen.findByText('Connected to Cruise Portal.');
    expect(fetch).toHaveBeenCalledWith('/api/v1/health', expect.objectContaining({ cache: 'no-store' }));
  });

  it.each([
    ['HTTP failure', () => Promise.resolve(response({}, false))],
    ['unhealthy service', () => Promise.resolve(response({ status: 'DOWN' }))],
    ['invalid response', () => Promise.resolve(response(null))],
    ['invalid JSON', () => Promise.resolve({ ok: true, json: () => Promise.reject(new Error('Invalid JSON')) })],
    ['network failure', () => Promise.reject(new TypeError('Network error'))],
  ])('shows a recoverable error for %s', async (_, failure) => {
    const fetch = vi.fn().mockImplementationOnce(failure).mockResolvedValue(response({ status: 'UP' }));
    vi.stubGlobal('fetch', fetch);
    render(<App />);
    await screen.findByText('Unable to connect. Please try again.');
    fireEvent.click(screen.getByRole('button', { name: 'Check again' }));
    await screen.findByText('Connected to Cruise Portal.');
  });

  it('disables repeated requests while checking and aborts on unmount', async () => {
    const fetch = vi.fn().mockImplementation(() => new Promise(() => {}));
    vi.stubGlobal('fetch', fetch);
    const { unmount } = render(<App />);
    expect(screen.getByRole('button')).toBeDisabled();
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(1));
    const signal = fetch.mock.calls[0][1].signal as AbortSignal;
    unmount();
    expect(signal.aborted).toBe(true);
  });

  it('times out a stalled request and offers a retry', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('fetch', vi.fn().mockImplementation((_url, { signal }: RequestInit) =>
      new Promise((_resolve, reject) => signal!.addEventListener('abort', () => reject(new Error('Aborted'))))));
    render(<App />);
    await act(async () => { await vi.advanceTimersByTimeAsync(8000); });
    expect(screen.getByRole('status')).toHaveTextContent('Unable to connect. Please try again.');
    expect(screen.getByRole('button')).toBeEnabled();
  });
});
