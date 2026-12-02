export const unavailable = 'The service is unavailable. Try again later.';

export class PassengerApiError extends Error {
  /** The complete error body, for codes that carry extra fields (R-03 §3). */
  constructor(public code: string, message: string, public status: number, public body: Record<string, unknown> = {}) { super(message); }
}

export type VoyageSummary = {
  givenName: string; surname: string; bookingReference: string; shipName: string; voyageName: string;
  startDate: string; endDate: string; shipTimezone: string; cabinLabel: string | null;
};

export type Availability = 'OPEN' | 'FULL' | 'NOT_YET_OPEN' | 'CLOSED' | 'WALK_IN_ONLY';

export type DiningSession = {
  id: string; restaurantId: string; restaurantName: string; priceType: string; sessionDate: string; mealPeriod: string;
  localStart: string; localEnd: string; timezone: string; startsAt: string; endsAt: string; admissionType: string;
  seats: number; seatsLeft: number; bookingOpensLocal: string | null; bookingClosesLocal: string | null; availability: Availability;
  /** R-03: the viewer's active reservation in this session. */
  mine?: { reservationId: string; manager: boolean; attending: boolean; attendeeNames: string[]; managerGivenName: string } | null;
  /** R-03: the viewer's own dining-limit conflict as an attendee. */
  ownConflict?: Conflict | null;
};

export type Conflict = { reason: string; restaurantName: string; mealPeriod: string; localStart: string; sessionDate: string };

export type Viewer = { passengerId: string; adult: boolean; eligible: boolean };

export type DiningWindow = { timezone: string; today: string; dates: string[]; items: DiningSession[]; viewer?: Viewer };

export type Person = { passengerId: string; givenName: string; surname: string; minor?: boolean };

export type Attendee = Person & { minor: boolean; canManage?: boolean;
  /** D-05: staff released this place after the grace period. releasedAt is ship-local HH:mm. */
  status?: 'ACTIVE' | 'RELEASED'; releasedAt?: string | null;
  /** SEC-07: true once a dining entry is recorded for this attendee in this session. */
  entered?: boolean };

export type Reservation = {
  id: string; status: 'ACTIVE' | 'CANCELLED'; revision: number; session: DiningSession;
  createdBy: Person; manager: Person; attendees: Attendee[];
  viewer: { passengerId: string; manager: boolean; attendee: boolean };
  addUntilLocal: string | null; changeUntilLocal: string;
  leavePreview?: { successor: Person | null; cancels: boolean; losing: Person[] } | null;
};

/** R-04: an eligible member of the viewer's booking group. */
export type GroupMember = Person & { minor: boolean; onboard: boolean; viewer: boolean };

const base = '/api/v1/passenger';
const timeout = () => AbortSignal.timeout(15000);

async function errorFrom(response: Response): Promise<PassengerApiError> {
  try {
    const body = await response.json();
    if (typeof body?.code === 'string' && typeof body?.message === 'string') {
      return new PassengerApiError(body.code, body.message, response.status, body);
    }
  } catch { /* A body that is not the error format is a service failure. */ }
  return new PassengerApiError('SERVICE_UNAVAILABLE', unavailable, response.status);
}

/** Sends one request to the passenger API. Each call sends exactly once: the client never retries. */
export async function passengerApi<T>(path: string, method: 'GET' | 'POST' = 'GET', body?: unknown): Promise<T | null> {
  const options: RequestInit = { method, cache: 'no-store', signal: timeout() };
  if (method === 'POST') {
    const csrf = await fetch(`${base}/auth/csrf`, { cache: 'no-store', signal: timeout() });
    if (!csrf.ok) throw await errorFrom(csrf);
    const token = await csrf.json();
    options.headers = { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token.token };
    options.body = body === undefined ? undefined : JSON.stringify(body);
  }
  const response = await fetch(`${base}${path}`, options);
  if (!response.ok) throw await errorFrom(response);
  if (response.status === 204) return null;
  return await response.json() as T;
}
