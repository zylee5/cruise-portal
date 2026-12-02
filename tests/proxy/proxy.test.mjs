import assert from 'node:assert/strict';
import { test } from 'node:test';
import { setTimeout } from 'node:timers/promises';

const menuFile = '/api/v1/staff/dining/menus/0193b0a1-0000-7000-8000-000000000001/file';
const newMenuFile = '/api/v1/staff/dining/restaurants/0193b0a1-0000-7000-8000-000000000001/menu-files';

async function waitReady(origin) {
  for (let attempt = 0; attempt < 30; attempt++) {
    try {
      if ((await fetch(`${origin}/api/v1/health`, { signal: AbortSignal.timeout(1000) })).ok) {
        return;
      }
    } catch { /* Allow container startup before asserting. */ }
    await setTimeout(500);
  }
  assert.fail(`${origin} proxy did not become ready`);
}

for (const portal of ['passenger', 'staff']) {
  const other = portal === 'passenger' ? 'staff' : 'passenger';
  const origin = `https://${portal}:8443`;

  test(`${portal} local proxy preserves session and CSRF transport and enforces portal isolation`, async () => {
    await waitReady(origin);
    const response = await fetch(`${origin}/api/v1/${portal}/proxy-check?test=1`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Cookie: 'SESSION=fixture; XSRF-TOKEN=fixture-csrf',
        'X-CSRF-TOKEN': 'fixture-csrf',
        Origin: origin,
      },
      body: '{"test":true}',
      signal: AbortSignal.timeout(5000),
    });
    assert.equal(response.status, 200);
    assert.deepEqual(response.headers.getSetCookie(), [
      'SESSION=fixture; Path=/; HttpOnly; SameSite=Lax',
      'XSRF-TOKEN=fixture-csrf; Path=/; SameSite=Lax',
    ]);
    assert.deepEqual(await response.json(), {
      path: `/api/v1/${portal}/proxy-check?test=1`, method: 'POST',
      host: `${portal}:8443`, scheme: 'https',
      cookie: 'SESSION=fixture; XSRF-TOKEN=fixture-csrf',
      csrf: 'fixture-csrf', origin, body: '{"test":true}',
    });

    // SEC-10: cross-portal and unknown /api/v1/ prefixes return 404; own OpenAPI reaches local backend.
    assert.equal((await fetch(`${origin}/api/v1/${other}/auth/session`, { signal: AbortSignal.timeout(5000) })).status, 404);
    assert.equal((await fetch(`${origin}/api/v1/other`, { signal: AbortSignal.timeout(5000) })).status, 404);
    assert.equal((await fetch(`${origin}/api/v1/${portal}/openapi`, { signal: AbortSignal.timeout(5000) })).status, 200);
  });

  test(`${portal} local proxy emits SPA security headers without touching API download CSP`, async () => {
    await waitReady(origin);
    const spa = await fetch(`${origin}/`, { signal: AbortSignal.timeout(5000) });
    assert.equal(spa.status, 200);
    assert.equal(spa.headers.get('server'), 'nginx');
    assert.equal(spa.headers.get('x-frame-options'), 'DENY');
    assert.equal(spa.headers.get('x-content-type-options'), 'nosniff');
    assert.equal(spa.headers.get('referrer-policy'), 'no-referrer');
    assert.equal(spa.headers.get('permissions-policy'), 'camera=(), microphone=(), geolocation=()');
    assert.match(spa.headers.get('content-security-policy') ?? '', /frame-ancestors 'none'/);
    assert.equal(spa.headers.get('strict-transport-security'), 'max-age=31536000; includeSubDomains');

    const download = await fetch(`${origin}/api/v1/${portal}/dining/menu-files/0193b0a1-0000-7000-8000-000000000001`, {
      signal: AbortSignal.timeout(5000),
    });
    assert.equal(download.status, 200);
    assert.equal(download.headers.get('content-security-policy'), "sandbox; default-src 'none'");
    assert.equal(download.headers.get('cache-control'), 'private, no-store');
  });
}

test('staff local proxy allows 6 MB uploads on both menu file endpoints', async () => {
  const origin = 'https://staff:8443';
  await waitReady(origin);
  const fiveAndAHalf = 'x'.repeat(5.5 * 1024 * 1024);
  for (const path of [menuFile, newMenuFile]) {
    const upload = await fetch(`${origin}${path}`, {
      method: 'POST',
      body: fiveAndAHalf,
      signal: AbortSignal.timeout(10000),
    });
    assert.equal(upload.status, 200, path);
  }
});
