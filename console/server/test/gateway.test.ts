import assert from 'node:assert/strict';
import { createServer } from 'node:net';
import { after, before, beforeEach, test } from 'node:test';
import { Bench, type Browser } from './support.ts';

const ID = '220791a5-0000-4000-8000-000000000001';
const bench = new Bench();
let browser: Browser;
before(async () => {
  await bench.start();
  browser = bench.browser();
  await browser.login();
});
after(() => bench.stop());
beforeEach(() => (bench.received.length = 0));

test('reenvía con el token de la persona y sin nada de su navegador', async () => {
  bench.gateway = (_request, response) =>
    response.writeHead(429, { 'content-type': 'application/problem+json', 'retry-after': '7', 'set-cookie': 'a=b' }).end('{"status":429}');
  const answer = await browser.send('POST', `/api/v1/failures/${ID}/discard?x=1`, { reason: 'ñ' }, {
    'x-eirp-console': '1', origin: bench.url, authorization: 'Bearer forged', 'x-forwarded-for': '1.2.3.4', traceparent: '00-x',
  });
  assert.equal(answer.status, 429);
  assert.equal(answer.headers.get('retry-after'), '7');
  assert.equal(answer.headers.get('set-cookie'), null);
  assert.equal(answer.headers.get('cache-control'), 'no-store');

  const [sent] = bench.received;
  assert.equal(sent!.url, `/api/v1/failures/${ID}/discard?x=1`);
  assert.equal(sent!.body, '{"reason":"ñ"}');
  assert.equal(sent!.headers.authorization, `Bearer ${bench.identity.issued[0]}`);
  assert.equal(sent!.headers['x-correlation-id'], answer.headers.get('x-correlation-id'));
  for (const header of ['cookie', 'origin', 'x-forwarded-for', 'x-eirp-console']) {
    assert.equal(sent!.headers[header], undefined, header);
  }
});

test('solo las operaciones previstas', async () => {
  for (const url of ['/api/v1/orders', '/api/v1/config/refresh', '/api/v1/failures/../orders', `/api/v1/incidents/${ID}/../../orders`,
    '/api/v1/failures/%2e%2e/orders', '/api/v1/catalog/components/a/b', '/api/v1/incidents/abc', '/api//v1/audit']) {
    assert.equal((await browser.get(url)).status, 404, url);
    assert.equal((await browser.post(url)).status, 404, url);
  }
  assert.equal((await browser.post('/api/v1/incidents')).status, 404);
  for (const url of ['/internal/alerts', '/actuator/info', '/actuator/health/liveness']) {
    assert.equal((await browser.get(url)).status, 404, url);
    assert.equal((await browser.post(url)).status, 404, url);
  }
  assert.equal(bench.received.length, 0);
});

test('rechaza lo que no hizo la propia página', async () => {
  const url = '/api/v1/failures/replays';
  const foreign: Record<string, string>[] = [
    {},
    { origin: bench.url },
    { 'x-eirp-console': '1', origin: 'http://localhost:9999' },
    { 'x-eirp-console': '1', origin: 'null' },
    { 'x-eirp-console': '1', 'sec-fetch-site': 'same-site' },
    { 'x-eirp-console': '1', 'sec-fetch-site': 'cross-site' },
  ];
  for (const headers of foreign) {
    assert.equal((await browser.post(url, {}, headers)).status, 403, JSON.stringify(headers));
    assert.equal((await browser.post('/auth/logout', {}, headers)).status, 403);
    assert.equal((await browser.get('/session', headers)).status, 403);
  }
  assert.equal(bench.received.length, 0);
  assert.equal((await browser.get('/session')).status, 200, 'la sesión sigue abierta');
});

test('sin sesión no se reenvía nada', async () => {
  assert.equal((await bench.browser().get('/api/v1/incidents')).status, 401);
  assert.equal(bench.received.length, 0);
});

test('distingue lo que no se hizo de lo que no se sabe', async () => {
  bench.gateway = (_request, response) => response.destroy();
  const unknown = await browser.post(`/api/v1/incidents/${ID}/acknowledge`);
  assert.deepEqual([unknown.status, (await unknown.json()).reason], [504, 'timeout']);
  assert.equal(bench.received.length, 1, 'no se repite');

  bench.gateway = (_request, response) => response.writeHead(401).end();
  assert.equal((await browser.get('/api/v1/incidents')).status, 502, 'no provoca otro inicio de sesión');

  const closed = createServer().listen(0, '127.0.0.1');
  await new Promise((resolve) => closed.once('listening', resolve));
  const { port } = closed.address() as { port: number };
  await new Promise((resolve) => closed.close(resolve));
  const isolated = await new Bench().start({ gatewayUrl: `http://127.0.0.1:${port}` });
  const other = isolated.browser();
  await other.login();
  const answer = await other.post(`/api/v1/incidents/${ID}/acknowledge`);
  assert.deepEqual([answer.status, (await answer.json()).reason], [503, 'unreachable']);
  await isolated.stop();
});

test('limita el tamaño de lo que recibe', async () => {
  assert.equal((await browser.post('/api/v1/failures/replays', { reason: 'x'.repeat(70_000) })).status, 413);
  assert.equal(bench.received.length, 0);
});

test('cada página lleva su propia autorización para ejecutar código', async () => {
  const pages = await Promise.all([browser.get('/', {}), browser.get(`/incidents/${ID}`, {})]);
  const nonces = await Promise.all(pages.map(async (page) => {
    const policy = page.headers.get('content-security-policy')!;
    const nonce = /script-src 'self' 'nonce-([^']+)'/.exec(policy)![1]!;
    const html = await page.text();
    assert.equal(html.split(`nonce="${nonce}"`).length, 3, 'estilo y código');
    assert.ok(html.includes(`<app-root ngCspNonce="${nonce}"`));
    assert.ok(!policy.includes('unsafe') && policy.includes("frame-ancestors 'none'"));
    return nonce;
  }));
  assert.notEqual(nonces[0], nonces[1]);

  const code = await browser.get('/main-AB12.js', {});
  assert.equal(await code.text(), 'code()');
  assert.match(code.headers.get('cache-control')!, /immutable/);
  assert.equal(code.headers.get('x-content-type-options'), 'nosniff');
  assert.equal((await browser.get('/main-OLD.js', {})).status, 404);
  assert.equal((await browser.get('/index.html', {})).status, 404);
});
