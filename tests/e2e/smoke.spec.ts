import { expect, test } from '@playwright/test';

test('staff signs in and out with the real HTTPS backend', async ({ page }) => {
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('staff-000001');
  await expect(page.getByLabel('Staff ID', { exact: true })).toHaveValue('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Staff accounts', exact: true })).toBeVisible();
  const cookies = await page.context().cookies();
  const session = cookies.find(cookie => cookie.name === 'STAFF_SESSION');
  expect(session?.secure).toBeTruthy();
  expect(session?.httpOnly).toBeTruthy();
  expect(session?.sameSite).toBe('Lax');
  expect((await page.request.get('https://staff:8443/api/v1/staff/openapi')).status()).toBe(200);
  const audit = await page.request.get('https://staff:8443/api/v1/staff/audit/events');
  expect(audit.status()).toBe(200);
  const menu = page.getByRole('button', { name: 'Menu', exact: true });
  if (await menu.isVisible()) await menu.click();
  await page.getByRole('button', { name: 'Sign out', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Sign in', exact: true })).toBeVisible();
  expect((await page.request.get('https://staff:8443/api/v1/staff/auth/session')).status()).toBe(401);
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBeTruthy();
  await page.screenshot({ path: `test-results/staff-${test.info().project.name}.png`, fullPage: true });
});


test('staff HTTPS API rejects missing CSRF, anonymous audit access, and oversized bodies', async ({ request }) => {
  const origin = 'https://staff:8443/api/v1/staff';
  expect((await request.get(`${origin}/audit/events`)).status()).toBe(401);
  expect((await request.post(`${origin}/auth/login`, { data: { staffId: 'STAFF-000001', password: 'wrong' } })).status()).toBe(403);
  expect((await request.post(`${origin}/auth/login`, { data: 'x'.repeat(8193) })).status()).toBe(413);
  const csrf = await (await request.get(`${origin}/auth/csrf`)).json();
  const failed = await request.post(`${origin}/auth/login`, {
    headers: { 'X-CSRF-TOKEN': csrf.token }, data: { staffId: 'STAFF-999998', password: 'unknown-account' },
  });
  expect(failed.status()).toBe(401);
  expect((await failed.json()).code).toBe('INVALID_CREDENTIALS');
});

test('local Swagger UI executes login, authenticated session, and logout with automatic CSRF', async ({ page }) => {
  const external: string[] = [];
  page.on('request', request => {
    if (!request.url().startsWith('https://staff:8443/')) external.push(request.url());
  });
  await page.goto('https://staff:8443/docs/');
  await expect(page.getByRole('heading', { name: 'Cruise Portal Staff API' })).toBeVisible();
  const login = page.locator('.opblock').filter({ hasText: '/api/v1/staff/auth/login' });
  await login.locator('.opblock-summary').click();
  await login.getByRole('button', { name: 'Try it out' }).click();
  await login.locator('textarea').fill(JSON.stringify({ staffId: 'STAFF-000001', password: 'Disposable-Staff-Test-Only' }));
  const signedIn = page.waitForResponse(response => response.url().endsWith('/auth/login') && response.request().method() === 'POST');
  await login.getByRole('button', { name: 'Execute', exact: true }).click();
  expect((await signedIn).status()).toBe(200);

  const session = page.locator('.opblock').filter({ hasText: '/api/v1/staff/auth/session' });
  await session.locator('.opblock-summary').click();
  await session.getByRole('button', { name: 'Try it out' }).click();
  const identity = page.waitForResponse(response => response.url().endsWith('/auth/session'));
  await session.getByRole('button', { name: 'Execute', exact: true }).click();
  expect(await (await identity).json()).toMatchObject({ staffId: 'STAFF-000001', passwordChangeRequired: false });

  const logout = page.locator('.opblock').filter({ hasText: '/api/v1/staff/auth/logout' });
  await logout.locator('.opblock-summary').click();
  await logout.getByRole('button', { name: 'Try it out' }).click();
  const signedOut = page.waitForResponse(response => response.url().endsWith('/auth/logout') && response.request().method() === 'POST');
  await logout.getByRole('button', { name: 'Execute', exact: true }).click();
  expect((await signedOut).status()).toBe(204);
  expect((await page.request.get('https://staff:8443/api/v1/staff/auth/session')).status()).toBe(401);
  expect(external).toEqual([]);
  const raw = await (await page.request.get('https://staff:8443/api/v1/staff/openapi')).json();
  expect(raw.paths['/api/v1/staff/auth/login'].post.parameters[0].required).toBe(true);
  await page.screenshot({ path: `test-results/staff-docs-${test.info().project.name}.png`, fullPage: true });
});
