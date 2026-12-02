import { createServer } from 'node:http';

// Transport fixture only: this does not implement application authentication.
createServer(async (request, response) => {
  let body = '';
  for await (const chunk of request) body += chunk;
  // SEC-10: simulate a private menu file download to verify proxy headers do not overwrite sandbox CSP.
  if (request.url?.includes('/dining/menu-files/')) {
    response.setHeader('Content-Type', 'application/pdf');
    response.setHeader('Content-Disposition', 'inline; filename="menu.pdf"');
    response.setHeader('X-Content-Type-Options', 'nosniff');
    response.setHeader('Content-Security-Policy', "sandbox; default-src 'none'");
    response.setHeader('Cache-Control', 'private, no-store');
    response.end('%PDF-1.4 fixture');
    return;
  }
  response.setHeader('Content-Type', 'application/json');
  response.setHeader('Set-Cookie', [
    'SESSION=fixture; Path=/; HttpOnly; SameSite=Lax',
    'XSRF-TOKEN=fixture-csrf; Path=/; SameSite=Lax',
  ]);
  // Cloud proxy checks (F-10.6): return every received header and the body size.
  if (request.headers['x-cloud-check']) {
    response.end(JSON.stringify({ path: request.url, method: request.method, headers: request.headers, bodyLength: body.length }));
    return;
  }
  response.end(JSON.stringify({
    path: request.url,
    method: request.method,
    host: request.headers.host,
    scheme: request.headers['x-forwarded-proto'],
    cookie: request.headers.cookie,
    csrf: request.headers['x-csrf-token'],
    origin: request.headers.origin,
    body,
  }));
}).listen(8080, '0.0.0.0');
