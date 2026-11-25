// F-10.6: the cloud nginx configuration follows the F-10 contract, Decisions 3, 4, and 5.
// The fixture backend returns every header that nginx forwards when the request has X-Cloud-Check.
import assert from 'node:assert/strict';
import { request } from 'node:http';
import { test } from 'node:test';
import { setTimeout } from 'node:timers/promises';

const portals = { passenger: 'http://cloud-passenger:8080', staff: 'http://cloud-staff:8080' };
const menuFile = '/api/v1/staff/dining/menus/0193b0a1-0000-7000-8000-000000000001/file';

async function ready(origin) {
  for (let attempt = 0; attempt < 30; attempt++) {
    try {
      if ((await fetch(`${origin}/api/v1/probe`, { signal: AbortSignal.timeout(1000) })).ok) return;
    } catch { /* Allow container startup before asserting. */ }
    await setTimeout(500);
  }
  assert.fail(`${origin} did not become ready`);
}

async function send(origin, path, { headers = {}, ...options } = {}) {
  return fetch(`${origin}${path}`, {
    ...options,
    headers: { 'X-Cloud-Check': '1', ...headers },
    signal: AbortSignal.timeout(10000),
  });
}

// node:http can send the Host header as Cloudflare does. fetch() does not permit a Host header.
function raw(origin, path, { method = 'GET', headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    const outgoing = request(`${origin}${path}`, { method, headers: { 'X-Cloud-Check': '1', ...headers }, timeout: 10000 }, (incoming) => {
      let text = '';
      incoming.setEncoding('utf8');
      incoming.on('data', (chunk) => { text += chunk; });
      incoming.on('end', () => resolve({ status: incoming.statusCode, setCookie: incoming.headers['set-cookie'], json: () => JSON.parse(text), text }));
    });
    outgoing.on('timeout', () => outgoing.destroy(new Error('timeout')));
    outgoing.on('error', reject);
    outgoing.end(body);
  });
}

for (const [portal, origin] of Object.entries(portals)) {
  const host = `${portal}.moonvoyager.dev`;

  test(`${portal}: cloud proxy replaces every forwarding header from the browser`, async () => {
    await ready(origin);
    const response = await raw(origin, '/api/v1/cloud-check?test=1', {
      method: 'POST',
      headers: {
        Host: host,
        'Content-Type': 'application/json',
        Accept: 'application/json',
        Cookie: 'SESSION=fixture; XSRF-TOKEN=fixture-csrf',
        'X-CSRF-TOKEN': 'fixture-csrf',
        'CF-Connecting-IP': '203.0.113.7',
        'X-Forwarded-For': '198.51.100.66',
        'X-Forwarded-Host': 'attacker.example',
        'X-Forwarded-Proto': 'http',
        'X-Forwarded-Port': '8443',
        'X-Forwarded-Prefix': '/attacker',
        'X-Forwarded-Ssl': 'off',
        'X-Forwarded-Server': 'attacker.example',
        'X-Real-IP': '198.51.100.66',
        Forwarded: 'for=198.51.100.66;host=attacker.example;proto=http',
      },
      body: '{"test":true}',
    });
    assert.equal(response.status, 200);
    // Rule 7: the backend Set-Cookie headers return without change. They have no Domain attribute.
    assert.deepEqual(response.setCookie, [
      'SESSION=fixture; Path=/; HttpOnly; SameSite=Lax',
      'XSRF-TOKEN=fixture-csrf; Path=/; SameSite=Lax',
    ]);
    const received = response.json();
    assert.equal(received.path, '/api/v1/cloud-check?test=1');
    assert.equal(received.method, 'POST');
    assert.equal(received.bodyLength, 13);
    const h = received.headers;
    // Rules 3, 5, and 6.
    assert.equal(h.host, host);
    assert.equal(h.cookie, 'SESSION=fixture; XSRF-TOKEN=fixture-csrf');
    assert.equal(h['x-csrf-token'], 'fixture-csrf');
    assert.equal(h['content-type'], 'application/json');
    assert.equal(h.accept, 'application/json');
    assert.equal(h['x-forwarded-for'], '203.0.113.7');
    assert.equal(h['x-forwarded-host'], host);
    assert.equal(h['x-forwarded-proto'], 'https');
    assert.equal(h['x-forwarded-port'], '443');
    // Rule 4: deleted.
    for (const name of ['forwarded', 'x-forwarded-prefix', 'x-forwarded-ssl', 'x-forwarded-server', 'x-real-ip']) {
      assert.equal(h[name], undefined, name);
    }
  });

  test(`${portal}: without CF-Connecting-IP, a browser X-Forwarded-For value is still ignored`, async () => {
    await ready(origin);
    const received = (await raw(origin, '/api/v1/cloud-check', {
      headers: { Host: host, 'X-Forwarded-For': '198.51.100.66' },
    })).json();
    assert.notEqual(received.headers['x-forwarded-for'], '198.51.100.66');
    assert.doesNotMatch(received.headers['x-forwarded-for'], /198\.51\.100\.66/);
  });

  test(`${portal}: /docs and other paths get the SPA, never the backend or the API reference`, async () => {
    await ready(origin);
    for (const path of ['/docs', '/docs/', '/docs/index.html', '/api/v2/anything', '/api/']) {
      const response = await raw(origin, path, { headers: { Host: host } });
      assert.equal(response.status, 200, path);
      assert.doesNotMatch(response.text, /swagger|"path"/i, path);
      assert.match(response.text, /<html/i, path);
    }
  });

  test(`${portal}: request bodies above 1 MB are refused, except menu-file uploads up to 6 MB`, async () => {
    await ready(origin);
    const twoMegabytes = 'x'.repeat(2 * 1024 * 1024);
    assert.equal((await send(origin, '/api/v1/cloud-check', { method: 'POST', body: twoMegabytes })).status, 413);
    const fiveAndAHalf = 'x'.repeat(5.5 * 1024 * 1024);
    const upload = await send(origin, menuFile, { method: 'POST', body: fiveAndAHalf });
    assert.equal(upload.status, 200);
    assert.equal((await upload.json()).bodyLength, fiveAndAHalf.length);
    const sevenMegabytes = 'x'.repeat(7 * 1024 * 1024);
    assert.equal((await send(origin, menuFile, { method: 'POST', body: sevenMegabytes })).status, 413);
  });
}
