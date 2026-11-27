import { createServer } from 'node:http';

// Transport fixture only: this does not implement application authentication.
createServer(async (request, response) => {
  let body = '';
  for await (const chunk of request) body += chunk;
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
