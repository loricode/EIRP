import { createSign, generateKeyPairSync, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { mkdtemp, writeFile } from 'node:fs/promises';
import { createServer, type IncomingMessage, type Server, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { WebSocket } from 'ws';
import { createConsole, type Console } from '../src/app.ts';
import { keycloak } from '../src/identity.ts';

const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });

export async function start(handler: (request: IncomingMessage, response: ServerResponse) => void): Promise<string> {
  const server: Server = createServer(handler).listen(0, '127.0.0.1');
  server.unref();
  await once(server, 'listening');
  return `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
}

export async function body(request: IncomingMessage): Promise<string> {
  const parts: Buffer[] = [];
  for await (const part of request) {
    parts.push(part as Buffer);
  }
  return Buffer.concat(parts).toString();
}

/** Como Keycloak con «revokeRefreshToken»: usar dos veces un token de renovación termina la sesión. */
export class FakeIdentity {
  url = '';
  down = false;
  accessSeconds = 300;
  permissions = ['incidents:read', 'failures:read', 'catalog:read'];
  renewals = 0;
  readonly issued: string[] = [];
  readonly #valid = new Set<string>();
  readonly #nonces = new Map<string, string>();

  async start(): Promise<this> {
    this.url = await start((request, response) => void this.#answer(request, response));
    return this;
  }

  /** Lo que haría el navegador en el servidor de identidad: devuelve la dirección de vuelta. */
  approve(authorizationUrl: string): URL {
    const asked = new URL(authorizationUrl).searchParams;
    const code = randomUUID();
    this.#nonces.set(code, asked.get('nonce')!);
    const back = new URL(asked.get('redirect_uri')!);
    back.search = new URLSearchParams({ code, state: asked.get('state')!, iss: this.url }).toString();
    return back;
  }

  get openSessions(): number {
    return this.#valid.size;
  }

  revoke(): void {
    this.#valid.clear();
  }

  async #answer(request: IncomingMessage, response: ServerResponse): Promise<void> {
    if (this.down) {
      request.socket.destroy();
      return;
    }
    const reply = (status: number, answer: object) =>
      response.writeHead(status, { 'content-type': 'application/json' }).end(JSON.stringify(answer));
    if (request.url!.endsWith('/certs')) {
      return void reply(200, { keys: [{ ...publicKey.export({ format: 'jwk' }), kid: 'k', alg: 'RS256', use: 'sig' }] });
    }
    const form = new URLSearchParams(await body(request));
    if (request.url!.endsWith('/logout')) {
      this.#valid.delete(form.get('refresh_token')!);
      return void response.writeHead(204).end();
    }
    if (form.get('grant_type') === 'authorization_code') {
      const nonce = this.#nonces.get(form.get('code')!);
      if (!nonce || !form.get('code_verifier')) {
        return void reply(400, { error: 'invalid_grant' });
      }
      this.#nonces.delete(form.get('code')!);
      return void reply(200, this.#tokens(nonce));
    }
    await new Promise((resolve) => setTimeout(resolve, 30));
    if (!this.#valid.delete(form.get('refresh_token')!)) {
      this.revoke();
      return void reply(400, { error: 'invalid_grant' });
    }
    this.renewals++;
    reply(200, this.#tokens());
  }

  #tokens(nonce?: string) {
    const now = Math.floor(Date.now() / 1000);
    const common = { iss: this.url, sub: 'user-1', iat: now, exp: now + 300 };
    const refresh = `refresh-${randomUUID()}`;
    this.#valid.add(refresh);
    const access = sign({ ...common, jti: randomUUID(), preferred_username: 'olga', permissions: this.permissions });
    this.issued.push(access, refresh);
    const id = nonce ? { id_token: sign({ ...common, aud: 'web-console', nonce }) } : {};
    return {
      access_token: access,
      token_type: 'Bearer',
      expires_in: this.accessSeconds,
      refresh_token: refresh,
      refresh_expires_in: 1800,
      ...id,
    };
  }
}

function sign(claims: object): string {
  const text = [{ alg: 'RS256', kid: 'k' }, claims]
    .map((part) => Buffer.from(JSON.stringify(part)).toString('base64url'))
    .join('.');
  return `${text}.${createSign('RSA-SHA256').update(text).sign(privateKey, 'base64url')}`;
}

export interface Received {
  method: string;
  url: string;
  headers: IncomingMessage['headers'];
  body: string;
}

/** Una consola real, en un puerto real, con un gateway y un servidor de identidad falsos. */
export class Bench {
  readonly identity = new FakeIdentity();
  readonly received: Received[] = [];
  gateway: (request: Received, response: ServerResponse) => void = (_request, response) =>
    response.writeHead(200, { 'content-type': 'application/json' }).end('{"items":[]}');
  url = '';
  now = 0; // Se suma al reloj real.
  console!: Console;

  async start(options: { gatewayUrl?: string; heartbeatMs?: number; batchMs?: number } = {}): Promise<this> {
    await this.identity.start();
    const gatewayUrl =
      options.gatewayUrl ??
      (await start(async (request, response) => {
        const one = { method: request.method!, url: request.url!, headers: request.headers, body: await body(request) };
        this.received.push(one);
        this.gateway(one, response);
      }));
    const pagesDirectory = await mkdtemp(path.join(tmpdir(), 'eirp-pages-'));
    await writeFile(
      path.join(pagesDirectory, 'index.html'),
      '<html><head><style>a{}</style></head><body><app-root></app-root><script src="main-AB12.js" type="module"></script></body></html>',
    );
    await writeFile(path.join(pagesDirectory, 'main-AB12.js'), 'code()');
    // El puerto se necesita antes de crear la consola: su dirección forma parte de su configuración.
    const probe = createServer().listen(0, '127.0.0.1');
    await once(probe, 'listening');
    const { port } = probe.address() as AddressInfo;
    probe.close();
    this.url = `http://localhost:${port}`;
    this.console = await createConsole(
      { publicUrl: this.url, gatewayUrl, grafanaUrl: 'http://grafana', pagesDirectory, now: () => Date.now() + this.now, ...options },
      keycloak({ issuer: this.identity.url, identityUrl: this.identity.url, clientSecret: 's', publicUrl: this.url }),
    );
    await this.console.http.listen({ port, host: '127.0.0.1' });
    return this;
  }

  async stop(): Promise<void> {
    await this.console.http.close();
  }

  browser(): Browser {
    return new Browser(this);
  }
}

/** Guarda cookies y añade lo que añade la página de la consola. Anota todo lo que recibe. */
export class Browser {
  readonly cookies = new Map<string, string>();
  readonly seen: string[] = [];
  readonly #bench: Bench;

  constructor(bench: Bench) {
    this.#bench = bench;
  }

  async get(url: string, headers: Record<string, string> = { 'x-eirp-console': '1' }): Promise<Response> {
    return this.send('GET', url, undefined, headers);
  }

  async post(url: string, content: object = {}, headers?: Record<string, string>): Promise<Response> {
    return this.send('POST', url, content, headers ?? { 'x-eirp-console': '1', origin: this.#bench.url });
  }

  async send(method: string, url: string, content: object | undefined, headers: Record<string, string>): Promise<Response> {
    const response = await fetch(new URL(url, this.#bench.url), {
      method,
      headers: { cookie: this.cookie, ...(content ? { 'content-type': 'application/json' } : {}), ...headers },
      ...(content ? { body: JSON.stringify(content) } : {}),
      redirect: 'manual',
    });
    for (const line of response.headers.getSetCookie()) {
      const [pair] = line.split(';');
      const [name, value] = pair!.split(/=(.*)/s);
      if (/max-age=0|expires=thu, 01 jan 1970/i.test(line)) {
        this.cookies.delete(name!);
      } else {
        this.cookies.set(name!, value!);
      }
    }
    this.seen.push(JSON.stringify([...response.headers]), await response.clone().text());
    return response;
  }

  get cookie(): string {
    return [...this.cookies].map(([name, value]) => `${name}=${value}`).join('; ');
  }

  async login(returnTo = '/'): Promise<Response> {
    const leaving = await this.get(`/auth/login?returnTo=${encodeURIComponent(returnTo)}`, {});
    return this.get(this.#bench.identity.approve(leaving.headers.get('location')!).href, {});
  }

  async live(headers: Record<string, string> = { origin: this.#bench.url }): Promise<LiveClient> {
    const client = new LiveClient(this.#bench.url.replace('http', 'ws') + '/live', { cookie: this.cookie, ...headers });
    await client.opened;
    return client;
  }
}

export class LiveClient {
  readonly messages: { type: string; live?: boolean; changes?: { type: string; id?: string }[] }[] = [];
  readonly socket: WebSocket;
  readonly opened: Promise<void>;
  readonly closed: Promise<number>;

  constructor(url: string, headers: Record<string, string>, options: object = {}) {
    this.socket = new WebSocket(url, { headers, ...options });
    this.socket.on('message', (data) => this.messages.push(JSON.parse(String(data))));
    this.opened = new Promise((resolve, reject) => {
      this.socket.once('open', () => resolve());
      this.socket.once('unexpected-response', (_request, response) => reject(new Error(String(response.statusCode))));
      this.socket.once('error', reject);
    });
    this.closed = new Promise((resolve) => this.socket.once('close', resolve));
  }

  get changes(): string[] {
    return this.messages.flatMap(({ changes }) => changes ?? []).map(({ type, id }) => `${type} ${id}`);
  }

  get status(): boolean | undefined {
    return this.messages.filter(({ type }) => type === 'status').at(-1)?.live;
  }
}

export async function until(what: string, condition: () => boolean, limitMs = 3000): Promise<void> {
  const deadline = Date.now() + limitMs;
  while (!condition()) {
    if (Date.now() > deadline) {
      throw new Error(`No se cumplió: ${what}`);
    }
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
}

export const pause = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));
