import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

// R-01. The disposable verification stack loads the staff fixtures, the F-04 voyages, and the R-01 dining sessions.
const origin = 'https://staff:8443';

async function signIn(page: Page, staffId: string, password: string) {
  await page.goto(origin);
  await page.getByLabel('Staff ID', { exact: true }).fill(staffId);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
}
async function openRestaurants(page: Page) {
  // Wait for the signed-in navigation. On narrow screens it is in the closed drawer, so include hidden elements.
  await expect(page.getByRole('navigation', { name: 'Dining', includeHidden: true })
    .getByRole('link', { name: 'Restaurants', exact: true, includeHidden: true })).toBeAttached();
  const menu = page.getByRole('button', { name: 'Menu', exact: true });
  if (await menu.isVisible()) await menu.click();
  await page.getByRole('navigation', { name: 'Dining' }).getByRole('link', { name: 'Restaurants', exact: true }).click();
}
const noHorizontalScroll = (page: Page) => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth);

test('a session manager adds, changes, and deletes a session at their restaurant', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  // Each viewport project uses its own half hour, so parallel projects do not overlap.
  const slot = { desktop: ['15:00', '15:30'], phone: ['15:30', '16:00'], 'review-width': ['16:00', '16:30'] }[test.info().project.name] ?? ['16:30', '17:00'];

  await signIn(page, 'STAFF-000002', 'Disposable-Ordinary-Test-Only');
  await openRestaurants(page);
  await expect(page.getByRole('heading', { level: 1, name: 'Your restaurants' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Fictional Harbor Grill' })).toHaveCount(0);
  await page.getByRole('link', { name: 'Fictional Coral Dining', exact: true }).click();

  await expect(page.getByRole('heading', { level: 1, name: 'Fictional Coral Dining' })).toBeVisible();
  await expect(page.getByText('Complimentary', { exact: true })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Edit restaurant' })).toHaveCount(0);
  await expect(page.getByLabel('Voyage')).toContainText('Fictional November voyage (active)');
  const tabs = page.getByRole('tablist', { name: 'Session dates' }).getByRole('tab');
  await expect(tabs).toHaveCount(5);
  await expect(page.getByRole('tab', { selected: true })).toContainText('Today');
  const table = page.getByRole('tabpanel');
  await expect(table.getByRole('row')).toHaveCount(4);
  await expect(table).toContainText('Breakfast');
  await expect(table).toContainText('18:00–20:00');
  expect(await noHorizontalScroll(page)).toBeTruthy();
  await page.screenshot({ path: `test-results/dining-sessions-${test.info().project.name}.png`, fullPage: true });

  // Select the last voyage date. Add session starts with that date.
  await tabs.last().click();
  await expect(page.getByRole('button', { name: 'Go to today' })).toBeVisible();
  const lastDay = (await tabs.last().locator('.tab-date').innerText()).trim();
  await page.getByRole('button', { name: 'Add session', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Add session' })).toBeVisible();
  await expect(page.getByLabel('Date', { exact: true })).toContainText(lastDay);
  await expect(page.getByText('Uses the restaurant defaults.')).toBeVisible();
  await expect(page.getByText('Ship time UTC+08:00 (Asia/Kuala_Lumpur)')).toBeVisible();

  // An overlap with the fixture dinner is rejected, and the message names the other session.
  await page.getByLabel('Start', { exact: true }).selectOption('18:30');
  await page.getByLabel('End', { exact: true }).selectOption('19:00');
  await page.getByLabel('Dinner', { exact: true }).check();
  await page.getByRole('button', { name: 'Add session', exact: true }).click();
  const alert = page.getByRole('alert');
  await expect(alert).toContainText('Nothing was saved. This session overlaps another session at Fictional Coral Dining:');
  await expect(alert).toContainText('Dinner');
  await expect(alert).toContainText('18:00–20:00');
  await page.screenshot({ path: `test-results/dining-overlap-${test.info().project.name}.png`, fullPage: true });

  await page.getByLabel('Start', { exact: true }).selectOption(slot[0]);
  await page.getByLabel('End', { exact: true }).selectOption(slot[1]);
  await page.getByLabel('Lunch', { exact: true }).check();
  await page.getByLabel('Set different seats or admission').check();
  await page.getByLabel('Seats', { exact: true }).fill('40');
  await expect(page.getByText('Default: 250')).toBeVisible();
  const created = page.waitForResponse(response => response.url().endsWith('/sessions') && response.request().method() === 'POST');
  await page.getByRole('button', { name: 'Add session', exact: true }).click();
  expect((await created).status()).toBe(201);
  await expect(page.getByRole('status').filter({ hasText: 'Session added: Lunch' })).toBeVisible();
  await expect(page.getByRole('tab', { selected: true })).toContainText(lastDay);
  const row = page.getByRole('row', { name: new RegExp(`Lunch, ${slot[0]}–${slot[1]}`) });
  await expect(row).toContainText('40');
  await expect(row).toContainText('Scheduled');

  // Custom booking times show on the session row.
  // R-07 adds a Reservations link to each row. Select the edit link by its name.
  await row.getByRole('link', { name: /^(Breakfast|Lunch|Dinner), /u }).click();
  await expect(page.getByRole('heading', { level: 1, name: new RegExp(`^Edit lunch, .*${slot[0]}$`) })).toBeVisible();
  await expect(page.getByLabel('Set different seats or admission')).toBeChecked();
  await page.getByLabel('Set different booking times').check();
  await page.locator('#s-close-time').selectOption('14:00');
  await expect(page.getByText(/^Default: .*, \d{2}:\d{2}$/)).toBeVisible();
  await page.screenshot({ path: `test-results/dining-session-edit-${test.info().project.name}.png`, fullPage: true });
  await page.getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Session saved: Lunch' })).toBeVisible();
  await expect(row).toContainText('Custom booking times:');
  await expect(row).toContainText('closes 14:00');

  // R-07 adds a Reservations link to each row. Select the edit link by its name.
  await row.getByRole('link', { name: /^(Breakfast|Lunch|Dinner), /u }).click();
  await page.getByRole('button', { name: 'Delete session', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Delete this session?' });
  await expect(dialog).toContainText('You cannot undo this.');
  await expect(dialog.getByRole('button', { name: 'Cancel', exact: true })).toBeFocused();
  await dialog.getByRole('button', { name: 'Delete session', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Session deleted: Lunch' })).toBeVisible();
  await expect(row).toHaveCount(0);

  // Amendment 4: the completed voyage is read-only. Its sessions show as ended and do not open.
  await page.getByLabel('Voyage').selectOption({ label: 'Fictional October voyage (completed)' });
  await expect(page.getByText('This voyage is completed. Its sessions are read-only.')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Add session' })).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'Go to today' })).toHaveCount(0);
  const completedRows = page.getByRole('tabpanel').getByRole('row');
  await expect(completedRows).toHaveCount(4);
  await expect(page.getByRole('tabpanel').getByText('Ended', { exact: true })).toHaveCount(3);
  await expect(page.getByRole('tabpanel').getByRole('link')).toHaveCount(0);
  await page.screenshot({ path: `test-results/dining-completed-${test.info().project.name}.png`, fullPage: true });
  expect(errors).toEqual([]);
});

test('an administrator adds a restaurant, cannot see its sessions without a role, and cannot reuse a name', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const name = `Fictional Test Grill ${crypto.randomUUID().slice(0, 8)}`;
  await signIn(page, 'STAFF-000001', 'Disposable-Staff-Test-Only');
  await expect(page.getByRole('heading', { level: 1, name: 'Staff accounts' })).toBeVisible();
  await openRestaurants(page);
  await expect(page.getByRole('heading', { level: 1, name: 'Restaurants' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Fictional Harbor Grill', exact: true })).toBeVisible();
  await page.screenshot({ path: `test-results/dining-restaurants-${test.info().project.name}.png`, fullPage: true });

  await page.getByRole('button', { name: 'Add restaurant', exact: true }).click();
  await expect(page.getByLabel('Paid')).toBeDisabled();
  await page.getByRole('button', { name: 'Add restaurant', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('Correct these problems:');
  await page.getByLabel('Name', { exact: true }).fill(name);
  await page.getByLabel('Walk-in only').check();
  await page.getByLabel('Seats per session', { exact: true }).fill('120');
  await page.getByRole('button', { name: 'Add restaurant', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: `Restaurant "${name}" added.` })).toBeVisible();
  const row = page.getByRole('row', { name: new RegExp(name) });
  await expect(row).toContainText('Walk-in only');
  await expect(row).toContainText('120');

  await row.getByRole('link').click();
  await expect(page.getByRole('heading', { level: 2, name: 'Sessions are managed by restaurant staff' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'Add session' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Edit restaurant', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: `Edit ${name}` })).toBeVisible();
  await page.getByLabel('Name', { exact: true }).fill('fictional coral dining');
  await page.getByRole('button', { name: 'Save changes', exact: true }).click();
  await expect(page.getByRole('alert')).toContainText('A restaurant named “fictional coral dining” already exists.');
  await expect(page.getByLabel('Name', { exact: true })).toHaveAttribute('aria-invalid', 'true');
  expect(await noHorizontalScroll(page)).toBeTruthy();
  await page.screenshot({ path: `test-results/dining-restaurant-error-${test.info().project.name}.png`, fullPage: true });
});

test('a session manager repeats a session on another date and copies it to a third date (R-01.1)', async ({ page }) => {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  // The planned voyage has no fixture sessions. Each viewport project uses its own times, so parallel projects do not overlap.
  const slot = { desktop: ['06:00', '06:45'], phone: ['07:00', '07:45'], 'review-width': ['08:00', '08:45'] }[test.info().project.name] ?? ['09:00', '09:45'];
  const time = `${slot[0]}–${slot[1]}`;

  await signIn(page, 'STAFF-000002', 'Disposable-Ordinary-Test-Only');
  await openRestaurants(page);
  await page.getByRole('link', { name: 'Fictional Coral Dining', exact: true }).click();
  await page.getByLabel('Voyage').selectOption({ label: 'Fictional December voyage (planned)' });
  await page.getByRole('button', { name: 'Add session', exact: true }).click();
  await page.getByLabel('Start', { exact: true }).selectOption(slot[0]);
  await page.getByLabel('End', { exact: true }).selectOption(slot[1]);
  await page.getByLabel('Breakfast', { exact: true }).check();
  await page.getByLabel('Also add this session on other dates').check();
  const otherDates = page.getByRole('list', { name: 'Other dates' }).getByRole('checkbox');
  // The first card is the main date: included and locked.
  await expect(otherDates.first()).toBeChecked();
  await expect(otherDates.first()).toBeDisabled();
  await otherDates.nth(1).check();
  await expect(page.getByText('2 sessions in total')).toBeVisible();
  await page.screenshot({ path: `test-results/dining-repeat-${test.info().project.name}.png`, fullPage: true });
  await page.getByRole('button', { name: 'Review 2 sessions', exact: true }).click();
  const review = page.getByRole('dialog', { name: `Review breakfast, ${time}` });
  await expect(review.getByText('Will be added')).toHaveCount(2);
  await page.screenshot({ path: `test-results/dining-repeat-review-${test.info().project.name}.png` });
  const created = page.waitForResponse(response => response.url().endsWith('/sessions/batch') && response.request().method() === 'POST');
  await review.getByRole('button', { name: 'Add 2 sessions', exact: true }).click();
  expect((await created).status()).toBe(200);
  await expect(page.getByRole('status').filter({ hasText: /^2 breakfast sessions added: / })).toBeVisible();
  const row = page.getByRole('row', { name: new RegExp(`Breakfast, ${time}`) });
  await expect(row).toContainText('New');

  // Copy only this session of the first date to the third voyage date.
  await page.getByRole('button', { name: 'Copy this day', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: /^Copy sessions from / })).toBeVisible();
  // The heading shows before the sessions load. Wait for this project's session, then count the list.
  await expect(page.getByRole('checkbox', { name: new RegExp(`^Breakfast, ${time}`) })).toBeChecked();
  const sources = page.locator('.source-list').getByRole('checkbox');
  for (let index = 0; index < await sources.count(); index++) {
    const source = sources.nth(index);
    const label = await source.locator('xpath=ancestor::label').innerText();
    if (!label.includes(time)) await source.uncheck();
  }
  // Other projects can add breakfast sessions to this date at the same time. Only this project's session stays selected.
  await expect(page.locator('.source-list').getByRole('checkbox', { checked: true })).toHaveCount(1);
  await page.getByRole('button', { name: 'Clear', exact: true }).click();
  await expect(page.getByRole('button', { name: 'Review 0 copies', exact: true })).toBeDisabled();
  // Copy-to lists the later voyage dates. The second one is the third voyage date.
  await page.getByRole('list', { name: 'Copy to' }).getByRole('checkbox').nth(1).check();
  await page.getByRole('button', { name: 'Review 1 copy', exact: true }).click();
  const copyReview = page.getByRole('dialog', { name: /^Review copies from / });
  await expect(copyReview.getByText(`Breakfast, ${time}`)).toBeVisible();
  await page.screenshot({ path: `test-results/dining-copy-review-${test.info().project.name}.png` });
  await copyReview.getByRole('button', { name: 'Add 1 session', exact: true }).click();
  await expect(page.getByRole('status').filter({ hasText: /^1 session copied from / })).toBeVisible();
  await expect(page.getByRole('row', { name: new RegExp(`Breakfast, ${time}`) })).toContainText('New');
  expect(await noHorizontalScroll(page)).toBeTruthy();
  expect(errors).toEqual([]);
});

test('R-07: a staff member with reservation access opens the read-only reservations of a session', async ({ page }) => {
  await signIn(page, 'STAFF-000002', 'Disposable-Ordinary-Test-Only');
  await openRestaurants(page);
  await page.getByRole('link', { name: 'Fictional Coral Dining', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Fictional Coral Dining' })).toBeVisible();
  // The active voyage starts yesterday, so the third date tab is tomorrow. Its sessions have not ended.
  await page.getByRole('tablist', { name: 'Session dates' }).getByRole('tab').nth(2).click();
  const link = page.getByRole('link', { name: /^Reservations, Dinner/u }).first();
  await link.click();
  await expect(page.getByRole('heading', { level: 1, name: /^Dinner, /u })).toBeVisible();
  await expect(page.getByText('Read only. Passengers change their own reservations.', { exact: false })).toBeVisible();
  // R-07.4: one card shows the capacity line and the reservations.
  await expect(page.getByRole('region', { name: 'Reservations' })).toContainText(/\d+ reserved · \d+ of \d+ seats left/u);
  await expect(page.getByRole('button', { name: /Remove|Cancel|Delete/u })).toHaveCount(0);
  expect(await noHorizontalScroll(page)).toBeTruthy();
});
