import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

// R-02 to R-07. The disposable verification stack loads the F-04 passengers and the R-01 dining sessions.
// The active voyage runs from ship-local yesterday to today plus 3 days. Coral Dining has breakfast, lunch, and dinner
// every day. Harbor Grill has dinner every day.
const origin = 'https://passenger:8443';
const reference = 'FICTIONAL-NOV-001';
const pins = { ada: '482913', ben: '571046', faye: '926684', gus: '317592' };
const zone = 'Asia/Kuala_Lumpur';

async function signIn(page: Page, pin: string) {
  await page.goto(origin);
  await page.getByLabel('Booking reference', { exact: true }).fill(reference);
  await page.getByLabel('PIN', { exact: true }).fill(pin);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  // R-07: sign-in lands on My plans. These tests start from What's on, Dining.
  await expect(page.getByRole('heading', { level: 1, name: 'My itinerary' })).toBeFocused();
  await page.getByRole('navigation', { name: 'Portal' }).getByRole('link', { name: "What's on" }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Dining' })).toBeFocused();
}
/** "Mon 9 Nov" for the ship-local date that is `days` after today. */
function shipDay(days: number) {
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: zone }).format(new Date());
  const date = new Date(`${today}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + days);
  return new Intl.DateTimeFormat('en-GB', { weekday: 'short', day: 'numeric', month: 'short', timeZone: 'UTC' }).format(date).replace(',', '');
}
const noHorizontalScroll = (page: Page) => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth);

test('R-02: a passenger sees the dining sessions of today and the next two days', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  await signIn(page, pins.ada);

  const days = page.getByRole('group', { name: 'Day' }).getByRole('button');
  await expect(days).toHaveCount(3);
  await expect(days.nth(0)).toHaveAccessibleName(`Today, ${shipDay(0)}`);
  await expect(days.nth(0)).toHaveAttribute('aria-pressed', 'true');
  await expect(days.nth(2)).toHaveAccessibleName(shipDay(2));

  await days.nth(1).click();
  await expect(days.nth(1)).toHaveAttribute('aria-pressed', 'true');
  const coral = page.locator('section.venue').filter({ has: page.getByRole('heading', { name: 'Fictional Coral Dining' }) });
  const grill = page.locator('section.venue').filter({ has: page.getByRole('heading', { name: 'Fictional Harbor Grill' }) });
  await expect(coral.getByText('Complimentary')).toBeVisible();
  // R-03 tests reserve Coral Dining meals on this date in parallel projects, so check the Harbor Grill row.
  await expect(coral.locator('.sess').filter({ hasText: 'Breakfast' })).toContainText('07:00–09:00');
  const dinner = grill.locator('.sess').filter({ hasText: 'Dinner' });
  await expect(dinner).toContainText('18:00–20:00');
  await expect(dinner).toContainText('Reservation only');
  await expect(dinner).toContainText('Booking closes 17:30');
  await expect(dinner).toContainText(/\d+ seats left/u);
  expect(await noHorizontalScroll(page)).toBeTruthy();
  await page.screenshot({ path: `test-results/passenger-dining-${test.info().project.name}.png`, fullPage: true });

  const window = await (await page.request.get(`${origin}/api/v1/passenger/dining/sessions`)).json();
  expect(window.dates).toHaveLength(3);
  expect(window.timezone).toBe(zone);
  for (const item of window.items) {
    expect(window.dates).toContain(item.sessionDate);
    expect(Date.parse(item.endsAt)).toBeGreaterThan(Date.now() - 60_000);
    expect(['OPEN', 'FULL', 'NOT_YET_OPEN', 'CLOSED', 'WALK_IN_ONLY']).toContain(item.availability);
  }

  await page.getByRole('link', { name: 'Your voyage and sign out' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Your voyage' })).toBeFocused();
  await page.goBack();
  await expect(page.getByRole('heading', { level: 1, name: 'Dining' })).toBeFocused();
  expect(errors).toEqual([]);
});

test('R-02: the dining API needs a passenger session', async ({ request }) => {
  const response = await request.get(`${origin}/api/v1/passenger/dining/sessions`);
  expect(response.status()).toBe(401);
  expect((await response.json()).code).toBe('AUTHENTICATION_REQUIRED');
});

// R-03. Each viewport project reserves a different meal on the next day, so parallel projects do not collide.
const mealFor = (project: string) => ({ desktop: 'Breakfast', phone: 'Lunch', 'review-width': 'Dinner' })[project] ?? 'Breakfast';

test('R-03: an adult reserves one seat and opens the reservation', async ({ page }) => {
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  const meal = mealFor(test.info().project.name);
  await signIn(page, pins.ada);
  await page.getByRole('group', { name: 'Day' }).getByRole('button').nth(1).click();
  const coral = page.locator('section.venue').filter({ has: page.getByRole('heading', { name: 'Fictional Coral Dining' }) });
  const row = coral.locator('.sess').filter({ hasText: meal });
  const before = Number((await row.locator('.left').textContent())?.match(/\d+/u)?.[0]);
  await row.getByRole('button', { name: new RegExp(`^Reserve ${meal.toLowerCase()}`, 'u') }).click();
  const sheet = page.getByRole('dialog', { name: `Reserve ${meal.toLowerCase()}` });
  await expect(sheet.getByRole('checkbox', { name: /Ada Fictional/u })).toBeChecked();
  await page.screenshot({ path: `test-results/passenger-reserve-${test.info().project.name}.png` });
  await sheet.getByRole('button', { name: 'Reserve 1 seat' }).click();
  const result = page.getByRole('dialog', { name: 'You have a seat' });
  await expect(result).toContainText('Ada Fictional (you)');
  await result.getByRole('button', { name: 'Done' }).click();

  await expect(row.getByRole('link', { name: 'My reservation' })).toBeVisible();
  await expect(row.getByText('You have a seat.')).toHaveCount(0);
  await expect(row.locator('.left')).toHaveText(`${before - 1} seats left`);
  await row.getByRole('link', { name: 'My reservation' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Reservation' })).toBeFocused();
  await expect(page.getByRole('list', { name: 'People' })).toContainText('Ada Fictional');
  await expect(page.getByText('Created by you')).toBeVisible();
  expect(await noHorizontalScroll(page)).toBeTruthy();
  expect(errors).toEqual([]);
});

test('R-03: a minor sees sessions without a Reserve button', async ({ page }) => {
  await signIn(page, pins.gus);
  await expect(page.getByText('An adult in your booking group can reserve for you.')).toBeVisible();
  await page.getByRole('group', { name: 'Day' }).getByRole('button').nth(1).click();
  await expect(page.getByRole('heading', { name: 'Fictional Coral Dining' })).toBeVisible();
  await expect(page.getByRole('button', { name: /^Reserve/u })).toHaveCount(0);
});

test('R-04: an adult reserves for herself and a minor in the same booking group', async ({ page }) => {
  const meal = mealFor(test.info().project.name);
  await signIn(page, pins.ada);
  await page.getByRole('group', { name: 'Day' }).getByRole('button').nth(2).click();
  const row = page.locator('section.venue').filter({ has: page.getByRole('heading', { name: 'Fictional Coral Dining' }) })
    .locator('.sess').filter({ hasText: meal });
  await row.getByRole('button', { name: new RegExp(`^Reserve ${meal.toLowerCase()}`, 'u') }).click();
  const sheet = page.getByRole('dialog', { name: `Reserve ${meal.toLowerCase()}` });
  await expect(sheet).toContainText('Choose from your booking group.');
  await expect(sheet.getByRole('checkbox', { name: /Ben Fictional/u })).toHaveAccessibleName(/Ashore now/u);
  await expect(sheet.getByRole('checkbox', { name: /Cy Fictional/u })).toHaveCount(0);
  await sheet.getByRole('checkbox', { name: /Gus Fictional/u }).check();
  await page.screenshot({ path: `test-results/passenger-group-${test.info().project.name}.png` });
  await sheet.getByRole('button', { name: 'Reserve 2 seats' }).click();
  const result = page.getByRole('dialog', { name: '2 seats reserved' });
  await expect(result).toContainText('Ada Fictional (you), Gus Fictional');
  await result.getByRole('button', { name: 'Done' }).click();
  // The row shows "My reservation" and no line about seats (R-03 Amendment UI-04).
  await expect(row.getByRole('link', { name: 'My reservation' })).toBeVisible();
  await expect(row.getByText(/have seats/u)).toHaveCount(0);
});

test('R-05: a manager transfers management to an adult attendee', async ({ page }) => {
  const meal = mealFor(test.info().project.name);
  await signIn(page, pins.faye);
  await page.getByRole('group', { name: 'Day' }).getByRole('button').nth(1).click();
  const row = page.locator('section.venue').filter({ has: page.getByRole('heading', { name: 'Fictional Coral Dining' }) })
    .locator('.sess').filter({ hasText: meal });
  await row.getByRole('button', { name: new RegExp(`^Reserve ${meal.toLowerCase()}`, 'u') }).click();
  const sheet = page.getByRole('dialog', { name: `Reserve ${meal.toLowerCase()}` });
  await sheet.getByRole('checkbox', { name: /Ben Fictional/u }).check();
  await sheet.getByRole('button', { name: 'Reserve 2 seats' }).click();
  await page.getByRole('dialog', { name: '2 seats reserved' }).getByRole('button', { name: 'Done' }).click();
  await row.getByRole('link', { name: 'My reservation' }).click();

  await page.getByRole('button', { name: 'Transfer management' }).click();
  const transfer = page.getByRole('dialog', { name: 'Transfer management' });
  await transfer.getByRole('radio', { name: /Ben Fictional/u }).check();
  await page.screenshot({ path: `test-results/passenger-transfer-${test.info().project.name}.png` });
  await transfer.getByRole('button', { name: 'Transfer to Ben' }).click();
  await expect(page.getByText('Ben Fictional now manages this reservation.')).toBeVisible();
  const people = page.getByRole('list', { name: 'People' }).getByRole('listitem');
  await expect(people.first()).toContainText('Ben FictionalManager');
  await expect(page.getByText('Created by you')).toBeVisible();
  await expect(page.getByRole('button', { name: 'Transfer management' })).toHaveCount(0);
});

test('R-06: a manager removes an attendee and cancels the reservation', async ({ page }) => {
  const meal = mealFor(test.info().project.name);
  const word = meal.toLowerCase();
  await signIn(page, pins.ben);
  await page.getByRole('group', { name: 'Day' }).getByRole('button').nth(2).click();
  const row = page.locator('section.venue').filter({ has: page.getByRole('heading', { name: 'Fictional Coral Dining' }) })
    .locator('.sess').filter({ hasText: meal });
  await row.getByRole('button', { name: new RegExp(`^Reserve ${word}`, 'u') }).click();
  const sheet = page.getByRole('dialog', { name: `Reserve ${word}` });
  await sheet.getByRole('checkbox', { name: /Faye Fictional/u }).check();
  await sheet.getByRole('button', { name: 'Reserve 2 seats' }).click();
  await page.getByRole('dialog', { name: '2 seats reserved' }).getByRole('button', { name: 'Done' }).click();
  await row.getByRole('link', { name: 'My reservation' }).click();

  await expect(page.getByText(/^Add people until/u)).toBeVisible();
  await page.getByRole('button', { name: 'Remove Faye' }).click();
  await page.getByRole('alertdialog', { name: `Remove Faye from this ${word}?` }).getByRole('button', { name: 'Remove Faye' }).click();
  await expect(page.getByText('Faye Fictional was removed.')).toBeVisible();
  await expect(page.getByRole('list', { name: 'People' }).getByRole('listitem')).toHaveCount(1);

  await page.getByRole('button', { name: 'Cancel reservation' }).click();
  const cancel = page.getByRole('alertdialog', { name: 'Cancel this reservation?' });
  await expect(cancel).toContainText('The seat is released: you. You cannot undo this.');
  await page.screenshot({ path: `test-results/passenger-cancel-${test.info().project.name}.png` });
  await cancel.getByRole('button', { name: 'Cancel reservation' }).click();
  // R-07 Decision 5: after a cancel the page returns to Managed.
  await expect(page.getByRole('heading', { level: 1, name: 'Reservations you manage' })).toBeFocused();
  await expect(page.getByText('Reservation cancelled.')).toBeVisible();
  await page.getByRole('navigation', { name: 'Portal' }).getByRole('link', { name: "What's on" }).click();
  await page.getByRole('group', { name: 'Day' }).getByRole('button').nth(2).click();
  await expect(row.getByRole('button', { name: new RegExp(`^Reserve ${word}`, 'u') })).toBeVisible();
});

test('R-07: My plans shows own seats in the itinerary and managed reservations separately', async ({ page }) => {
  const meal = mealFor(test.info().project.name);
  // R-03 and R-04 above gave Ada this meal on the next two days. Ada manages both.
  await signIn(page, pins.ada);
  await page.getByRole('navigation', { name: 'Portal' }).getByRole('link', { name: 'My plans' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'My itinerary' })).toBeFocused();
  const items = page.locator('a.stub').filter({ hasText: meal });
  await expect(page.getByRole('heading', { name: shipDay(1), exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: shipDay(2), exact: true })).toBeVisible();
  await expect(items).toHaveCount(2);
  // R-07 Amendment UI-04: each card shows the restaurant as its title and no attendees or manager.
  await expect(items.first().locator('.title')).toHaveText('Fictional Coral Dining');
  await expect(items.filter({ hasText: /Gus|manage/u })).toHaveCount(0);
  await page.screenshot({ path: `test-results/passenger-itinerary-${test.info().project.name}.png`, fullPage: true });

  await page.getByRole('navigation', { name: 'My plans' }).getByRole('link', { name: /^Managed/u }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Reservations you manage' })).toBeFocused();
  const managed = page.locator('a.resrow').filter({ hasText: `${meal}, Fictional Coral Dining` });
  await expect(managed.filter({ hasText: 'You and Gus' })).toHaveCount(1);
  await managed.filter({ hasText: 'You and Gus' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Reservation' })).toBeFocused();
  await page.getByRole('link', { name: 'Back' }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'Reservations you manage' })).toBeFocused();
  expect(await noHorizontalScroll(page)).toBeTruthy();
});

test('R-07: a minor sees own seats with the manager and has no Managed tab', async ({ page }) => {
  await page.goto(origin);
  await page.getByLabel('Booking reference', { exact: true }).fill(reference);
  await page.getByLabel('PIN', { exact: true }).fill(pins.gus);
  await page.getByRole('button', { name: 'Sign in', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1, name: 'My itinerary' })).toBeFocused();
  // R-07 Amendment UI-04: the card shows the place and time. The reservation page shows the manager.
  await expect(page.locator('a.stub').first()).toBeVisible();
  await expect(page.locator('a.stub').filter({ hasText: 'manages' })).toHaveCount(0);
  await expect(page.getByRole('navigation', { name: 'My plans' }).getByRole('link', { name: /^Managed/u })).toHaveCount(0);
});
