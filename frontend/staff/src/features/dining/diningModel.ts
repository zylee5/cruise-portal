/** R-01 shared types, labels, and ship-local time helpers. The backend enforces every rule again. */
export type PriceType = 'COMPLIMENTARY' | 'PAID';
export type AdmissionType = 'RESERVATION_ONLY' | 'RESERVATION_AND_WALK_IN' | 'WALK_IN_ONLY';
export type MealPeriod = 'BREAKFAST' | 'LUNCH' | 'DINNER';
export type VoyageStatus = 'PLANNED' | 'ACTIVE' | 'COMPLETED';

export type Restaurant = { id: string; name: string; priceType: PriceType; defaultAdmissionType: AdmissionType; defaultSeats: number; revision: number;
  /** R-07: the staff member holds dining.reservations.access here. It shows the link only. */
  reservationsAccess?: boolean;
  /** R-07.1: the staff member holds dining.sessions.manage here. It hides controls only. */
  sessionsManage?: boolean;
  /** D-01-D-02 Decision 10: the staff member holds dining.menus.manage here. It shows the Menus tab only. */
  menusManage?: boolean;
  /** D-03-D-05: the staff member holds dining.attendance.scan here. It shows the Entry links only. */
  attendanceScan?: boolean };
export type Voyage = { id: string; name: string; startDate: string; endDate: string; status: VoyageStatus; shipTimezone: string };
export type Session = {
  id: string; restaurantId: string; voyageId: string; sessionDate: string; mealPeriod: MealPeriod; localStart: string; localEnd: string;
  timezone: string; startsAt: string; endsAt: string; seats: number; admissionType: AdmissionType;
  bookingOpensLocal: string | null; bookingClosesLocal: string | null;
  effectiveBookingOpensLocal: string | null; effectiveBookingClosesLocal: string | null; editable: boolean; revision: number;
  /** R-03: active reserved places, and whether the session ever had a reservation. */
  activePlaces: number; hadReservations: boolean;
};

export const admissionTypes: AdmissionType[] = ['RESERVATION_ONLY', 'RESERVATION_AND_WALK_IN', 'WALK_IN_ONLY'];
export const admissionInfo: Record<AdmissionType, { label: string; description: string }> = {
  RESERVATION_ONLY: { label: 'Reservation only', description: 'Passengers must reserve a seat.' },
  RESERVATION_AND_WALK_IN: { label: 'Reservation and walk-in', description: 'Reserved and walk-in guests share the seats.' },
  WALK_IN_ONLY: { label: 'Walk-in only', description: 'No reservations. Staff admit guests at the door.' },
};
export const admissionLabel = (type: AdmissionType) => admissionInfo[type]?.label ?? 'Other admission type';
export const priceLabel = (type: PriceType) => type === 'PAID' ? 'Paid' : 'Complimentary';
export const mealPeriods: MealPeriod[] = ['BREAKFAST', 'LUNCH', 'DINNER'];
export const mealLabel = (period: MealPeriod) => period === 'BREAKFAST' ? 'Breakfast' : period === 'LUNCH' ? 'Lunch' : 'Dinner';
export const voyageStatusLabel = (status: VoyageStatus) => status === 'PLANNED' ? 'planned' : status === 'ACTIVE' ? 'active' : 'completed';
export const schedulable = (voyage: Voyage) => voyage.status === 'PLANNED' || voyage.status === 'ACTIVE';

export function seatsError(value: string): string | undefined {
  if (!/^\d+$/u.test(value.trim())) return 'Enter a whole number from 1 to 1,000.';
  const seats = Number(value.trim());
  return seats < 1 || seats > 1000 ? 'Enter a whole number from 1 to 1,000.' : undefined;
}
export function restaurantNameError(value: string): string | undefined {
  const name = value.trim();
  if (!name) return 'Enter a restaurant name.';
  if ([...name].length > 80) return 'Use 80 characters or fewer.';
  if (/\p{Cc}/u.test(value)) return 'Remove line breaks and other control characters.';
  return undefined;
}

/* Local dates and times are plain strings: YYYY-MM-DD, HH:mm, and YYYY-MM-DDTHH:mm. Calculations use UTC so the browser zone has no effect. */
const parseDate = (date: string) => new Date(`${date}T00:00:00Z`);
const isoDate = (value: Date) => value.toISOString().slice(0, 10);
export const addDays = (date: string, days: number) => { const value = parseDate(date); value.setUTCDate(value.getUTCDate() + days); return isoDate(value); };
export function addMinutes(dateTime: string, minutes: number) {
  const value = new Date(`${dateTime}:00Z`);
  value.setUTCMinutes(value.getUTCMinutes() + minutes);
  return value.toISOString().slice(0, 16);
}
export function datesBetween(start: string, end: string) {
  const dates: string[] = [];
  for (let date = start; date <= end; date = addDays(date, 1)) dates.push(date);
  return dates;
}
const dayFormat = new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', weekday: 'short', day: 'numeric', month: 'short' });
const weekdayFormat = new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', weekday: 'short' });
const shortFormat = new Intl.DateTimeFormat('en-GB', { timeZone: 'UTC', day: 'numeric', month: 'short' });
/** "Mon 9 Nov" */
export const formatDay = (date: string) => dayFormat.format(parseDate(date)).replace(',', '');
export const formatWeekday = (date: string) => weekdayFormat.format(parseDate(date));
export const formatShortDate = (date: string) => shortFormat.format(parseDate(date));
/** "Sat 7 Nov – Wed 11 Nov 2026" */
export const formatRange = (start: string, end: string) => `${formatDay(start)} – ${formatDay(end)} ${end.slice(0, 4)}`;
/** "Mon 9 Nov, 17:30" */
export const formatDateTime = (dateTime: string) => `${formatDay(dateTime.slice(0, 10))}, ${dateTime.slice(11, 16)}`;

/** The current ship-local date-time, as YYYY-MM-DDTHH:mm. */
export function shipNow(timezone: string, now = new Date()) {
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', {
    timeZone: timezone, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).formatToParts(now).map(part => [part.type, part.value]));
  return `${parts.year}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}`;
}
export const shipToday = (timezone: string, now = new Date()) => shipNow(timezone, now).slice(0, 10);
/** "UTC+08:00" on the given date. */
export function utcOffset(timezone: string, date: string) {
  const name = new Intl.DateTimeFormat('en-US', { timeZone: timezone, timeZoneName: 'longOffset' })
    .formatToParts(new Date(`${date}T12:00:00Z`)).find(part => part.type === 'timeZoneName')?.value ?? 'GMT';
  return name === 'GMT' ? 'UTC+00:00' : name.replace('GMT', 'UTC');
}

export type SessionStatus = 'scheduled' | 'live' | 'ended';
export function sessionStatus(session: Pick<Session, 'startsAt' | 'endsAt'>, now = new Date()): SessionStatus {
  if (now < new Date(session.startsAt)) return 'scheduled';
  return now < new Date(session.endsAt) ? 'live' : 'ended';
}
export const statusLabel: Record<SessionStatus, string> = { scheduled: 'Scheduled', live: 'In progress', ended: 'Ended' };
export const sessionTitle = (session: Pick<Session, 'mealPeriod' | 'sessionDate' | 'localStart'>) =>
  `${mealLabel(session.mealPeriod)}, ${formatDay(session.sessionDate)}, ${session.localStart}`;
export const hasCustomBooking = (session: Session) => session.bookingOpensLocal !== null || session.bookingClosesLocal !== null;
/** "opens Sat 7 Nov 10:00, closes 16:00". The closing date shows only when it is not the session date. */
export function bookingSummary(session: Session) {
  const opens = session.effectiveBookingOpensLocal;
  const closes = session.effectiveBookingClosesLocal;
  if (!opens || !closes) return '';
  const closing = closes.slice(0, 10) === session.sessionDate ? closes.slice(11, 16) : `${formatDay(closes.slice(0, 10))} ${closes.slice(11, 16)}`;
  return `opens ${formatDay(opens.slice(0, 10))} ${opens.slice(11, 16)}, closes ${closing}`;
}

/* Default booking times (PRD §8.1) */
export const defaultOpens = (sessionDate: string) => `${addDays(sessionDate, -2)}T00:00`;
export const defaultCloses = (sessionDate: string, localStart: string) => addMinutes(`${sessionDate}T${localStart}`, -30);

/** Times from 00:00 in 15-minute steps (Amendment 5 for start and end; Amendment 2 for booking times). */
export const quarterHours = Array.from({ length: 96 }, (_, index) => `${String(Math.floor(index / 4)).padStart(2, '0')}:${String((index % 4) * 15).padStart(2, '0')}`);
const unique = (values: string[]) => [...new Set(values)].sort();

/** Dates in the booking lists: from the default opening date to the session date. */
export const bookingDates = (sessionDate: string) => datesBetween(addDays(sessionDate, -2), sessionDate);

/** Allowed opening times on one date: from the default opening, and before the closing time. */
export function openingTimes(sessionDate: string, date: string, closes: string) {
  const earliest = defaultOpens(sessionDate);
  return quarterHours.filter(time => `${date}T${time}` >= earliest && `${date}T${time}` < closes);
}
/** Allowed closing times on one date: after the opening time, and not after the session start. Off-step defaults stay in the list. */
export function closingTimes(sessionDate: string, localStart: string, date: string, opens: string) {
  const start = `${sessionDate}T${localStart}`;
  const extra = [defaultCloses(sessionDate, localStart), start].filter(value => value.slice(0, 10) === date).map(value => value.slice(11, 16));
  return unique([...quarterHours, ...extra]).filter(time => `${date}T${time}` > opens && `${date}T${time}` <= start);
}
