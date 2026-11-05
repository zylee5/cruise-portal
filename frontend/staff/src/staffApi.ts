export class StaffApiError extends Error {
  constructor(public code: string, message: string, public status: number, public fields: string[] = []) { super(message); }
}

export async function staffApi(path: string, method = 'GET', body?: unknown) {
  const options: RequestInit = { method, cache: 'no-store', signal: AbortSignal.timeout(15000) };
  if (method !== 'GET') {
    const csrf = await fetch('/api/v1/staff/auth/csrf', { cache: 'no-store', signal: AbortSignal.timeout(15000) });
    if (!csrf.ok) throw new StaffApiError('SERVICE_UNAVAILABLE', 'The service is unavailable. Try again later.', csrf.status);
    const token = await csrf.json();
    options.headers = { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token.token };
    options.body = body === undefined ? undefined : JSON.stringify(body);
  }
  const response = await fetch(`/api/v1/staff${path}`, options);
  if (response.status === 204) return null;
  const result = await response.json();
  if (!response.ok) throw new StaffApiError(result.code, result.message, response.status,
    Array.isArray(result.fields) ? result.fields.filter((field: unknown): field is string => typeof field === 'string') : []);
  return result;
}
