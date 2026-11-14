import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

// Fictional PINs that tests/ci/verify.sh gives to the F-04 passengers in the disposable verification stack.
const origin = 'https://passenger:8443';
const reference = 'FICTIONAL-NOV-001';
const pins = { ada: '482913', ben: '571046', cy: '639205', dee: '704318' };

async function signIn(page: Page, bookingReference: string, pin: string) {
  await page.goto(origin);
  await page.getByLabel('Booking reference', { exact: true }).fill(bookingReference);
  await page.getByLabel('PIN', { exact: true }).fill(pin);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
}

test('a passenger signs in over HTTPS, sees only their own voyage, and signs out', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  await signIn(page, 'fictional-nov-001', pins.ada);
  // R-07: sign-in lands on My plans. The avatar opens Your voyage, which holds the F-09 card and Sign out.
  await expect(page.getByRole('heading', { level: 1, name: 'My itinerary' })).toBeFocused();
  await page.getByRole('link', { name: 'Your voyage and sign out' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Your voyage' })).toBeFocused();
  await expect(page.getByRole('heading', { level: 2, name: 'Fictional November voyage' })).toBeVisible();
  const facts = page.locator('dl');
  await expect(facts).toContainText('Ada Fictional');
  await expect(facts).toContainText(reference);
  await expect(facts).toContainText('UTC+08:00');

  const session = (await page.context().cookies()).find(cookie => cookie.name === 'PASSENGER_SESSION');
  expect(session?.secure).toBeTruthy();
  expect(session?.httpOnly).toBeTruthy();
  expect(session?.sameSite).toBe('Lax');
  const voyage = await (await page.request.get(`${origin}/api/v1/passenger/me/voyage`)).json();
  expect(Object.keys(voyage).sort()).toEqual(['bookingReference', 'cabinLabel', 'endDate', 'givenName', 'shipName',
    'shipTimezone', 'startDate', 'surname', 'voyageName']);
  expect(voyage.givenName).toBe('Ada');
  // R-01 fixtures: the active voyage starts on the ship-local date before the load date.
  const shipToday = new Intl.DateTimeFormat('en-CA', { timeZone: voyage.shipTimezone }).format(new Date());
  const yesterday = new Date(`${shipToday}T00:00:00Z`);
  yesterday.setUTCDate(yesterday.getUTCDate() - 1);
  expect(voyage.startDate).toBe(yesterday.toISOString().slice(0, 10));
  const startDay = new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' })
    .format(yesterday).replace(',', '');
  await expect(page.getByText(startDay, { exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBeTruthy();
  await page.screenshot({ path: `test-results/passenger-summary-${test.info().project.name}.png`, fullPage: true });

  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Sign in' })).toBeFocused();
  expect((await page.request.get(`${origin}/api/v1/passenger/auth/session`)).status()).toBe(401);
  expect(errors).toEqual([]);
});

test('two passengers in one group see different summaries in separate sessions', async ({ browser }) => {
  const adaContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const benContext = await browser.newContext({ ignoreHTTPSErrors: true });
  const ada = await adaContext.newPage();
  const ben = await benContext.newPage();
  await signIn(ada, reference, pins.ada);
  await signIn(ben, reference, pins.ben);
  for (const page of [ada, ben]) {
    await expect(page.getByRole('heading', { level: 1, name: 'My itinerary' })).toBeAttached();
    await page.getByRole('link', { name: 'Your voyage and sign out' }).click();
  }
  await expect(ada.locator('dl')).toContainText('Ada Fictional');
  await expect(ben.locator('dl')).toContainText('Ben Fictional');
  await expect(ben.locator('dl')).not.toContainText('Ada Fictional');
  await adaContext.close();
  await benContext.close();
});

test('ineligible passengers and unknown references get the same failure', async ({ page }) => {
  for (const [bookingReference, pin] of [[reference, pins.cy], ['FICTIONAL-DEC-001', pins.dee], ['FICTIONAL-NONE-999', pins.ada]]) {
    await signIn(page, bookingReference, pin);
    await expect(page.getByRole('alert')).toHaveText('Sign-in failed. Check your booking reference and PIN.');
    await expect(page.getByLabel('Booking reference', { exact: true })).toHaveValue(bookingReference);
    await expect(page.getByLabel('PIN', { exact: true })).toHaveValue('');
  }
});

test('a PIN that is not 6 digits is checked before any request', async ({ page }) => {
  const logins: string[] = [];
  page.on('request', request => { if (request.url().endsWith('/auth/login')) logins.push(request.url()); });
  await signIn(page, reference, '1234');
  await expect(page.getByRole('alert')).toContainText('PIN: Enter 6 digits.');
  await expect(page.getByLabel('PIN', { exact: true })).toHaveAttribute('aria-invalid', 'true');
  expect(logins).toEqual([]);
  await page.screenshot({ path: `test-results/passenger-sign-in-${test.info().project.name}.png`, fullPage: true });
});

test('the passenger API rejects a login without CSRF and an oversized body', async ({ request }) => {
  const api = `${origin}/api/v1/passenger`;
  expect((await request.get(`${api}/me/voyage`)).status()).toBe(401);
  expect((await request.post(`${api}/auth/login`, { data: { bookingReference: reference, pin: pins.ada } })).status()).toBe(403);
  expect((await request.post(`${api}/auth/login`, { data: 'x'.repeat(8193) })).status()).toBe(413);
});

test('local Swagger UI signs a passenger in, reads the voyage, and signs out with automatic CSRF', async ({ page }) => {
  const external: string[] = [];
  page.on('request', request => {
    if (!request.url().startsWith(`${origin}/`)) external.push(request.url());
  });
  await page.goto(`${origin}/docs/`);
  await expect(page.getByRole('heading', { name: 'Cruise Portal Passenger API' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Open Passenger Portal' })).toHaveAttribute('href', '/');

  const login = page.locator('.opblock').filter({ hasText: '/api/v1/passenger/auth/login' });
  await login.locator('.opblock-summary').click();
  await login.getByRole('button', { name: 'Try it out' }).click();
  await login.locator('textarea').fill(JSON.stringify({ bookingReference: reference, pin: pins.ben }));
  const signedIn = page.waitForResponse(response => response.url().endsWith('/auth/login') && response.request().method() === 'POST');
  await login.getByRole('button', { name: 'Execute', exact: true }).click();
  expect((await signedIn).status()).toBe(200);

  const voyage = page.locator('.opblock').filter({ hasText: '/api/v1/passenger/me/voyage' });
  await voyage.locator('.opblock-summary').click();
  await voyage.getByRole('button', { name: 'Try it out' }).click();
  const summary = page.waitForResponse(response => response.url().endsWith('/me/voyage'));
  await voyage.getByRole('button', { name: 'Execute', exact: true }).click();
  expect(await (await summary).json()).toMatchObject({ givenName: 'Ben', bookingReference: reference });

  const logout = page.locator('.opblock').filter({ hasText: '/api/v1/passenger/auth/logout' });
  await logout.locator('.opblock-summary').click();
  await logout.getByRole('button', { name: 'Try it out' }).click();
  const signedOut = page.waitForResponse(response => response.url().endsWith('/auth/logout') && response.request().method() === 'POST');
  await logout.getByRole('button', { name: 'Execute', exact: true }).click();
  expect((await signedOut).status()).toBe(204);
  expect((await page.request.get(`${origin}/api/v1/passenger/auth/session`)).status()).toBe(401);
  expect(external).toEqual([]);
  const raw = await (await page.request.get(`${origin}/api/v1/passenger/openapi`)).json();
  expect(Object.keys(raw.paths).sort()).toEqual(['/api/v1/passenger/auth/csrf', '/api/v1/passenger/auth/login',
    '/api/v1/passenger/auth/logout', '/api/v1/passenger/auth/session', '/api/v1/passenger/dining/group', '/api/v1/passenger/dining/menu-files/{fileId}', '/api/v1/passenger/dining/reservations',
    '/api/v1/passenger/dining/reservations/{reservationId}',
    '/api/v1/passenger/dining/reservations/{reservationId}/attendees',
    '/api/v1/passenger/dining/reservations/{reservationId}/attendees/{passengerId}/remove',
    '/api/v1/passenger/dining/reservations/{reservationId}/cancel',
    '/api/v1/passenger/dining/reservations/{reservationId}/transfer', '/api/v1/passenger/dining/sessions',
    '/api/v1/passenger/dining/sessions/{sessionId}/menu',
    '/api/v1/passenger/me/itinerary', '/api/v1/passenger/me/managed-reservations', '/api/v1/passenger/me/voyage']);
  await page.screenshot({ path: `test-results/passenger-docs-${test.info().project.name}.png`, fullPage: true });
});

test('each portal origin serves the Swagger UI for its own API', async ({ request }) => {
  const passengerDocs = await (await request.get(`${origin}/docs/initializer.js`)).text();
  expect(passengerDocs).toContain('/api/v1/${portal}/openapi');
  expect(await (await request.get(`${origin}/docs/index.html`)).text()).toContain('data-portal="passenger"');
  expect(await (await request.get('https://staff:8443/docs/index.html')).text()).toContain('data-portal="staff"');
});
