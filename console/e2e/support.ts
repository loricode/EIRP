import { execFile } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import path from 'node:path';
import { promisify } from 'node:util';
import { chromium, type Browser, type Page } from 'playwright-core';

const run = promisify(execFile);
const ROOT = path.resolve(import.meta.dirname, '../..');
export const CONSOLE = `http://localhost:${process.env['CONSOLE_PORT']}`;
const RABBIT = `http://127.0.0.1:${process.env['RABBITMQ_UI_PORT']}`;

export async function compose(...args: string[]): Promise<void> {
  await run('docker', ['compose', '-p', 'eirp-failure', '-f', 'compose.yaml', '-f', 'compose.debug.yaml', ...args], { cwd: ROOT });
}

/** Un evento que agotó sus reintentos. Devuelve su identificador. */
export async function deadLetter(options: { customer?: string; trace?: string; reason?: string } = {}): Promise<string> {
  const eventId = randomUUID();
  const payload = JSON.stringify({
    eventId, eventType: 'OrderAccepted', schemaVersion: 1, occurredAt: '2026-12-30T10:00:00Z', correlationId: 'console-test',
    data: { orderId: randomUUID(), customerId: options.customer ?? 'FAILURE-TEST', lines: [{ sku: 'KEYBOARD-01', quantity: 1 }] },
  });
  const user = Buffer.from(`${process.env['RABBITMQ_USER']}:${process.env['RABBITMQ_PASSWORD']}`).toString('base64');
  const response = await fetch(`${RABBIT}/api/exchanges/%2F/amq.default/publish`, {
    method: 'POST',
    headers: { authorization: `Basic ${user}`, 'content-type': 'application/json' },
    body: JSON.stringify({
      routing_key: 'order-events.dlq', payload, payload_encoding: 'string',
      properties: {
        delivery_mode: 2, message_id: eventId, content_type: 'application/json',
        headers: {
          'x-eirp-attempts': 4, 'x-eirp-reason': options.reason ?? 'simulated',
          ...(options.trace ? { traceparent: `00-${options.trace}-00f067aa0ba902b7-01` } : {}),
        },
      },
    }),
  });
  if (!((await response.json()) as { routed: boolean }).routed) {
    throw new Error('La DLQ no recibió el mensaje');
  }
  return eventId;
}

export class Bench {
  readonly #browser: Browser;
  private constructor(browser: Browser) {
    this.#browser = browser;
  }

  static async open(): Promise<Bench> {
    return new Bench(await chromium.launch({ channel: process.env['BROWSER_CHANNEL'] ?? 'msedge' }));
  }

  /** Lo que se veía en cada página, para entender un fallo. */
  async describe(): Promise<void> {
    for (const page of this.#browser.contexts().flatMap((context) => context.pages())) {
      const text = await page.locator('body').innerText({ timeout: 1000 }).catch(() => '');
      say(`En ${page.url().split('?')[0]}: ${text.replaceAll(/\s+/g, ' ').slice(0, 400)}`);
    }
  }

  close(): Promise<void> {
    return this.#browser.close();
  }

  /** Otra persona, con su propio navegador. */
  async as(user: string, target = '/', options: { colorScheme?: 'light' | 'dark' } = {}): Promise<Page> {
    const context = await this.#browser.newContext({ locale: 'es-ES', viewport: { width: 1280, height: 900 }, ...options });
    context.setDefaultTimeout(15_000);
    const page = await context.newPage();
    await page.goto(CONSOLE + target);
    await identify(page, user);
    return page;
  }
}

async function identify(page: Page, user: string): Promise<void> {
  await page.fill('#username', user);
  await page.fill('#password', process.env['DEMO_USER_PASSWORD']!);
  await page.click('#kc-login');
  await page.waitForURL(`${CONSOLE}/**`);
  await page.waitForSelector('main h1');
}

/** Lo que haría la propia página: con su cookie y su cabecera. */
export function api<T>(page: Page, url: string, body?: object): Promise<{ status: number; body: T }> {
  return page.evaluate(
    async ([address, content]) => {
      const response = await fetch(address, {
        method: content ? 'POST' : 'GET',
        headers: { 'X-EIRP-Console': '1', 'Content-Type': 'application/json' },
        ...(content ? { body: JSON.stringify(content) } : {}),
      });
      return { status: response.status, body: await response.json().catch(() => null) };
    },
    [url, body] as const,
  );
}

export function expect(actual: unknown, expected: unknown, what: string): void {
  const [got, wanted] = [JSON.stringify(actual), JSON.stringify(expected)];
  if (got !== wanted) {
    throw new Error(`${what}: se esperaba ${wanted} y se obtuvo ${got}`);
  }
  say(`${what}: ${got}`);
}

export const say = (text: string) => console.log(`    ${text}`);
export const pause = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/** Segundos hasta que se cumple. */
export async function until(what: string, condition: () => Promise<boolean>, limitSeconds: number): Promise<number> {
  const started = performance.now();
  for (;;) {
    const elapsed = (performance.now() - started) / 1000;
    if (await condition().catch(() => false)) {
      say(`${what}: ${elapsed.toFixed(1)} s`);
      return elapsed;
    }
    if (elapsed > limitSeconds) {
      throw new Error(`No se cumplió en ${limitSeconds} s: ${what}`);
    }
    await pause(50);
  }
}

export const shows = (page: Page, text: string | RegExp, scope = 'body') => async () =>
  page.locator(scope).filter({ hasText: text }).first().isVisible();
