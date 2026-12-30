import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import type { AddressInfo } from 'node:net';
import type { Page } from 'playwright-core';
import { api, Bench, compose, CONSOLE, deadLetter, expect, pause, say, shows, until } from './support.ts';

interface Row { id: string; component: string; state: string; eventId: string }
type Rows = { items: Row[] };

const failureOf = async (page: Page, eventId: string): Promise<Row> => {
  let found: Row | undefined;
  await until('fallo registrado', async () => {
    found = (await api<Rows>(page, '/api/v1/failures?limit=100')).body.items.find((one) => one.eventId === eventId);
    return found !== undefined;
  }, 20);
  return found!;
};

/** Avanza con el tabulador hasta un elemento, como quien no usa el ratón. */
const tabTo = async (page: Page, name: string) => {
  for (let i = 0; i < 60; i++) {
    await page.keyboard.press('Tab');
    const text = await page.evaluate(() => {
      const focused = document.activeElement;
      return (focused?.getAttribute('aria-label') ?? focused?.textContent ?? '').trim();
    });
    if (text === name) {
      return;
    }
  }
  throw new Error(`No se llega con el teclado a «${name}»`);
};
const focused = (page: Page) => page.evaluate(() => document.activeElement?.textContent?.trim() ?? '');

const SCENARIOS: Record<string, (bench: Bench) => Promise<void>> = {
  async recovery(bench) {
    const trace = '4bf92f3577b34da6a3ce929d0e0e4736';
    const page = await bench.as('operator', '/failures?state=OPEN');
    const other = await bench.as('viewer', '/');
    await until('avisos en directo', shows(page, 'En directo'), 10);
    await until('avisos en directo en la otra', shows(other, 'En directo'), 10);
    const event = await deadLetter({ trace });
    await until('de la DLQ a la pantalla', async () => (await page.locator('tbody tr').count()) === 1, 5);
    await until('y a la de otra persona', shows(other, '1 evento agotó', '#pending ~ p'), 5);
    const failure = await failureOf(page, event);

    await page.click('nav >> text=Incidentes');
    await page.waitForURL('**/incidents');
    await page.selectOption('main:has(h1:text-is("Incidentes")) #state-filter', 'OPEN');
    await until('incidente en la lista, sin recargar', shows(page, 'event-processor', 'tbody'), 90);
    await other.click('nav >> text=Incidentes');
    await until('y en la de la otra persona', shows(other, /event-processor.*Abierto/s, 'tbody tr'), 5);
    await page.click('tbody >> text=event-processor');
    await page.click('text=Hacerme cargo');
    const seen = await until('de una persona a otra', shows(other, /event-processor.*Atendido.*operator/s, 'tbody tr'), 5);
    expect(seen < 3, true, 'en menos de 3 s');

    await page.click('text=Fallos pendientes de decisión');
    await page.click(`tbody >> text=${failure.id.slice(0, 8)}`);
    expect(await page.locator('text=Traza en la que falló').getAttribute('href').then((href) => href!.includes(trace)), true, 'enlace a su traza');
    expect(await page.locator('text=Incidentes de event-processor').count(), 1, 'enlace a los incidentes');

    // El reproceso, solo con el teclado.
    await page.locator('h1').focus();
    await tabTo(page, 'Reprocesar');
    await page.keyboard.press('Enter');
    expect(await page.evaluate(() => document.activeElement?.id), 'decision-text', 'el cuadro se abre sobre');
    await page.keyboard.press('Escape');
    await until('al cancelar, el foco vuelve al botón', async () => (await focused(page)) === 'Reprocesar', 2);
    await page.keyboard.press('Enter');
    await page.keyboard.type('Corregido desde la consola');
    await tabTo(page, 'Reprocesar');
    await page.keyboard.press('Enter');
    await until('reproceso resuelto en pantalla', shows(page, 'Resuelto', '.states'), 30);
    expect(await page.locator('text=Procesado: se reservó el inventario').count() > 0, true, 'resultado visible');
    await until('sin el botón, el foco va al título', async () => (await focused(page)).startsWith('Fallo'), 2);

    await page.click('text=Incidentes de event-processor');
    await page.click('tbody tr:first-child a');
    await until('incidente recuperado en pantalla', shows(page, 'Recuperado', '.states'), 200);
    await page.click('text=Cerrar con su causa');
    await page.click('dialog >> button[type=submit]');
    await until('exige la causa', shows(page, 'Es obligatorio', '#decision-help'), 2);
    await page.fill('#decision-text', 'Prueba <b>de</b> extremo a extremo');
    await page.click('dialog >> button[type=submit]');
    await until('cerrado', shows(page, 'Cerrado', '.states'), 10);
    expect(await page.locator('dd:has-text("Prueba <b>de</b> extremo a extremo")').count(), 1, 'causa visible, como texto');
  },

  async partial(bench) {
    const page = await bench.as('operator', '/failures?state=OPEN');
    const events = await Promise.all([deadLetter(), deadLetter(), deadLetter()]);
    await until('tres fallos', async () => (await page.locator('tbody tr').count()) === 3, 15);
    const rows = await Promise.all(events.map((event) => failureOf(page, event)));
    for (const { id } of rows) {
      await page.check(`[aria-label="Seleccionar ${id.slice(0, 8)}"]`);
    }
    const late = await deadLetter();
    await until('llega otro', async () => (await page.locator('tbody tr').count()) === 4, 15);
    expect(await page.locator('tbody input:checked').count(), 3, 'la selección se conserva');
    await page.click('text=Reprocesar los seleccionados');
    await page.fill('#decision-text', 'medio escr');
    expect((await api(page, `/api/v1/failures/${rows[0]!.id}/discard`, { reason: 'Otro se adelantó' })).status, 200, 'otra persona descarta uno');
    await until('la lista cambia detrás', async () => (await page.locator('tbody tr').count()) === 3, 10);
    expect(await page.inputValue('#decision-text'), 'medio escr', 'el texto se conserva');
    await page.click('dialog >> button[type=submit]');
    await page.waitForSelector('text=2 de 3 reprocesos aceptados');
    expect(await page.locator('li:has-text("rechazado, ya estaba descartado")').count(), 1, 'motivo del rechazado');

    // Un cambio ajeno mientras se decide sobre uno solo.
    const { id } = await failureOf(page, late);
    await page.goto(`${CONSOLE}/failures/${id}`);
    await page.click('text=Descartar');
    await page.fill('#decision-text', 'Mi motivo');
    const second = await bench.as('operator', `/failures/${id}`);
    await second.click('text=Descartar');
    await second.fill('#decision-text', 'Demasiado tarde');
    await page.click('dialog >> button[type=submit]');
    await page.waitForSelector('text=Fallo descartado.');
    // El envío que habría salido un instante antes de llegar el aviso.
    expect((await api(second, `/api/v1/failures/${id}/discard`, { reason: 'x' })).status, 409, 'segunda decisión');
    await until('el cuadro del segundo se bloquea', async () => second.locator('dialog >> button[type=submit]').isDisabled(), 10);
    expect(await second.inputValue('#decision-text'), 'Demasiado tarde', 'conserva su texto');
  },

  async roles(bench) {
    const event = await deadLetter({ customer: 'SECRETO-1' });
    const viewer = await bench.as('viewer', '/failures');
    expect(new URL(viewer.url()).pathname, '/failures', 'tras identificarse vuelve a');
    const { id } = await failureOf(viewer, event);
    await viewer.goto(`${CONSOLE}/failures/${id}`);
    await viewer.waitForSelector('text=El mensaje original solo lo ven los operadores');
    expect(await viewer.locator('main button').count(), 0, 'botones para un lector');
    expect((await viewer.content()).includes('SECRETO-1'), false, 'mensaje original para un lector');
    expect((await api(viewer, `/api/v1/failures/${id}/discard`, { reason: 'x' })).status, 403, 'si fuerza la petición');
    await viewer.goto(`${CONSOLE}/audit`);
    await viewer.waitForSelector('text=No tienes acceso a esta sección');

    const received: string[] = [];
    const auditor = await bench.as('auditor');
    auditor.on('response', async (response) => {
      if (response.url().startsWith(CONSOLE)) {
        received.push(JSON.stringify(await response.allHeaders()), await response.text().catch(() => ''));
      }
    });
    expect(new URL(auditor.url()).pathname, '/audit', 'el auditor empieza en');
    expect(await auditor.locator('nav[aria-label=Secciones] a').allTextContents().then((all) => all.map((one) => one.trim())), ['Auditoría'], 'sus secciones');
    await auditor.reload();
    await auditor.waitForSelector('main h1');
    await pause(500);
    const local = await auditor.evaluate(() => JSON.stringify([document.cookie, { ...localStorage }, { ...sessionStorage }]));
    const everything = [...received, local].join('\n');
    expect(received.length > 6, true, `respuestas revisadas (${received.length / 2})`);
    expect(/eyJ[\w-]{10,}\.[\w-]{10,}\./.test(everything), false, 'algún token en el navegador');
    const cookie = (await auditor.context().cookies(CONSOLE)).find(({ name }) => name === '__Host-eirp')!;
    expect(everything.includes(cookie.value), false, 'identificador de la sesión al alcance de la página');

    await auditor.click('text=Cerrar sesión');
    await auditor.waitForSelector('text=Sesión cerrada');
    await auditor.context().addCookies([cookie]);
    const old = await auditor.evaluate(() => fetch('/session', { headers: { 'X-EIRP-Console': '1' } }).then(({ status }) => status));
    expect(old, 401, 'con la cookie anterior');
    await auditor.click('text=Volver a entrar');
    await auditor.waitForSelector('#password');
    say('volver a entrar exige identificarse');
  },

  async attacks(bench) {
    const event = await deadLetter({ customer: '<img src=x onerror="window.hacked=1"><script>window.hacked=1</script>', reason: '<script>window.hacked=1</script>' });
    const page = await bench.as('operator', '/failures');
    const { id } = await failureOf(page, event);
    await page.goto(`${CONSOLE}/failures/${id}`);
    await page.waitForSelector('pre >> text=onerror');
    expect(await page.locator('main a:has-text("Traza")').count(), 0, 'enlace a una traza que no se conoce');
    await page.waitForSelector('text=No se conoce la traza en la que falló');
    const injected = await page.evaluate(() => {
      const script = document.createElement('script');
      script.textContent = 'window.hacked = 1';
      document.body.append(script);
      const image = document.createElement('div');
      image.innerHTML = '<img src="x" onerror="window.hacked=1">';
      document.body.append(image);
      return new Promise((resolve) => setTimeout(() => resolve((window as { hacked?: number }).hacked ?? null), 500));
    });
    expect(injected, null, 'código insertado que se ejecutó');

    // Otra aplicación en otro puerto de localhost: para el navegador, el mismo sitio.
    const evil = createServer((_request, response) => response.setHeader('content-type', 'text/html').end('<h1>premio</h1><iframe></iframe>'));
    await new Promise<void>((resolve) => evil.listen(0, 'localhost', resolve));
    const foreign = await page.context().newPage();
    await foreign.goto(`http://localhost:${(evil.address() as AddressInfo).port}/`);
    const outcome = await foreign.evaluate(async ([target, failure]) => {
      const url = `${target}/api/v1/failures/${failure}/discard`;
      const attempt = (options: RequestInit) =>
        fetch(url, { method: 'POST', credentials: 'include', body: '{"reason":"robado"}', ...options }).then(() => 'enviada', () => 'bloqueada');
      const simple = await attempt({ mode: 'no-cors' }); // Podría salir; nunca se puede leer.
      const withHeader = await attempt({ headers: { 'X-EIRP-Console': '1', 'Content-Type': 'application/json' } });
      const socket = await new Promise((resolve) => {
        const live = new WebSocket(`${target!.replace('http', 'ws')}/live`);
        live.onopen = () => resolve('abierta');
        live.onerror = () => resolve('rechazada');
      });
      const frame = document.querySelector('iframe')!;
      frame.src = target!;
      await new Promise((resolve) => (frame.onload = resolve));
      return { simple, withHeader, socket };
    }, [CONSOLE, id]);
    expect(outcome, { simple: 'bloqueada', withHeader: 'bloqueada', socket: 'rechazada' }, 'desde otra página');
    expect(foreign.frames()[1]!.url(), 'chrome-error://chromewebdata/', 'consola incrustada en otra página');
    // Un formulario no necesita permiso para enviarse, y su respuesta sí se ve.
    const [answer] = await Promise.all([
      foreign.waitForResponse((response) => response.url().endsWith('/discard')),
      foreign.evaluate(([target, failure]) => {
        const form = document.body.appendChild(document.createElement('form'));
        form.method = 'post';
        form.action = `${target}/api/v1/failures/${failure}/discard`;
        form.submit();
      }, [CONSOLE, id]),
    ]);
    expect(answer.status(), 403, 'formulario enviado desde otra página');
    expect((await api<{ failure: Row }>(page, `/api/v1/failures/${id}`)).body.failure.state, 'OPEN', 'el fallo sigue');
    evil.close();
  },

  async broker(bench) {
    const page = await bench.as('operator', '/incidents?state=OPEN');
    const other = await bench.as('viewer', '/incidents');
    await until('en directo', shows(other, 'En directo'), 15);
    await compose('kill', 'rabbitmq');
    await until('sin mensajería, la consola lo indica', shows(other, 'Sin avisos'), 20);
    await until('incidente de RabbitMQ, sin avisos', shows(page, 'rabbitmq', 'tbody'), 100);
    await until('se anuncia a los lectores de pantalla', shows(page, 'Incidente crítico en rabbitmq', '[aria-live=polite].hidden'), 15);
    expect(await page.evaluate(() => document.activeElement?.tagName), 'BODY', 'sin mover el foco de');
    await page.click('tbody >> text=rabbitmq');
    await page.click('text=Hacerme cargo');
    await page.waitForSelector('text=Te has hecho cargo');
    const seen = await until('la otra persona lo ve', shows(other, /rabbitmq.*Atendido.*operator/s, 'tbody tr'), 20);
    expect(seen <= 15, true, 'en 15 s como máximo');
    await compose('start', 'rabbitmq');
    await until('vuelven los avisos', shows(other, 'En directo'), 60);

    await compose('pause', 'web-console');
    const noticed = await until('consola congelada, detectada', shows(other, 'Sin avisos'), 60);
    expect(noticed <= 45, true, 'en 45 s como máximo');
    await compose('unpause', 'web-console');
    await until('reconectada', shows(other, 'En directo'), 45);

    await compose('restart', 'web-console');
    await until('tras reiniciar, entra sin pedir la contraseña', async () => (await shows(other, 'En directo')()) && other.url().endsWith('/incidents'), 60);
  },

  async operations(bench) {
    const event = await deadLetter();
    const page = await bench.as('operator', '/failures?state=OPEN');
    const { id } = await failureOf(page, event);
    await page.waitForSelector(`tbody >> text=${id.slice(0, 8)}`);
    await compose('kill', 'operations-service');
    await until('datos marcados como no actualizados', shows(page, 'Datos no actualizados'), 75);
    expect(await page.locator('tbody tr').count(), 1, 'y siguen a la vista');
    await page.click('nav >> text=Incidentes');
    await until('primera carga con error', shows(page, 'No se pudo consultar', 'main'), 20);
    expect(await page.locator('text=Ningún incidente').count(), 0, 'parece una lista vacía');
    const reference = await page.locator('main code').first().textContent();
    say(`identificador de la petición: ${reference}`);
    await page.goBack();
    await compose('start', 'operations-service');
    await until('se actualiza sola al volver', async () => (await page.locator('tbody tr').count()) === 1 && (await page.locator('.note').count()) === 0, 120);

    // La respuesta de una decisión no llega.
    await page.click(`text=${id.slice(0, 8)}`);
    await page.click('text=Descartar');
    await page.fill('#decision-text', 'Una sola vez');
    let sent = 0;
    page.on('request', (request) => request.url().endsWith('/discard') && sent++);
    await compose('pause', 'operations-service');
    await page.click('dialog >> button[type=submit]');
    await until('no se sabe si se aplicó', shows(page, 'No se sabe si se aplicó', 'dialog'), 20);
    expect(await page.locator('dialog >> button[type=submit]').isDisabled(), true, 'repetir está bloqueado');
    await compose('unpause', 'operations-service');
    await until('muestra el estado actual', shows(page, /Estado actual: (descartado|pendiente)/, 'dialog'), 45);
    await until('se aplicó, una vez', shows(page, 'Estado actual: descartado', 'dialog'), 20);
    expect(sent, 1, 'envíos');
    await pause(5_000);
    const auditor = await bench.as('auditor', `/audit?failureId=${id}`);
    await auditor.waitForSelector('tbody tr');
    expect(await auditor.locator('tbody tr').count(), 1, 'decisiones auditadas');
  },

  /** run.py reduce antes la duración de los accesos a 30 s. */
  async identity(bench) {
    await deadLetter();
    const page = await bench.as('operator', '/failures?state=OPEN');
    await page.waitForSelector('tbody tr');
    await pause(10_000); // Keycloak guarda las sesiones nuevas con unos segundos de retraso.
    await compose('kill', 'keycloak');
    await until('se nota al caducar el acceso', shows(page, 'El servidor de identidad no responde'), 60);
    expect(await page.locator('tbody tr').count(), 1, 'los datos siguen a la vista');
    await pause(20_000);
    expect(new URL(page.url()).pathname, '/failures', 'sigue en su página');
    await compose('start', 'keycloak');
    await until('se recupera sola, con la misma sesión', async () => (await page.locator('.note').count()) === 0 && (await page.locator('tbody tr').count()) === 1, 90);
    await until('y vuelven los avisos', shows(page, 'En directo'), 40);
  },

  async burst(bench) {
    const page = await bench.as('operator', '/failures?state=OPEN');
    await until('en directo', shows(page, 'En directo'), 15);
    const queries: number[] = [];
    page.on('request', (request) => !request.url().includes('limit=100') && request.url().includes('/failures?') && queries.push(performance.now()));
    const started = performance.now();
    const events: string[] = [];
    for (let i = 0; i < 10; i++) {
      events.push(...(await Promise.all(Array.from({ length: 20 }, () => deadLetter()))));
    }
    say(`200 fallos en ${((performance.now() - started) / 1000).toFixed(1)} s`);
    await until('todos registrados', async () => {
      const first = (await api<Rows & { next: number }>(page, '/api/v1/failures?state=OPEN&limit=100')).body;
      const second = (await api<Rows>(page, `/api/v1/failures?state=OPEN&limit=100&before=${first.next}`)).body;
      return first.items.length + second.items.length === 200;
    }, 40);
    await pause(3_000);
    const updates = queries.length;
    const seconds = (performance.now() - started) / 1000;
    const latest = (await api<Rows>(page, '/api/v1/failures?state=OPEN&limit=50')).body.items.map(({ id }) => id.slice(0, 8));
    const visible = await page.locator('tbody tr a code, tbody tr th code').allTextContents();
    expect(JSON.stringify(visible) === JSON.stringify(latest), true, 'la pantalla muestra el resultado final');
    expect(updates > 1 && updates <= seconds + 1, true, `como máximo una actualización por segundo (${updates} en ${seconds.toFixed(0)} s)`);
  },

  async accessibility(bench) {
    const axe = createRequire(import.meta.url).resolve('axe-core/axe.min.js');
    const { readFile } = await import('node:fs/promises');
    const source = await readFile(axe, 'utf8');
    const event = await deadLetter({ trace: '4bf92f3577b34da6a3ce929d0e0e4736' });
    let pages = 0;
    const found: string[] = [];
    const check = async (page: Page, name: string) => {
      // La política de contenido no afecta a lo que evalúa la herramienta de pruebas.
      await page.evaluate(source);
      const rules = await page.evaluate(async () => {
        const { axe } = window as unknown as { axe: typeof import('axe-core') };
        const { violations } = await axe.run(document, { runOnly: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa', 'best-practice'] });
        return violations.map(({ id, nodes }) => `${id}: ${nodes.slice(0, 2).map(({ html }) => html.slice(0, 120)).join(' | ')}`);
      });
      pages++;
      found.push(...rules.map((rule) => `${name} → ${rule}`));
    };
    for (const colorScheme of ['light', 'dark'] as const) {
      const page = await bench.as('operator', '/', { colorScheme });
      const { id } = await failureOf(page, event);
      await until('hay un incidente', async () => (await api<Rows>(page, '/api/v1/incidents?limit=1')).body.items.length > 0, 90);
      const incident = (await api<Rows>(page, '/api/v1/incidents?limit=1')).body.items[0]!.id;
      for (const target of ['/', '/incidents', `/incidents/${incident}`, '/failures', `/failures/${id}`, '/catalog', '/catalog/oracle', '/audit', '/nada']) {
        await page.goto(CONSOLE + target);
        await page.waitForSelector('main h1');
        await page.waitForFunction(() => !document.body.textContent!.includes('Consultando'));
        await check(page, `${colorScheme} ${target}`);
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, `${target} cabe a lo ancho`);
      }
      await page.goto(`${CONSOLE}/failures/${id}`);
      await page.click('text=Reprocesar');
      await page.click('dialog >> button[type=submit]');
      await check(page, `${colorScheme} cuadro de decisión`);
      await page.keyboard.press('Escape');
      await page.setViewportSize({ width: 360, height: 740 });
      for (const target of ['/', `/incidents/${incident}`, `/failures/${id}`]) {
        await page.goto(CONSOLE + target);
        await page.waitForFunction(() => !document.body.textContent!.includes('Consultando'));
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, `${target} cabe en un teléfono`);
      }
      const auditor = await bench.as('auditor', '/audit', { colorScheme });
      await auditor.waitForFunction(() => !document.body.textContent!.includes('Consultando'));
      await check(auditor, `${colorScheme} auditoría`);
    }
    expect(found, [], `incumplimientos en ${pages} páginas`);
  },
};

const name = process.argv[2] ?? '';
const scenario = SCENARIOS[name];
if (!scenario) {
  console.error(`Escenarios: ${Object.keys(SCENARIOS).join(', ')}`);
  process.exit(2);
}
const bench = await Bench.open();
try {
  await scenario(bench);
} catch (error) {
  console.error(`    ${error instanceof Error ? error.message : String(error)}`);
  await bench.describe();
  process.exitCode = 1;
} finally {
  await bench.close();
}
