import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer, type AddressInfo } from 'node:net';
import { after, before, beforeEach, test } from 'node:test';
import { listen, read } from '../src/changes.ts';
import { SESSION_ENDED } from '../src/live.ts';
import { Bench, LiveClient, pause, until } from './support.ts';

const bench = new Bench();
before(() => bench.start({ heartbeatMs: 500, batchMs: 200 }));
after(() => bench.stop());
beforeEach(() => {
  Object.assign(bench.identity, { down: false, accessSeconds: 300, permissions: ['incidents:read', 'failures:read'] });
  bench.now = 0;
  bench.console.live.available(true);
});

const connect = async () => {
  const browser = bench.browser();
  await browser.login();
  return { browser, client: await browser.live() };
};

test('cada persona recibe solo avisos de lo que puede consultar', async () => {
  const operator = await connect();
  bench.identity.permissions = ['audit:read'];
  const auditor = await connect();
  bench.console.live.changed([{ type: 'failure', id: 'f1' }, { type: 'component', id: 'oracle' }]);
  await until('llega el aviso', () => operator.client.changes.length > 0);
  await pause(250);
  assert.deepEqual(operator.client.changes, ['failure f1']);
  assert.deepEqual(auditor.client.changes, []);
});

test('sin sesión, o desde otra página, no hay conexión', async () => {
  const { browser } = await connect();
  await assert.rejects(bench.browser().live(), /401/);
  await assert.rejects(browser.live({ origin: 'http://localhost:9999' }), /403/);
  await assert.rejects(browser.live({}), /403/);
});

test('agrupa los avisos seguidos', async () => {
  const { client } = await connect();
  await until('estado inicial', () => client.status === true);
  for (let i = 0; i < 199; i++) {
    bench.console.live.changed([{ type: 'failure', id: `f${i}` }, { type: 'incident', id: 'i1' }]);
  }
  await until('llega el último', () => client.changes.includes('failure f198'));
  assert.equal(client.messages.filter(({ type }) => type === 'changes').length, 2, 'el primero y el resto');
  await pause(250);
  for (let i = 0; i < 1000; i++) {
    bench.console.live.changed([{ type: 'failure', id: `g${i}` }]);
  }
  await until('sin identificadores', () => client.changes.includes('failure undefined'));
});

test('dice si los avisos pueden llegar', async () => {
  const { client } = await connect();
  await until('disponible', () => client.status === true);
  bench.console.live.available(false);
  await until('no disponible', () => client.status === false);
});

test('la sesión terminada cierra la conexión', async () => {
  const { browser, client } = await connect();
  await browser.post('/auth/logout');
  assert.equal(await client.closed, SESSION_ENDED);

  bench.identity.accessSeconds = 1;
  const other = await connect();
  bench.identity.revoke();
  assert.equal(await other.client.closed, SESSION_ENDED, 'lo descubre la señal periódica');
});

test('un permiso retirado deja de dar avisos al renovarse', async () => {
  bench.identity.accessSeconds = 1;
  const { client } = await connect();
  bench.identity.permissions = ['incidents:read'];
  await pause(1100);
  bench.console.live.changed([{ type: 'failure', id: 'f2' }, { type: 'incident', id: 'i2' }]);
  await until('llega el permitido', () => client.changes.includes('incident i2'));
  assert.ok(!client.changes.includes('failure f2'));
});

test('sin poder comprobar los permisos no se envían avisos', async () => {
  bench.identity.accessSeconds = 1;
  const { client } = await connect();
  await until('disponible', () => client.status === true);
  bench.identity.down = true;
  await pause(1100);
  await until('no disponible', () => client.status === false);
  bench.console.live.changed([{ type: 'failure', id: 'f3' }]);
  await pause(50);
  assert.ok(!client.changes.includes('failure f3'));
  assert.equal(client.socket.readyState, client.socket.OPEN, 'la sesión se conserva');
  bench.identity.down = false;
  await until('vuelve', () => client.status === true);
});

test('una consola que no contesta se desconecta', async () => {
  const { browser, client } = await connect();
  const silent = new LiveClient(bench.url.replace('http', 'ws') + '/live', { cookie: browser.cookie, origin: bench.url }, { autoPong: false });
  await silent.opened;
  assert.equal(await silent.closed, 1006);
  assert.equal(client.socket.readyState, client.socket.OPEN);
});

test('una consola que no lee se desconecta sin retrasar a las demás', async (context) => {
  const slow = await new Bench().start({ heartbeatMs: 60_000, batchMs: 0 });
  context.after(() => slow.stop());
  slow.console.live.available(true);
  const open = async () => {
    const browser = slow.browser();
    await browser.login();
    return browser.live();
  };
  const [stuck, healthy] = [await open(), await open()];
  context.after(() => stuck.socket.terminate());
  (stuck.socket as unknown as { _socket: { pause(): void } })._socket.pause();
  const id = 'x'.repeat(50_000);
  let sent = 0;
  while (slow.console.live.counters.dropped === 0 && sent < 2_000) {
    slow.console.live.changed([{ type: 'incident', id: `${id}${sent++}` }]);
    await pause(1);
  }
  assert.equal(slow.console.live.counters.dropped, 1);
  await until('la otra recibe el último', () => healthy.changes.at(-1) === `incident ${id}${sent - 1}`);
  await until('se libera', () => slow.console.live.connected === 1);
});

test('un mensaje que no se entiende no impide los siguientes', () => {
  for (const content of ['', '{', 'null', '[]', '{"changes":5}', '{"changes":[null,{"type":"x","id":"1"},{"type":"failure","id":3}]}']) {
    assert.deepEqual(read(Buffer.from(content)), [], content);
  }
  assert.deepEqual(read(Buffer.from('{"changes":[{"type":"failure","id":"1"}]}')), [{ type: 'failure', id: '1' }]);
});

test('una mensajería que acepta la conexión y no contesta no detiene los reintentos', async () => {
  let attempts = 0;
  const hung = createServer(() => attempts++).listen(0, '127.0.0.1');
  await once(hung, 'listening');
  const states: boolean[] = [];
  const stop = listen(
    { hostname: '127.0.0.1', port: (hung.address() as AddressInfo).port, username: 'u', password: 'p' },
    { changed: () => {}, available: (available) => states.push(available) },
    () => {},
  );
  await until('segundo intento', () => attempts >= 2, 10_000);
  assert.ok(states.every((available) => !available));
  stop();
  hung.close();
});
