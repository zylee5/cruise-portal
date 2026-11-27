/** R-01.1: repeat and copy of dining sessions. Each result is an ordinary R-01 session; the backend checks every rule again. */
import type { ReactNode } from 'react';
import { AccountActionDialog } from '../../../shared/AccountActionDialog';
import { staffApi } from '../../../shared/staffApi';
import { addDays, admissionLabel, formatDay, mealLabel } from '../diningModel';
import type { AdmissionType, MealPeriod, Session } from '../diningModel';
import { DiningFeedback } from '../diningShared';
import type { Feedback, Notice } from '../diningShared';

export type BatchItem = {
  sessionDate: string; mealPeriod: MealPeriod; localStart: string; localEnd: string; seats: number; admissionType: AdmissionType;
  bookingOpensLocal: string | null; bookingClosesLocal: string | null;
};
export type BatchReason = 'SESSION_OVERLAP' | 'SESSION_STARTED' | 'INVALID_TIME' | 'INVALID_BOOKING_TIME';
export type BatchResult = {
  index: number; outcome: 'ADD' | 'ADDED' | 'SKIPPED'; reason: BatchReason | null;
  conflict: { mealPeriod: MealPeriod; localStart: string; localEnd: string } | null; session: Session | null;
};

const batchPath = (restaurantId: string) => `/dining/restaurants/${restaurantId}/sessions`;
export async function previewBatch(restaurantId: string, voyageId: string, items: BatchItem[]): Promise<BatchResult[]> {
  return (await staffApi(`${batchPath(restaurantId)}/batch-preview`, 'POST', { voyageId, items })).items;
}
export async function createBatch(restaurantId: string, voyageId: string, items: BatchItem[], mutationId: string): Promise<BatchResult[]> {
  return (await staffApi(`${batchPath(restaurantId)}/batch`, 'POST', { mutationId, voyageId, items })).items;
}

const dayNumber = (date: string) => Date.UTC(+date.slice(0, 4), +date.slice(5, 7) - 1, +date.slice(8, 10)) / 86_400_000;
/** Moves a custom booking time with its session: the same day offset from the session date and the same local time. */
export function shiftBooking(value: string | null, fromDate: string, toDate: string) {
  if (!value) return null;
  return `${addDays(value.slice(0, 10), dayNumber(toDate) - dayNumber(fromDate))}T${value.slice(11, 16)}`;
}
/** One item for each date, with the values of the source session. */
export const itemsForDates = (source: BatchItem, dates: string[]): BatchItem[] => dates.map(date => ({
  ...source, sessionDate: date,
  bookingOpensLocal: shiftBooking(source.bookingOpensLocal, source.sessionDate, date),
  bookingClosesLocal: shiftBooking(source.bookingClosesLocal, source.sessionDate, date),
}));
export const itemFromSession = (session: Session): BatchItem => ({
  sessionDate: session.sessionDate, mealPeriod: session.mealPeriod, localStart: session.localStart, localEnd: session.localEnd,
  seats: session.seats, admissionType: session.admissionType,
  bookingOpensLocal: session.admissionType === 'WALK_IN_ONLY' ? null : session.bookingOpensLocal,
  bookingClosesLocal: session.admissionType === 'WALK_IN_ONLY' ? null : session.bookingClosesLocal,
});

/** Custom booking times relative to each session date: "opens 1 day before at 10:00, closes on the session date at 16:00". */
export function relativeBooking(item: Pick<BatchItem, 'sessionDate' | 'bookingOpensLocal' | 'bookingClosesLocal'>) {
  const when = (value: string) => {
    const days = dayNumber(item.sessionDate) - dayNumber(value.slice(0, 10));
    const day = days === 0 ? 'on the session date' : `${days} ${days === 1 ? 'day' : 'days'} before`;
    return `${day} at ${value.slice(11, 16)}`;
  };
  return [item.bookingOpensLocal && `opens ${when(item.bookingOpensLocal)}`, item.bookingClosesLocal && `closes ${when(item.bookingClosesLocal)}`]
    .filter(Boolean).join(', ');
}

/** Repeat review summary: the shared values. Booking times show only when they are custom (mock A4). */
export function RepeatFacts({ item }: { item: BatchItem }) {
  const booking = relativeBooking(item);
  return <dl className="dialog-facts"><dt>Seats</dt><dd>{item.seats}</dd><dt>Admission</dt><dd>{admissionLabel(item.admissionType)}</dd>
    {booking && <><dt>Booking times</dt><dd>{booking.replace(/^./, letter => letter.toUpperCase())}</dd></>}</dl>;
}

export function skipReason(result: BatchResult) {
  switch (result.reason) {
    case 'SESSION_OVERLAP': return result.conflict
      ? `Overlaps ${mealLabel(result.conflict.mealPeriod)} ${result.conflict.localStart}–${result.conflict.localEnd}` : 'Overlaps another session';
    case 'SESSION_STARTED': return 'The start time has passed';
    case 'INVALID_TIME': return 'This time does not exist on this date';
    case 'INVALID_BOOKING_TIME': return 'The booking times are not valid on this date';
    default: return 'Not added';
  }
}
export const listText = (values: string[]) => values.length <= 1 ? values.join('')
  : values.length === 2 ? `${values[0]} and ${values[1]}` : `${values.slice(0, -1).join(', ')}, and ${values[values.length - 1]}`;
const plural = (count: number, word: string) => `${count} ${word}${count === 1 ? '' : 's'}`;
const unique = (values: string[]) => [...new Set(values)];

/** Result message after a repeat: the added dates, then each skipped date with its reason. */
export function repeatNotice(items: BatchItem[], results: BatchResult[]): Notice {
  const added = results.filter(result => result.outcome === 'ADDED');
  const meal = mealLabel(items[0].mealPeriod).toLowerCase();
  return {
    message: `${plural(added.length, `${meal} session`)} added: ${listText(added.map(result => formatDay(items[result.index].sessionDate)))}.`,
    details: results.filter(result => result.outcome === 'SKIPPED')
      .map(result => `Skipped ${formatDay(items[result.index].sessionDate)}: ${skipReason(result).toLowerCase()}.`),
    added: added.flatMap(result => result.session ? [result.session.id] : []),
  };
}
/** Result message after a copy: the target dates, then each skipped copy with its reason. */
export function copyNotice(source: string, items: BatchItem[], results: BatchResult[]): Notice {
  const added = results.filter(result => result.outcome === 'ADDED');
  return {
    message: `${plural(added.length, 'session')} copied from ${formatDay(source)} to ${listText(unique(added.map(result => formatDay(items[result.index].sessionDate))))}.`,
    // One line for each date, as in the mock: "Skipped on Mon 9 Nov: Breakfast 07:00–09:30 and Lunch 12:00–14:00 overlap sessions that exist."
    details: unique(results.filter(result => result.outcome === 'SKIPPED').map(result => items[result.index].sessionDate)).sort().map(date => {
      const skipped = results.filter(result => result.outcome === 'SKIPPED' && items[result.index].sessionDate === date)
        .sort((a, b) => items[a.index].localStart.localeCompare(items[b.index].localStart));
      const name = (result: BatchResult) => `${mealLabel(items[result.index].mealPeriod)} ${items[result.index].localStart}–${items[result.index].localEnd}`;
      const text = skipped.every(result => result.reason === 'SESSION_OVERLAP')
        ? `${listText(skipped.map(name))} ${skipped.length === 1 ? 'overlaps a session that exists' : 'overlap sessions that exist'}`
        : listText(skipped.map(result => `${name(result)} (${skipReason(result).toLowerCase()})`));
      return `Skipped on ${formatDay(date)}: ${text}.`;
    }),
    added: added.flatMap(result => result.session ? [result.session.id] : []),
  };
}

/** "Booking opens Sun 8 Nov 10:00, closes 16:00" for custom times only. A closing time on the session date shows the time only. */
function bookingText(item: BatchItem) {
  const at = (value: string) => value.slice(0, 10) === item.sessionDate ? value.slice(11, 16) : `${formatDay(value.slice(0, 10))} ${value.slice(11, 16)}`;
  const parts = [item.bookingOpensLocal && `opens ${formatDay(item.bookingOpensLocal.slice(0, 10))} ${item.bookingOpensLocal.slice(11, 16)}`,
    item.bookingClosesLocal && `closes ${at(item.bookingClosesLocal)}`].filter(Boolean);
  return parts.length ? `Booking ${parts.join(', ')}` : '';
}

const AddIcon = () => <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round"
  strokeLinejoin="round" aria-hidden="true" focusable="false"><path d="M5 12l5 5L20 7" /></svg>;
const SkipIcon = () => <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round"
  aria-hidden="true" focusable="false"><path d="M6 6l12 12M18 6L6 18" /></svg>;

/** The review before a save (mock A4 and B3). Rows are in date order; the date shows once for each group. */
export function ReviewDialog({ title, facts, items, results, withSession, unit, pending, feedback, onBack, onConfirm }: {
  title: string; facts?: ReactNode; items: BatchItem[]; results: BatchResult[]; withSession: boolean; unit: 'date' | 'session';
  pending: boolean; feedback: Feedback; onBack: () => void; onConfirm: () => void;
}) {
  const adds = results.filter(result => result.outcome !== 'SKIPPED').length;
  const skips = results.length - adds;
  const sorted = [...results].sort((a, b) => {
    const left = items[a.index]; const right = items[b.index];
    return left.sessionDate.localeCompare(right.sessionDate) || left.localStart.localeCompare(right.localStart);
  });
  return <AccountActionDialog title={title} pending={pending} onDismiss={onBack} wide>
    <DiningFeedback feedback={feedback} />
    {facts}
    <p id="account-action-description" className="sr-only">Each row shows whether the portal adds the session on that date.</p>
    {skips > 0 && <p className="review-skip"><svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.25"
      strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false"><path d="M12 3l9.5 17h-19z" /><path d="M12 10v4M12 17.5v.01" /></svg>
      <span>{plural(skips, unit)} {skips === 1 ? 'is' : 'are'} skipped. See the {skips === 1 ? 'reason' : 'reasons'} in the list.</span></p>}
    <div className="review-scroll"><table className="review-table">
      <thead><tr><th scope="col">Date</th>{withSession && <th scope="col">Session</th>}<th scope="col">Result</th></tr></thead>
      <tbody>{sorted.map((result, position) => {
        const item = items[result.index];
        const first = position === 0 || items[sorted[position - 1].index].sessionDate !== item.sessionDate;
        const custom = bookingText(item);
        return <tr key={result.index} className={first && position > 0 ? 'date-start' : undefined}>
          <th scope="row">{first ? formatDay(item.sessionDate) : <span className="sr-only">{formatDay(item.sessionDate)}</span>}</th>
          {withSession && <td>{mealLabel(item.mealPeriod)}, {item.localStart}–{item.localEnd}
            {custom && <small className="date-note">{custom}</small>}</td>}
          <td>{result.outcome === 'SKIPPED'
            ? <span className="result skip"><SkipIcon /><span>Skipped<small>{skipReason(result)}</small></span></span>
            : <span className="result add"><AddIcon /><span>Will be added</span></span>}</td>
        </tr>;
      })}</tbody>
    </table></div>
    <div className="action-row dialog-actions">
      <button type="button" className="secondary compact" data-initial-focus disabled={pending} onClick={onBack}>Back</button>
      <button type="button" className="compact" disabled={pending || adds === 0} onClick={onConfirm}>
        {adds === 0 ? 'Nothing to add' : pending ? 'Adding sessions…' : `Add ${plural(adds, 'session')}`}</button>
    </div>
  </AccountActionDialog>;
}
