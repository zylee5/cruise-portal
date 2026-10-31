import { expect, test } from '@playwright/test';

for (const portal of ['passenger', 'staff']) {
  test(`${portal} reaches the backend through its own origin`, async ({ page }) => {
    const errors: string[] = [];
    page.on('pageerror', error => errors.push(error.message));
    const health = page.waitForResponse(response => response.url() === `http://${portal}:8080/api/v1/health`);
    await page.goto(`http://${portal}:8080`);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(`${portal === 'passenger' ? 'Passenger' : 'Staff'} Portal`);
    await expect(page.getByRole('status')).toHaveText('Connected to Cruise Portal.');
    const response = await health;
    expect(response.ok()).toBeTruthy();
    expect(await response.json()).toEqual({ status: 'UP' });
    await page.keyboard.press('Tab');
    await expect(page.getByRole('button', { name: 'Check again' })).toBeFocused();
    await page.keyboard.press('Enter');
    await expect(page.getByRole('status')).toHaveText('Connected to Cruise Portal.');
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBeTruthy();
    expect(errors).toEqual([]);
    await page.screenshot({ path: `test-results/${portal}-${test.info().project.name}.png`, fullPage: true });
  });

  test(`${portal} recovers when its backend becomes available`, async ({ page }) => {
    await page.route('**/api/v1/health', route => route.fulfill({ status: 503, contentType: 'application/json', body: '{"status":"DOWN"}' }));
    await page.goto(`http://${portal}:8080`);
    await expect(page.getByRole('status')).toHaveText('Unable to connect. Please try again.');
    await page.unroute('**/api/v1/health');
    await page.getByRole('button', { name: 'Check again' }).click();
    await expect(page.getByRole('status')).toHaveText('Connected to Cruise Portal.');
  });
}
