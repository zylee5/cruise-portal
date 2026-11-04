import assert from 'node:assert/strict';
import { test } from 'node:test';
import { setTimeout } from 'node:timers/promises';

for (const portal of ['passenger', 'staff']) {
  test(`${portal} proxy preserves session and CSRF transport`, async () => {
    const secure = portal === 'staff';
    const origin = secure ? 'https://staff:8443' : 'http://passenger:8080';
    let ready = false;
    for (let attempt = 0; attempt < 30; attempt++) {
      try {
        if ((await fetch(`${origin}/api/v1/probe`, {
          signal: AbortSignal.timeout(1000),
        })).ok) {
          ready = true;
          break;
        }
      } catch { /* Allow container startup before asserting. */ }
      await setTimeout(500);
    }
    assert.ok(ready, `${portal} proxy did not become ready`);
    const response = await fetch(`${origin}/api/v1/proxy-check?test=1`, {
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
      path: '/api/v1/proxy-check?test=1', method: 'POST',
      host: secure ? 'staff:8443' : 'passenger:8080', scheme: secure ? 'https' : 'http',
      cookie: 'SESSION=fixture; XSRF-TOKEN=fixture-csrf',
      csrf: 'fixture-csrf', origin, body: '{"test":true}',
    });
  });
}
