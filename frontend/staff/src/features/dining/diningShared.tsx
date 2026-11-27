import type { Ref } from 'react';
import { StaffApiError } from '../../shared/staffApi';

/** Hash routes of the Dining area. Voyage and date are query values after the path. */
export type DiningRoute =
  | { view: 'list' }
  | { view: 'create' }
  | { view: 'edit'; restaurantId: string }
  | { view: 'restaurant'; restaurantId: string; voyageId?: string; date?: string }
  | { view: 'session-create'; restaurantId: string; voyageId?: string; date?: string }
  | { view: 'session-edit'; restaurantId: string; sessionId: string; voyageId?: string }
  | { view: 'copy'; restaurantId: string; voyageId?: string; date?: string }
  | { view: 'reservations'; restaurantId: string; sessionId: string; voyageId?: string }
  | { view: 'entry'; restaurantId: string; sessionId: string; voyageId?: string }
  | { view: 'session-menu'; restaurantId: string; sessionId: string; voyageId?: string }
  | { view: 'menus'; restaurantId: string; tab: MenusTab; voyageId?: string }
  | { view: 'menu-new'; restaurantId: string; meal?: 'BREAKFAST' | 'LUNCH' | 'DINNER'; voyageId?: string }
  | { view: 'menu-edit'; restaurantId: string; menuId: string; voyageId?: string }
  | { view: 'rotation'; restaurantId: string; voyageId?: string };
export type MenusTab = 'plan' | 'library' | 'permanent';

const uuid = '([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})';
export function readDiningRoute(hash = window.location.hash): DiningRoute {
  const [path, search = ''] = hash.split('?');
  const query = new URLSearchParams(search);
  const voyageId = /^[0-9a-f-]{36}$/i.test(query.get('voyage') ?? '') ? query.get('voyage')!.toLowerCase() : undefined;
  const date = /^\d{4}-\d{2}-\d{2}$/.test(query.get('date') ?? '') ? query.get('date')! : undefined;
  if (path === '#/restaurants/new') return { view: 'create' };
  let match = path.match(new RegExp(`^#/restaurants/${uuid}$`, 'i'));
  if (match) return { view: 'restaurant', restaurantId: match[1].toLowerCase(), voyageId, date };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/edit$`, 'i'));
  if (match) return { view: 'edit', restaurantId: match[1].toLowerCase() };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/copy$`, 'i'));
  if (match) return { view: 'copy', restaurantId: match[1].toLowerCase(), voyageId, date };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/sessions/new$`, 'i'));
  if (match) return { view: 'session-create', restaurantId: match[1].toLowerCase(), voyageId, date };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/sessions/${uuid}/reservations$`, 'i'));
  if (match) return { view: 'reservations', restaurantId: match[1].toLowerCase(), sessionId: match[2].toLowerCase(), voyageId };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/sessions/${uuid}/entry$`, 'i'));
  if (match) return { view: 'entry', restaurantId: match[1].toLowerCase(), sessionId: match[2].toLowerCase(), voyageId };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/sessions/${uuid}/menu$`, 'i'));
  if (match) return { view: 'session-menu', restaurantId: match[1].toLowerCase(), sessionId: match[2].toLowerCase(), voyageId };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/menus(?:/(plan|library|permanent))?$`, 'i'));
  if (match) return { view: 'menus', restaurantId: match[1].toLowerCase(), tab: (match[2]?.toLowerCase() ?? 'plan') as MenusTab, voyageId };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/menus/new$`, 'i'));
  if (match) {
    const meal = query.get('meal');
    return { view: 'menu-new', restaurantId: match[1].toLowerCase(), voyageId,
      meal: meal === 'BREAKFAST' || meal === 'LUNCH' || meal === 'DINNER' ? meal : undefined };
  }
  match = path.match(new RegExp(`^#/restaurants/${uuid}/menus/rotation$`, 'i'));
  if (match) return { view: 'rotation', restaurantId: match[1].toLowerCase(), voyageId };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/menus/${uuid}$`, 'i'));
  if (match) return { view: 'menu-edit', restaurantId: match[1].toLowerCase(), menuId: match[2].toLowerCase(), voyageId };
  match = path.match(new RegExp(`^#/restaurants/${uuid}/sessions/${uuid}$`, 'i'));
  if (match) return { view: 'session-edit', restaurantId: match[1].toLowerCase(), sessionId: match[2].toLowerCase(), voyageId };
  return { view: 'list' };
}
export function menusHash(restaurantId: string, tab: MenusTab, voyageId?: string) {
  return `#/restaurants/${restaurantId}/menus/${tab}${voyageId ? `?voyage=${voyageId}` : ''}`;
}
export function restaurantHash(restaurantId: string, voyageId?: string, date?: string) {
  const query = new URLSearchParams();
  if (voyageId) query.set('voyage', voyageId);
  if (date) query.set('date', date);
  const search = query.toString();
  return `#/restaurants/${restaurantId}${search ? `?${search}` : ''}`;
}

/** A message for the next page. R-01.1 adds skip details and the IDs of added sessions, which show a "New" label. */
export type Notice = { message: string; details?: string[]; added?: string[] };
export type Navigate = (hash: string, notice?: string | Notice) => void;
export type FeedbackItem = { href: string; text: string };
export type Feedback = { tone: 'error' | 'warning' | 'success' | 'info'; message: string; items?: FeedbackItem[]; details?: string[] } | null;

/** One message area per page. Errors and warnings are alerts; success is a polite status. */
export function DiningFeedback({ feedback, summaryRef }: { feedback: Feedback; summaryRef?: Ref<HTMLDivElement> }) {
  const alert = feedback?.tone === 'error' || feedback?.tone === 'warning';
  const className = !feedback ? 'form-feedback' : feedback.tone === 'error' ? 'error-summary'
    : feedback.tone === 'warning' ? 'form-feedback warning' : feedback.tone === 'info' ? 'form-feedback info' : 'form-feedback';
  return <div ref={summaryRef} tabIndex={-1} role={alert ? 'alert' : 'status'} aria-live={alert ? 'assertive' : 'polite'} className={className}>
    {feedback && <p>{feedback.message}</p>}
    {feedback?.details?.map(detail => {
      // "Skipped on Mon 9 Nov: …" shows its label in bold, as in the R-01.1 mock.
      const split = detail.indexOf(': ');
      return <p className="skips" key={detail}>{split > 0 ? <><strong>{detail.slice(0, split + 1)}</strong>{detail.slice(split + 1)}</> : detail}</p>;
    })}
    {feedback?.items && feedback.items.length > 0 && <ul>{feedback.items.map(item => <li key={item.href + item.text}>
      <a href={item.href} onClick={event => {
        event.preventDefault();
        document.getElementById(item.href.slice(1))?.focus();
      }}>{item.text}</a></li>)}</ul>}
  </div>;
}

export function errorMessage(error: unknown) {
  return error instanceof Error && error.message ? error.message : 'The service is unavailable. Try again later.';
}
export const isCode = (error: unknown, code: string) => error instanceof StaffApiError && error.code === code;
export const isDenied = (error: unknown) => error instanceof StaffApiError && error.status === 403 && error.code === 'ACCESS_DENIED';

export function LockIcon() {
  return <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true" focusable="false">
    <rect x="5" y="11" width="14" height="10" rx="2" /><path d="M8 11V8a4 4 0 018 0v3" />
  </svg>;
}
export function ClockIcon() {
  return <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" aria-hidden="true" focusable="false">
    <circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" />
  </svg>;
}
