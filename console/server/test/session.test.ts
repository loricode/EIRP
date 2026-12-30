import assert from 'node:assert/strict';
import { after, before, beforeEach, test } from 'node:test';
import { MAX_SESSION_MS } from '../src/sessions.ts';
import { Bench } from './support.ts';

const bench = new Bench();
before(() => bench.start());
after(() => bench.stop());
beforeEach(() => {
  Object.assign(bench.identity, { down: false, accessSeconds: 300, renewals: 0 });
  bench.now = 0;
});

test('vuelve a la página pedida y ningún token llega al navegador', async () => {
  const browser = bench.browser();
  const back = await browser.login('/incidents/abc?x=1');
  assert.equal(back.status, 302);
  assert.equal(back.headers.get('location'), '/incidents/abc?x=1');
  const cookie = back.headers.getSetCookie().find((line) => line.startsWith('__Host-eirp='))!;
  for (const attribute of ['HttpOnly', 'Secure', 'SameSite=Strict', 'Path=/']) {
    assert.ok(cookie.includes(attribute), attribute);
  }
  assert.ok(!cookie.includes('Domain'));

  const session = await (await browser.get('/session')).json();
  assert.deepEqual(session, { name: 'olga', permissions: bench.identity.permissions, grafanaUrl: 'http://grafana' });
  await browser.get('/api/v1/incidents');
  await browser.post('/auth/logout');
  const everything = browser.seen.join('\n');
  assert.ok(bench.identity.issued.length >= 2);
  bench.identity.issued.forEach((token) => assert.ok(!everything.includes(token)));
});

test('rechaza una respuesta ajena, repetida o de otro navegador', async () => {
  const victim = bench.browser();
  const attacker = bench.browser();
  const leaving = await attacker.get('/auth/login', {});
  const back = bench.identity.approve(leaving.headers.get('location')!);

  assert.equal((await victim.get(back.href, {})).status, 400);
  assert.equal(victim.cookies.size, 0, 'la víctima no acaba en la sesión de otro');
  assert.equal((await attacker.get(back.href, {})).status, 302);
  assert.equal((await attacker.get(back.href, {})).status, 400, 'repetida');

  const other = bench.browser();
  await other.get('/auth/login', {});
  const name = [...other.cookies.keys()][0]!;
  const wrong = await other.get(`/auth/callback?code=x&state=${name.split('login-')[1]}&iss=http://other`, {});
  assert.equal(wrong.status, 400, 'de otro servidor de identidad');
  assert.ok(!other.cookies.has('__Host-eirp'));
});

test('nunca vuelve a otro sitio', async () => {
  for (const target of ['https://evil.example/', '//evil.example', '/\\evil.example', 'javascript:alert(1)', '/auth/login']) {
    assert.equal((await bench.browser().login(target)).headers.get('location'), '/', target);
  }
});

test('varias pestañas pueden iniciar sesión a la vez', async () => {
  const browser = bench.browser();
  const first = (await browser.get('/auth/login?returnTo=/audit', {})).headers.get('location')!;
  const second = (await browser.get('/auth/login?returnTo=/failures', {})).headers.get('location')!;
  assert.equal((await browser.get(bench.identity.approve(first).href, {})).headers.get('location'), '/audit');
  assert.equal((await browser.get(bench.identity.approve(second).href, {})).headers.get('location'), '/failures');
  for (let i = 0; i < 30; i++) {
    await browser.get('/auth/login', {});
  }
  assert.ok(browser.cookies.size <= 6, `${browser.cookies.size} cookies`);
});

test('peticiones simultáneas con el acceso caducado: una sola renovación', async () => {
  bench.identity.accessSeconds = 1; // Menos que el margen: cada uso lo renueva.
  const browser = bench.browser();
  await browser.login();
  bench.identity.accessSeconds = 300;
  const answers = await Promise.all(Array.from({ length: 20 }, () => browser.get('/api/v1/incidents')));
  assert.deepEqual([...new Set(answers.map(({ status }) => status))], [200]);
  assert.equal(bench.identity.renewals, 1);
});

test('servidor de identidad caído: error temporal, y la sesión se conserva', async () => {
  bench.identity.accessSeconds = 1;
  const browser = bench.browser();
  await browser.login();
  bench.identity.down = true;
  assert.equal((await browser.get('/api/v1/incidents')).status, 200, 'mientras el acceso sigue vigente');

  bench.now = 2_000;
  const answer = await browser.get('/api/v1/incidents');
  assert.equal(answer.status, 503);
  assert.equal((await answer.json()).reason, 'identity_unavailable');
  bench.identity.down = false;
  assert.equal((await browser.get('/api/v1/incidents')).status, 200);
});

test('una renovación rechazada termina la sesión', async () => {
  bench.identity.accessSeconds = 1;
  const browser = bench.browser();
  await browser.login();
  bench.identity.revoke();
  assert.equal((await browser.get('/api/v1/incidents')).status, 401);
  assert.ok(!browser.cookies.has('__Host-eirp'));
});

test('cerrar la sesión la termina también en el servidor de identidad', async () => {
  bench.identity.revoke();
  const browser = bench.browser();
  await browser.login();
  const cookie = browser.cookie;
  assert.equal(bench.identity.openSessions, 1);
  assert.deepEqual(await (await browser.post('/auth/logout')).json(), { complete: true });
  assert.equal(bench.identity.openSessions, 0);
  assert.equal((await browser.get('/session', { 'x-eirp-console': '1', cookie })).status, 401, 'la cookie anterior no sirve');

  await browser.login();
  bench.identity.down = true;
  assert.deepEqual(await (await browser.post('/auth/logout')).json(), { complete: false });
  assert.equal((await browser.get('/session')).status, 401);
});

test('la sesión dura 10 horas como máximo', async () => {
  bench.identity.accessSeconds = 24 * 3600;
  const browser = bench.browser();
  await browser.login();
  bench.now = MAX_SESSION_MS - 1000;
  assert.equal((await browser.get('/session')).status, 200);
  bench.now = MAX_SESSION_MS;
  assert.equal((await browser.get('/session')).status, 401);
});
