import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

async function openNavigation(page: Page) {
  const menu = page.getByRole('button', { name: 'Menu', exact: true });
  if (await menu.isVisible()) {
    await menu.click();
    await expect(menu).toHaveAttribute('aria-expanded', 'true');
  }
}
async function backToAccount(page: Page) {
  await page.getByRole('navigation', { name: 'Breadcrumb' }).getByRole('link').nth(1).click();
}
async function closeNavigation(page: Page) {
  const menu = page.getByRole('button', { name: 'Menu', exact: true });
  if (await menu.isVisible() && await menu.getAttribute('aria-expanded') === 'true') {
    await page.keyboard.press('Escape');
    await expect(menu).toBeFocused();
    await expect(menu).toHaveAttribute('aria-expanded', 'false');
  }
}

test('administrator creates an account and staff activate it before recovery and disabling', async ({ page, browser }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const reference = crypto.randomUUID();
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Staff accounts', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await page.getByLabel('Full name', { exact: true }).fill(`Fictional Crew ${reference}`);
  await page.getByLabel('Date of birth').fill('1990-01-01');
  await page.getByLabel('Issuing country').selectOption('MY');
  await page.getByLabel('Document number', { exact: true }).fill(`TEST-${reference}`);
  await page.getByLabel('Expiration date', { exact: true }).fill('2020-01-01');
  await expect(page.getByText('This passport expired on 1 Jan 2020. You can still save this account.')).toBeVisible();
  await expect(page.getByLabel('Temporary password', { exact: true })).toHaveCount(0);
  await expect(page.getByText('The system generates a temporary password when you create the account.')).toBeVisible();
  await page.screenshot({ path: `test-results/staff-create-${test.info().project.name}.png`, fullPage: true });
  const created = page.waitForResponse(response => response.url().endsWith('/accounts') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  const response = await created;
  expect(response.status()).toBe(201);
  const { staffId, temporaryPassword } = await response.json();
  expect(temporaryPassword).toMatch(/^[A-HJKMNP-Z2-9]{5}(-[A-HJKMNP-Z2-9]{5}){3}$/);
  await expect(page.locator('#issued-password')).toHaveText(temporaryPassword);
  await expect(page.locator('#issued-password input, #issued-password textarea')).toHaveCount(0);
  const copy = await page.getByRole('button', { name: 'Copy password', exact: true }).boundingBox();
  const shown = await page.locator('#issued-password').boundingBox();
  expect(copy!.y - (shown!.y + shown!.height)).toBeGreaterThanOrEqual(12);
  await expect(page.getByText('This password is shown one time.', { exact: false })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Copy password', exact: true })).toBeVisible();
  await page.screenshot({ path: `test-results/staff-issued-password-${test.info().project.name}.png`, fullPage: true });
  await expect(page.getByText('Pending activation', { exact: true })).toBeVisible();
  expect(await page.getByRole('button', { name: /archive|delete/i }).count()).toBe(0);
  const createdActivity = page.getByRole('region', { name: 'Sign-in and activity' });
  await expect(createdActivity).toContainText('Can sign in only to change the password');
  await expect(createdActivity).toContainText('Not signed in now');
  await expect(createdActivity).toContainText('Never signed in');
  await expect(createdActivity).toContainText('No status change recorded');
  await expect(createdActivity).toContainText('STAFF-000001');
  await page.getByRole('button', { name: 'Edit identity', exact: true }).click();
  await expect(page.getByText(temporaryPassword)).toHaveCount(0);
  await page.getByRole('button', { name: 'Save identity', exact: true }).click();
  await expect(page.getByText('No identity changes to save.', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'View identity history', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Account created', exact: true })).toHaveCount(1);
  await expect(page.getByRole('heading', { name: 'Identity changed', exact: true })).toHaveCount(0);
  await backToAccount(page);

  await page.getByRole('button', { name: 'Replace temporary password', exact: true }).click();
  const onboarding = page.getByRole('dialog', { name: 'Replace temporary password?', exact: true });
  await expect(onboarding.getByLabel('Temporary password')).toHaveCount(0);
  await expect(onboarding.getByText(/Replace a lost or expired onboarding password/)).toBeVisible();
  await expect(onboarding.getByRole('button', { name: 'Cancel', exact: true })).toBeFocused();
  await page.screenshot({ path: `test-results/dialog-onboarding-${test.info().project.name}.png` });
  await onboarding.getByRole('button', { name: 'Replace temporary password', exact: true }).click();
  const replacement = (await page.locator('#issued-password').innerText()).trim();
  expect(replacement).toMatch(/^[A-HJKMNP-Z2-9]{5}(-[A-HJKMNP-Z2-9]{5}){3}$/);
  expect(replacement).not.toBe(temporaryPassword);
  await expect(page.getByText('Pending activation', { exact: true })).toBeVisible();

  const staffContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const staff = await staffContext.newPage();
    await staff.goto('https://staff:8443');
    await staff.getByLabel('Staff ID', { exact: true }).fill(staffId);
    await staff.getByLabel('Password', { exact: true }).fill(replacement);
    await staff.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(staff.getByRole('heading', { name: 'Change password', exact: true })).toBeVisible();
    expect((await staff.request.get('https://staff:8443/api/v1/staff/accounts')).status()).toBe(403);
    await staff.getByLabel('Temporary password', { exact: true }).fill(replacement);
    await staff.getByLabel('New password', { exact: true }).fill('Fictional permanent phrase 68');
    await staff.getByLabel('Confirm new password', { exact: true }).fill('Fictional permanent phrase 68');
    await staff.getByRole('button', { name: 'Change password', exact: true }).click();
    await expect(staff.getByRole('button', { name: 'Sign in', exact: true })).toBeVisible();
    await staff.getByLabel('Password', { exact: true }).fill('Fictional permanent phrase 68');
    await staff.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(staff.getByText('You are signed in.', { exact: false })).toBeVisible();
    await expect(staff.getByRole('heading', { name: 'Staff portal', exact: true })).toBeVisible();
    await openNavigation(staff);
    await expect(staff.getByRole('button', { name: 'Sign out', exact: true })).toBeVisible();
    await expect(staff.getByRole('link', { name: 'Staff accounts' })).toHaveCount(0);
    await closeNavigation(staff);

    await page.reload();
    await expect(page.getByText('Active', { exact: true })).toBeVisible();
    await page.getByRole('button', { name: 'Edit identity', exact: true }).click();
    await page.getByLabel('Document number', { exact: true }).fill(`NEW-${reference}`);
    const documentType = page.getByLabel('Document type', { exact: true });
    await documentType.focus();
    await page.keyboard.press('End');
    await expect(documentType).toHaveValue('NATIONAL_ID');
    await page.keyboard.press('Home');
    await expect(documentType).toHaveValue('PASSPORT');
    await page.screenshot({ path: `test-results/staff-edit-${test.info().project.name}.png`, fullPage: true });
    await page.getByRole('button', { name: 'Save identity', exact: true }).click();
    await expect(page.getByText('Identity details saved.')).toBeVisible();
    await page.getByRole('button', { name: 'View identity history', exact: true }).click();
    await expect(page.getByRole('heading', { name: 'Identity changed', exact: true })).toBeVisible();
    await expect(page.getByText(`TEST-${reference}`, { exact: true })).toHaveCount(0);
    const show = page.getByRole('button', { name: 'Show document number' });
    while (await show.count() > 0) await show.first().click();
    // The first version and the old value of the second version both show the original number.
    await expect(page.getByText(`TEST-${reference}`, { exact: true })).toHaveCount(2);
    await backToAccount(page);
    await page.getByRole('button', { name: 'Reset password', exact: true }).click();
    const recovery = page.getByRole('dialog', { name: 'Reset password?', exact: true });
    await expect(recovery.getByLabel('Temporary password')).toHaveCount(0);
    await expect(recovery.getByRole('button', { name: 'Cancel', exact: true })).toBeFocused();
    await page.screenshot({ path: `test-results/dialog-recovery-${test.info().project.name}.png` });
    await recovery.getByRole('button', { name: 'Reset password', exact: true }).click();
    const recovered = (await page.locator('#issued-password').innerText()).trim();
    expect(recovered).toMatch(/^[A-HJKMNP-Z2-9]{5}(-[A-HJKMNP-Z2-9]{5}){3}$/);
    await expect(page.getByText('All existing sessions ended.', { exact: false })).toBeVisible();
    expect((await staff.request.get('https://staff:8443/api/v1/staff/auth/session')).status()).toBe(401);

    await page.getByRole('button', { name: 'Disable account', exact: true }).click();
    const disabling = page.getByRole('dialog', { name: 'Disable account?', exact: true });
    await expect(disabling.getByRole('button', { name: 'Cancel', exact: true })).toBeFocused();
    await page.screenshot({ path: `test-results/dialog-disable-${test.info().project.name}.png` });
    await disabling.getByRole('button', { name: 'Disable account', exact: true }).click();
    await expect(disabling.getByLabel('Reason')).toHaveAttribute('aria-invalid', 'true');
    await disabling.getByLabel('Reason').fill('Fictional leave of absence');
    await disabling.getByRole('button', { name: 'Disable account', exact: true }).click();
    await expect(page.getByText('Disabled', { exact: true })).toBeVisible();
    const activity = page.getByRole('region', { name: 'Sign-in and activity' });
    await expect(activity).toContainText('Cannot sign in. The account is disabled.');
    await expect(activity).toContainText('Not signed in now');
    await expect(activity).toContainText('Reason: Fictional leave of absence');
    await expect(page.getByRole('button', { name: /Reset password|Replace temporary password|Issue temporary password/ })).toHaveCount(0);
    await page.getByRole('button', { name: 'Reactivate account', exact: true }).click();
    const reactivation = page.getByRole('dialog', { name: 'Reactivate account?', exact: true });
    await expect(reactivation.locator('#account-action-description')).not.toContainText(';');
    await expect(reactivation.getByText(/Reset and reactivate together/)).toHaveCount(0);
    await expect(reactivation.getByText('No venue roles.', { exact: true })).toBeVisible();
    await expect(reactivation.getByText('No administrative permissions')).toBeVisible();
    await reactivation.getByRole('button', { name: 'Reactivate account', exact: true }).click();
    await expect(reactivation.getByRole('alert')).toContainText('Access review');
    await reactivation.getByLabel('I reviewed this account\'s access.').check();
    await expect(reactivation.getByRole('alert')).toHaveCount(0);
    await expect(reactivation.getByLabel('Temporary password', { exact: true })).toHaveCount(0);
    await expect(reactivation.getByLabel('Also issue a new temporary password')).toHaveCount(0);
    await page.screenshot({ path: `test-results/dialog-reactivate-${test.info().project.name}.png` });
    await reactivation.getByRole('button', { name: 'Reactivate account', exact: true }).click();
    await expect(page.getByText('Account reactivated. The staff member must sign in again.', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Reset password', exact: true })).toBeVisible();
    await staff.reload();
    await staff.getByLabel('Staff ID', { exact: true }).fill(staffId);
    await staff.getByLabel('Password', { exact: true }).fill(recovered);
    await staff.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(staff.getByRole('heading', { name: 'Change password', exact: true })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await page.screenshot({ path: `test-results/staff-account-${test.info().project.name}.png`, fullPage: true });
  } finally {
    await staffContext.close();
  }
});

test('task heading, linked errors, readable access, and browser navigation stay consistent', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Staff accounts');
  await expect(page.getByRole('heading', { name: 'Signed in', exact: true })).toHaveCount(0);
  await expect(page.getByRole('banner').getByText('Fictional Administrator', { exact: true })).toBeVisible();
  await expect(page.getByRole('banner').locator('.user-id')).toHaveText('Role: Administrator. Staff ID: STAFF-000001');
  await expect(page.getByRole('banner').locator('.user-area')).toHaveAttribute('title', 'Staff ID: STAFF-000001');
  await openNavigation(page);
  const sidebar = page.getByRole('complementary', { name: 'Staff portal' });
  await expect(sidebar.getByRole('button', { name: 'Sign out' })).toBeVisible();
  await expect(sidebar.getByRole('link', { name: 'Staff accounts' })).toHaveAttribute('aria-current', 'page');
  await closeNavigation(page);
  await expect(page.getByRole('link', { name: 'STAFF-000001', exact: true })).toBeVisible();
  await page.screenshot({ path: `test-results/staff-list-${test.info().project.name}.png`, fullPage: true });
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await page.getByLabel('Full name', { exact: true }).waitFor();
  await expect(page).toHaveURL(/#\/accounts\/new$/);
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Check the highlighted fields.');
  await page.getByRole('link', { name: /^Full name:/ }).click();
  await expect(page.getByLabel('Full name', { exact: true })).toBeFocused();
  await expect(page.getByLabel('Full name', { exact: true })).toHaveAttribute('aria-invalid', 'true');
  await expect(page).toHaveURL(/#\/accounts\/new$/);
  await page.screenshot({ path: `test-results/staff-errors-${test.info().project.name}.png`, fullPage: true });
  await page.getByLabel('Full name', { exact: true }).fill('Fictional draft retained in memory');
  await page.goBack();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Staff accounts');
  await page.goForward();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Create staff account');
  await expect(page.getByLabel('Full name', { exact: true })).toHaveValue('Fictional draft retained in memory');
  await page.getByRole('navigation', { name: 'Breadcrumb' }).getByRole('link', { name: 'Staff accounts' }).click();
  await page.getByRole('link', { name: 'STAFF-000001', exact: true }).click();
  await expect(page.getByRole('list', { name: 'Administrative permissions' }).getByRole('listitem')).toHaveText(
    ['View audit records', 'Manage restaurants', 'Manage staff accounts', 'Manage venue assignments', 'Manage roles']);
  await expect(page.getByRole('heading', { name: 'Administrative permissions', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Venue access', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Account controls', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Refresh account' })).toHaveCount(0);
  await expect(page.getByText('You cannot disable or reset your own account.')).toBeVisible();
  await expect(page.getByRole('button', { name: /Disable account|Reset password|Replace temporary password/ })).toHaveCount(0);
  await expect(page.getByText('Malaysia', { exact: true })).toBeVisible();
  await page.screenshot({ path: `test-results/staff-admin-${test.info().project.name}.png`, fullPage: true });
  await page.getByRole('button', { name: 'View identity history', exact: true }).click();
  await expect(page.getByText(/Protected identity versions for|Previous versions cannot be changed|Recorded by/)).toHaveCount(0);
  await expect(page.locator('.history-meta dt')).toHaveText(['Version', 'Changed by', 'Recorded at']);
  await expect(page.locator('.history-meta dd').nth(1)).toHaveText('STAFF-000001');
  await expect(page.locator('.history-meta time')).toHaveAttribute('datetime', /^\d{4}-\d{2}-\d{2}T/);
  await page.screenshot({ path: `test-results/staff-history-${test.info().project.name}.png`, fullPage: true });
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Identity history: Fictional Administrator');
  await expect(page.getByText('Passport', { exact: true })).toBeVisible();
  await expect(page.getByText('Malaysia', { exact: true })).toBeVisible();
  await page.goBack();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Fictional Administrator');
  await page.goForward();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Identity history: Fictional Administrator');
  await page.reload();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Identity history: Fictional Administrator');
  await expect(page.getByText('Passport', { exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test('account dialogs contain focus, errors, and pending actions and clean up on dismissal', async ({ page }) => {
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await page.getByRole('link', { name: 'STAFF-000002', exact: true }).click();
  const disableTrigger = page.getByRole('button', { name: 'Disable account', exact: true });
  await disableTrigger.click();
  const disable = page.getByRole('dialog', { name: 'Disable account?', exact: true });
  await expect(disable.getByText('Fictional Staff', { exact: true })).toBeVisible();
  await expect(disable.getByRole('button', { name: 'Cancel' })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(disable.getByRole('button', { name: 'Disable account', exact: true })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(disable.getByLabel('Reason')).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(disable.getByRole('button', { name: 'Disable account', exact: true })).toBeFocused();
  await page.getByRole('button', { name: 'Edit identity' }).evaluate(element => (element as HTMLButtonElement).focus());
  await expect(disable.getByRole('button', { name: 'Disable account', exact: true })).toBeFocused();
  await page.keyboard.press('Escape');
  await expect(disable).toHaveCount(0);
  await expect(disableTrigger).toBeFocused();

  const recoveryTrigger = page.getByRole('button', { name: 'Reset password', exact: true });
  await recoveryTrigger.click();
  const recovery = page.getByRole('dialog', { name: 'Reset password?', exact: true });
  await expect(recovery.getByLabel('Temporary password')).toHaveCount(0);
  await expect(recovery.getByRole('button', { name: 'Cancel' })).toBeFocused();
  await recovery.getByRole('button', { name: 'Cancel', exact: true }).click();
  await expect(page.getByRole('alert')).toHaveCount(0);
  await expect(recoveryTrigger).toBeFocused();
  await recoveryTrigger.click();

  let release: () => void = () => {};
  const held = new Promise<void>(resolve => { release = resolve; });
  let submissions = 0;
  await page.route('**/api/v1/staff/accounts/STAFF-000002/recovery', async route => {
    submissions++;
    await held;
    await route.fulfill({ status: 503, json: { code: 'SERVICE_UNAVAILABLE', message: 'The service is unavailable. Try again later.' } });
  });
  try {
    await recovery.getByRole('button', { name: 'Reset password', exact: true }).click();
    await expect(recovery.getByRole('button', { name: 'Resetting password…', exact: true })).toBeDisabled();
    await expect(recovery.getByRole('button', { name: 'Cancel', exact: true })).toBeDisabled();
    await expect.poll(() => submissions).toBe(1);
    await page.keyboard.press('Escape');
    await expect(recovery).toBeVisible();
    release();
    await expect(recovery.getByRole('alert')).toContainText('The service is unavailable.');
    await expect(recovery.getByRole('alert')).toBeFocused();
    await recovery.getByRole('button', { name: 'Cancel', exact: true }).click();
    await expect(recoveryTrigger).toBeFocused();
    await expect(page.getByRole('alert')).toHaveCount(0);
    await recoveryTrigger.click();
    await page.keyboard.press('Escape');
    await expect(recovery).toHaveCount(0);
  } finally {
    release();
  }
});

test('staff navigation opens as a keyboard-contained drawer on narrow screens', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Staff accounts');
  const menu = page.getByRole('button', { name: 'Menu', exact: true });
  const sidebar = page.getByRole('complementary', { name: 'Staff portal' });
  await expect(sidebar.getByRole('link', { name: 'Staff accounts' })).toBeHidden();
  await menu.click();
  const link = sidebar.getByRole('link', { name: 'Staff accounts' });
  const roles = sidebar.getByRole('link', { name: 'Roles', exact: true });
  const signOut = sidebar.getByRole('button', { name: 'Sign out', exact: true });
  const close = sidebar.getByRole('button', { name: 'Close menu' });
  await expect(close).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(link).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(roles).toBeFocused();
  await page.keyboard.press('Tab');
  // R-01: the administrator manages restaurants, so the Dining group follows Administration.
  await expect(sidebar.getByRole('navigation', { name: 'Dining' }).getByRole('link', { name: 'Restaurants', exact: true })).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(signOut).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(close).toBeFocused();
  await page.keyboard.press('Shift+Tab');
  await expect(signOut).toBeFocused();
  await page.screenshot({ path: `test-results/staff-drawer-${test.info().project.name}.png` });
  await page.keyboard.press('Escape');
  await expect(menu).toBeFocused();
  await expect(menu).toHaveAttribute('aria-expanded', 'false');
  await expect(link).toBeHidden();
  await menu.click();
  await close.click();
  await expect(menu).toBeFocused();
  await expect(menu).toHaveAttribute('aria-expanded', 'false');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await expect(page.getByRole('link', { name: 'STAFF-000001', exact: true })).toBeVisible();
  await page.screenshot({ path: `test-results/staff-list-cards-${test.info().project.name}.png`, fullPage: true });
  await page.setViewportSize({ width: 1280, height: 800 });
  await expect(menu).toBeHidden();
  await expect(link).toBeVisible();
});

test('administrator finds accounts by name or Staff ID and sees attention reasons', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const reference = crypto.randomUUID();
  const word = reference.slice(0, 8);
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Staff accounts', exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await page.getByLabel('Full name', { exact: true }).fill(`Fictional Finder ${word}`);
  await page.getByLabel('Date of birth').fill('1990-01-01');
  await page.getByLabel('Issuing country').selectOption('MY');
  await page.getByLabel('Document number', { exact: true }).fill(`FIND-${reference}`);
  await page.getByLabel('Expiration date', { exact: true }).fill('2020-01-01');
  const created = page.waitForResponse(response => response.url().endsWith('/accounts') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  const { staffId } = await (await created).json();
  await page.getByRole('navigation', { name: 'Breadcrumb' }).getByRole('link', { name: 'Staff accounts' }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Staff accounts');

  // The search text travels in the request body, not the address. Matching ignores letter case.
  const search = page.getByLabel('Search by name or Staff ID');
  await search.fill(word.toUpperCase());
  const sent = page.waitForRequest(request => request.url().endsWith('/accounts/search') && request.method() === 'POST');
  await page.getByRole('button', { name: 'Search', exact: true }).click();
  const request = await sent;
  expect(request.url()).not.toContain(word);
  expect(request.postDataJSON()).toEqual({ q: word.toUpperCase() });
  await expect(page.getByRole('link', { name: staffId, exact: true })).toBeVisible();
  await expect(page.getByText('Showing 1 account.')).toBeVisible();
  const row = page.getByRole('row').filter({ has: page.getByRole('link', { name: staffId, exact: true }) });
  await expect(row).toContainText('Never signed in');
  if ((page.viewportSize()?.width ?? 1280) < 640) {
    // Cards have no hover, so the reasons show as text lines.
    await expect(row.getByRole('listitem').filter({ hasText: 'Document expired' })).toBeVisible();
    await expect(row.getByRole('img')).toHaveCount(0);
  } else {
    // The alert icon names the reasons, and the tooltip shows on hover and on keyboard focus.
    const icon = row.getByRole('img', { name: 'Needs attention: Document expired' });
    await expect(icon).toBeVisible();
    await expect(icon.getByText('Document expired', { exact: true })).toBeHidden();
    await icon.hover();
    await expect(icon.getByText('Document expired', { exact: true })).toBeVisible();
    await page.mouse.move(0, 0);
    await expect(icon.getByText('Document expired', { exact: true })).toBeHidden();
    await icon.focus();
    await expect(icon.getByText('Document expired', { exact: true })).toBeVisible();
    // The Status heading and its chips share the same left edge.
    const header = await page.getByRole('columnheader', { name: 'Status', exact: true }).boundingBox();
    const chip = await row.getByText('Pending activation', { exact: true }).boundingBox();
    expect(Math.abs((chip?.x ?? 0) - ((header?.x ?? 0) + 12))).toBeLessThan(2);
  }
  await expect(page).not.toHaveURL(new RegExp(word));
  await page.screenshot({ path: `test-results/staff-search-${test.info().project.name}.png`, fullPage: true });

  // A Staff ID search, a status that does not match, and a status that does.
  // The page ignores Search while a search runs, so wait for each search to finish before the next one.
  const searchAndWait = async () => {
    const answered = page.waitForResponse(response => response.url().endsWith('/accounts/search') && response.request().method() === 'POST');
    await page.getByRole('button', { name: 'Search', exact: true }).click();
    await answered;
    await expect(page.locator('section.account-workspace')).toHaveAttribute('aria-busy', 'false');
  };
  await search.fill(staffId.toLowerCase());
  await searchAndWait();
  await expect(page.getByText('Showing 1 account.')).toBeVisible();
  await page.getByLabel('Status').selectOption('DISABLED');
  await searchAndWait();
  await expect(page.getByText('No staff accounts match.')).toBeVisible();
  await expect(page.getByRole('link', { name: staffId, exact: true })).toHaveCount(0);
  await page.getByLabel('Status').selectOption('PENDING_ACTIVATION');
  await searchAndWait();
  await expect(page.getByRole('link', { name: staffId, exact: true })).toBeVisible();

  // Filters stay when the administrator opens an account and comes back.
  await page.getByRole('link', { name: staffId, exact: true }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(`Fictional Finder ${word}`);
  await page.goBack();
  await expect(page.getByLabel('Search by name or Staff ID')).toHaveValue(staffId.toLowerCase());
  await expect(page.getByLabel('Status')).toHaveValue('PENDING_ACTIVATION');
  await expect(page.getByRole('link', { name: staffId, exact: true })).toBeVisible();

  // A slow search keeps the table where it is: the message appears in the toolbar and nothing moves.
  const searchRoute = '**/api/v1/staff/accounts/search';
  await page.route(searchRoute, async route => { await new Promise(done => setTimeout(done, 800)); await route.continue(); });
  const tableBefore = await page.getByRole('table').boundingBox();
  await page.getByRole('button', { name: 'Search', exact: true }).click();
  await expect(page.locator('.result-caption')).toHaveText('Searching…');
  await expect(page.getByText('Loading staff records…')).toHaveCount(0);
  expect((await page.getByRole('table').boundingBox())?.y).toBe(tableBefore?.y);
  await expect(page.locator('.result-caption')).toHaveText(/^Showing 1 account/);
  await page.unroute(searchRoute);

  // Clear returns to the full list, and long text is rejected without a request.
  await page.getByRole('button', { name: 'Clear', exact: true }).click();
  await expect(page.getByLabel('Search by name or Staff ID')).toHaveValue('');
  await expect(page.getByRole('button', { name: 'Clear', exact: true })).toHaveCount(0);
  await expect(page.getByLabel('Search by name or Staff ID')).toBeFocused();
  await expect(page.getByText('Search cleared. Showing all accounts.')).toBeVisible();
  await search.fill('x'.repeat(101));
  await page.getByRole('button', { name: 'Search', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Enter 100 characters or fewer');
  await expect(search).toHaveAttribute('aria-invalid', 'true');
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  // A refresh while signed in never draws the sign-in form or its frame, even for a moment.
  await page.addInitScript(() => {
    new MutationObserver(() => {
      if (document.getElementById('staff-id') || document.querySelector('.auth-frame')) (window as unknown as { sawSignIn?: boolean }).sawSignIn = true;
    }).observe(document, { childList: true, subtree: true });
  });
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Staff accounts', exact: true })).toBeVisible();
  expect(await page.evaluate(() => (window as unknown as { sawSignIn?: boolean }).sawSignIn)).toBeFalsy();
});

test('administrator manages a shared role and venue access, and the staff member sees the role at once', async ({ page, browser }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const reference = crypto.randomUUID();
  const project = test.info().project.name;
  const roleName = `Fictional host ${reference.slice(0, 8)}`;
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();

  // A new staff member, so that parallel tests that use STAFF-000001 see no change.
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  const staffName = `Fictional Venue Crew ${reference}`;
  await page.getByLabel('Full name', { exact: true }).fill(staffName);
  await page.getByLabel('Date of birth').fill('1991-02-03');
  await page.getByLabel('Issuing country').selectOption('MY');
  await page.getByLabel('Document number', { exact: true }).fill(`VENUE-${reference}`);
  await page.getByLabel('Expiration date', { exact: true }).fill('2035-01-01');
  const created = page.waitForResponse(response => response.url().endsWith('/accounts') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  const { staffId, temporaryPassword } = await (await created).json();
  const accountUrl = `https://staff:8443/#/accounts/${staffId}`;
  await expect(page.getByRole('region', { name: 'Venue access', exact: true })).toContainText('No venue roles.');
  // Decision 12: no roles were chosen, so the page asks for venue access next.
  await expect(page.getByRole('region', { name: 'Next: set venue access' })).toContainText('This staff member has no venue roles yet.');

  const staffContext = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const staff = await staffContext.newPage();
    await staff.goto('https://staff:8443');
    await staff.getByLabel('Staff ID', { exact: true }).fill(staffId);
    await staff.getByLabel('Password', { exact: true }).fill(temporaryPassword);
    await staff.getByRole('button', { name: 'Sign in', exact: true }).click();
    await staff.getByLabel('Temporary password', { exact: true }).fill(temporaryPassword);
    await staff.getByLabel('New password', { exact: true }).fill('Fictional venue phrase 2468');
    await staff.getByLabel('Confirm new password', { exact: true }).fill('Fictional venue phrase 2468');
    await staff.getByRole('button', { name: 'Change password', exact: true }).click();
    await staff.getByLabel('Password', { exact: true }).fill('Fictional venue phrase 2468');
    await staff.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(staff.getByRole('banner')).toContainText('No venue role');
    expect((await staff.request.get('https://staff:8443/api/v1/staff/roles')).status()).toBe(403);

    // Create a restaurant role.
    await openNavigation(page);
    await page.getByRole('complementary', { name: 'Staff portal' }).getByRole('link', { name: 'Roles', exact: true }).click();
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('Roles');
    await page.getByRole('button', { name: 'Create role', exact: true }).click();
    await page.getByRole('button', { name: 'Create role', exact: true }).click();
    await expect(page.getByLabel('Role name')).toHaveAttribute('aria-invalid', 'true');
    await page.getByLabel('Role name').fill(roleName);
    await page.getByLabel(/^Reservation access/).check();
    await page.getByRole('button', { name: 'Create role', exact: true }).click();
    await expect(page.getByText(`Role "${roleName}" created.`)).toBeVisible();
    const row = page.getByRole('region', { name: 'Restaurant roles' }).getByRole('row', { name: new RegExp(roleName) });
    await expect(row).toContainText('Not assigned');
    await page.screenshot({ path: `test-results/staff-roles-${project}.png`, fullPage: true });

    // Assign the role at one restaurant.
    await page.goto(accountUrl);
    const access = page.getByRole('region', { name: 'Venue access', exact: true });
    await access.getByRole('button', { name: 'Edit venue access', exact: true }).click();
    const editor = page.getByRole('dialog', { name: 'Edit venue access', exact: true });
    await expect(editor.getByRole('button', { name: 'Review changes', exact: true })).toBeDisabled();
    await editor.getByLabel('Fictional Coral Dining', { exact: true }).selectOption({ label: roleName });
    await expect(editor.getByText('Changed from', { exact: false })).toBeVisible();
    await expect(editor.getByText('1 change', { exact: true })).toBeVisible();
    await editor.getByRole('button', { name: 'Review changes', exact: true }).click();
    const accessReview = page.getByRole('dialog', { name: 'Review venue access', exact: true });
    await expect(accessReview.getByRole('region', { name: 'Added' })).toContainText('Fictional Coral Dining');
    await page.screenshot({ path: `test-results/staff-venue-review-${project}.png` });
    await accessReview.getByRole('button', { name: 'Save changes', exact: true }).click();
    await expect(page.getByText('Venue access saved: 1 added.', { exact: true })).toBeVisible();
    await expect(access.getByRole('row', { name: /Fictional Coral Dining/ })).toContainText(roleName);
    await page.screenshot({ path: `test-results/staff-venue-access-${project}.png`, fullPage: true });
    // The account revision changed. An identity save right after the assignment still succeeds.
    await page.getByRole('button', { name: 'Edit identity', exact: true }).click();
    await page.getByRole('button', { name: 'Save identity', exact: true }).click();
    await expect(page.getByText('No identity changes to save.', { exact: true })).toBeVisible();
    await staff.reload();
    await expect(staff.getByRole('banner')).toContainText(roleName);

    // Change the shared role after the review.
    await page.goto('https://staff:8443/#/roles');
    await page.getByRole('link', { name: roleName, exact: true }).click();
    await expect(page.getByText('You cannot delete this role.', { exact: false })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Delete role', exact: true })).toBeDisabled();
    await page.getByLabel(/^Attendance scans/).check();
    await page.getByRole('button', { name: 'Review change', exact: true }).click();
    const review = page.getByRole('dialog', { name: 'Review role change', exact: true });
    await expect(review.locator('.diff-add')).toHaveText(['+Attendance scans']);
    await expect(review.getByText('1 staff at 1 venue affected', { exact: true })).toBeVisible();
    await expect(review.getByRole('row', { name: new RegExp(staffName) })).toContainText('Fictional Coral Dining');
    await page.screenshot({ path: `test-results/staff-role-review-${project}.png` });
    await review.getByRole('button', { name: 'Confirm change', exact: true }).click();
    await expect(page.getByText(`Role "${roleName}" changed. The change applies now.`)).toBeVisible();

    // Remove the assignment, then delete the unused role.
    await page.goto(accountUrl);
    await access.getByRole('button', { name: 'Edit venue access', exact: true }).click();
    await editor.getByLabel('Fictional Coral Dining', { exact: true }).selectOption({ label: 'No role' });
    await editor.getByRole('button', { name: 'Review changes', exact: true }).click();
    await expect(accessReview.getByRole('region', { name: 'Removed' })).toContainText(roleName);
    await accessReview.getByRole('button', { name: 'Save changes', exact: true }).click();
    await expect(page.getByText('Venue access saved: 1 removed.', { exact: true })).toBeVisible();
    await expect(access).toContainText('No venue roles.');
    await page.goto('https://staff:8443/#/roles');
    await page.getByRole('link', { name: roleName, exact: true }).click();
    await page.getByRole('button', { name: 'Delete role', exact: true }).click();
    await page.getByRole('dialog', { name: 'Delete role?', exact: true }).getByRole('button', { name: 'Delete role', exact: true }).click();
    await expect(page.getByText(`Role "${roleName}" deleted.`)).toBeVisible();
    await expect(page.getByRole('link', { name: roleName, exact: true })).toHaveCount(0);
    await staff.reload();
    await expect(staff.getByRole('banner')).toContainText('No venue role');
  } finally {
    await staffContext.close();
  }
});

test('administrator sets venue access while creating an account (Decision 12)', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const reference = crypto.randomUUID();
  const project = test.info().project.name;
  const roleName = `Fictional greeter ${reference.slice(0, 8)}`;
  await page.goto('https://staff:8443');
  await page.getByLabel('Staff ID', { exact: true }).fill('STAFF-000001');
  await page.getByLabel('Password', { exact: true }).fill('Disposable-Staff-Test-Only');
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Staff accounts');

  await page.goto('https://staff:8443/#/roles/new');
  await page.getByLabel('Role name').fill(roleName);
  await page.getByLabel(/^Reservation access/).check();
  await page.getByRole('button', { name: 'Create role', exact: true }).click();
  await expect(page.getByText(`Role "${roleName}" created.`)).toBeVisible();

  await page.goto('https://staff:8443/#/accounts/new');
  await page.getByLabel('Full name', { exact: true }).fill(`Fictional Created Crew ${reference}`);
  await page.getByLabel('Date of birth').fill('1992-03-04');
  await page.getByLabel('Issuing country').selectOption('MY');
  await page.getByLabel('Document number', { exact: true }).fill(`CREATE-${reference}`);
  await page.getByLabel('Expiration date', { exact: true }).fill('2035-01-01');
  const toggle = page.getByRole('button', { name: /Venue access \(optional\)/ });
  await expect(toggle).toHaveAttribute('aria-expanded', 'false');
  await expect(toggle).toContainText('No roles selected');
  await toggle.click();
  await page.getByLabel('Fictional Coral Dining', { exact: true }).selectOption({ label: roleName });
  await expect(toggle).toContainText('1 venue selected');
  await page.screenshot({ path: `test-results/staff-create-venue-access-${project}.png`, fullPage: true });
  const created = page.waitForResponse(response => response.url().endsWith('/accounts') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  const { staffId } = await (await created).json();
  await expect(page.getByText(`Account ${staffId} created. Venue access set at 1 venue.`, { exact: true })).toBeVisible();
  await expect(page.getByRole('region', { name: 'Next: set venue access' })).toHaveCount(0);
  const access = page.getByRole('region', { name: 'Venue access', exact: true });
  await expect(access.getByRole('row', { name: /Fictional Coral Dining/ })).toContainText(roleName);
  await page.screenshot({ path: `test-results/staff-created-with-access-${project}.png`, fullPage: true });

  // Remove the assignment and the role, so that other tests see no change.
  await access.getByRole('button', { name: 'Edit venue access', exact: true }).click();
  const editor = page.getByRole('dialog', { name: 'Edit venue access', exact: true });
  await editor.getByLabel('Fictional Coral Dining', { exact: true }).selectOption({ label: 'No role' });
  await editor.getByRole('button', { name: 'Review changes', exact: true }).click();
  await page.getByRole('dialog', { name: 'Review venue access', exact: true }).getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect(page.getByText('Venue access saved: 1 removed.', { exact: true })).toBeVisible();
  await page.goto('https://staff:8443/#/roles');
  await page.getByRole('link', { name: roleName, exact: true }).click();
  await page.getByRole('button', { name: 'Delete role', exact: true }).click();
  await page.getByRole('dialog', { name: 'Delete role?', exact: true }).getByRole('button', { name: 'Delete role', exact: true }).click();
  await expect(page.getByText(`Role "${roleName}" deleted.`)).toBeVisible();
});
