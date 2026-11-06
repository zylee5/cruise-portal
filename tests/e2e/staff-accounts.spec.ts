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
  await page.getByRole('button', { name: 'Edit identity', exact: true }).click();
  await expect(page.getByText(temporaryPassword)).toHaveCount(0);
  await page.getByRole('button', { name: 'Save identity', exact: true }).click();
  await expect(page.getByText('No identity changes to save.', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: 'View identity history', exact: true }).click();
  await expect(page.getByRole('heading', { name: /^Version \d+$/ })).toHaveCount(1);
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
    await expect(page.getByRole('heading', { name: 'Version 2', exact: true })).toBeVisible();
    await expect(page.getByText(`TEST-${reference}`, { exact: true })).toHaveCount(0);
    const show = page.getByRole('button', { name: 'Show document number' });
    while (await show.count() > 0) await show.first().click();
    await expect(page.getByText(`TEST-${reference}`, { exact: true })).toBeVisible();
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
    await expect(page.getByText('Disabled', { exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: /Reset password|Replace temporary password|Issue temporary password/ })).toHaveCount(0);
    await page.getByRole('button', { name: 'Reactivate account', exact: true }).click();
    const reactivation = page.getByRole('dialog', { name: 'Reactivate account?', exact: true });
    await expect(reactivation.locator('#account-action-description')).not.toContainText(';');
    await expect(reactivation.getByText(/Reset and reactivate together/)).toHaveCount(0);
    await expect(reactivation.getByText('No venue assignments configured.')).toBeVisible();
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
  await expect(page.getByRole('banner').getByText('STAFF-000001')).toBeVisible();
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
  await expect(page.getByRole('list', { name: 'Administrative permissions' }).getByRole('listitem')).toHaveText(['View audit records', 'Manage staff accounts']);
  await expect(page.getByRole('heading', { name: 'Current access', exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Account controls', exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Refresh account' })).toHaveCount(0);
  await expect(page.getByText('You cannot disable or reset your own account.')).toBeVisible();
  await expect(page.getByRole('button', { name: /Disable account|Reset password|Replace temporary password/ })).toHaveCount(0);
  await expect(page.getByText('Malaysia', { exact: true })).toBeVisible();
  await page.screenshot({ path: `test-results/staff-admin-${test.info().project.name}.png`, fullPage: true });
  await page.getByRole('button', { name: 'View identity history', exact: true }).click();
  await expect(page.getByText(/Protected identity versions for|Previous versions cannot be changed|Recorded by/)).toHaveCount(0);
  await expect(page.locator('.history-meta dt')).toHaveText(['Changed by', 'Recorded at']);
  await expect(page.locator('.history-meta dd').first()).toHaveText('STAFF-000001');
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
  await expect(disable.getByRole('button', { name: 'Cancel' })).toBeFocused();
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
  const signOut = sidebar.getByRole('button', { name: 'Sign out', exact: true });
  const close = sidebar.getByRole('button', { name: 'Close menu' });
  await expect(close).toBeFocused();
  await page.keyboard.press('Tab');
  await expect(link).toBeFocused();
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
