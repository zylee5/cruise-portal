import type { DiningSession } from '../../shared/passengerApi';

const mealNames: Record<string, string> = { BREAKFAST: 'Breakfast', LUNCH: 'Lunch', DINNER: 'Dinner' };
const admissionNames: Record<string, string> = {
  RESERVATION_ONLY: 'Reservation only', RESERVATION_AND_WALK_IN: 'Reservation and walk-in', WALK_IN_ONLY: 'Walk-in only',
};

export const mealName = (meal: string) => mealNames[meal] ?? meal;
export const mealWord = (meal: string) => mealName(meal).toLowerCase();
export const admissionName = (admission: string) => admissionNames[admission] ?? admission;

function utcDate(iso: string) {
  const match = /^(\d{4})-(\d{2})-(\d{2})/u.exec(iso);
  return match ? new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]))) : null;
}

function parts(iso: string) {
  const date = utcDate(iso);
  if (!date) return { weekday: iso, day: '', month: '' };
  const list = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' }).formatToParts(date);
  const part = (type: Intl.DateTimeFormatPartTypes) => list.find(item => item.type === type)?.value ?? '';
  return { weekday: part('weekday'), day: part('day'), month: part('month') };
}

/** "Sun 8 Nov" for a date (yyyy-mm-dd). */
export function dayName(iso: string) {
  const { weekday, day, month } = parts(iso);
  return `${weekday} ${day} ${month}`.trim();
}

/** The two lines of a day picker button. */
export function dayButton(iso: string, today: string) {
  const { weekday, day, month } = parts(iso);
  return iso === today ? { top: 'Today', main: `${weekday} ${day}` } : { top: weekday, main: `${day} ${month}` };
}

/** "17:30" for a local date-time on the session date, else "Sat 7 Nov, 17:30". */
export function localMoment(value: string, sessionDate: string) {
  const time = value.slice(11, 16);
  return value.slice(0, 10) === sessionDate ? time : `${dayName(value.slice(0, 10))}, ${time}`;
}

/** "Mon 9 Nov, 10:00" for a local date-time. */
export const localDateTime = (value: string) => `${dayName(value.slice(0, 10))}, ${value.slice(11, 16)}`;

export const seatsText = (count: number) => `${count} ${count === 1 ? 'seat' : 'seats'}`;

/** Share of seats in use, 0 to 100. */
export function usedShare(session: DiningSession) {
  if (session.seats <= 0) return 100;
  return Math.round(((session.seats - session.seatsLeft) / session.seats) * 100);
}

/** "Faye", "Faye and Gus", or "Ada, Faye and Gus". */
export function nameList(names: string[]) {
  if (names.length <= 1) return names.join('');
  return `${names.slice(0, -1).join(', ')} and ${names[names.length - 1]}`;
}
