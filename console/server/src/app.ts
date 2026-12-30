import cookies from '@fastify/cookie';
import files from '@fastify/static';
import Fastify, { LogController, type FastifyInstance, type FastifyReply, type FastifyRequest } from 'fastify';
import path from 'node:path';
import type { Config } from './config.ts';
import { forward, isForwarded, problem, type Answer } from './gateway.ts';
import { Rejected, type Identity, type LoginAttempt } from './identity.ts';
import { Live, type LiveOptions } from './live.ts';
import { comesFromConsole } from './origin.ts';
import { loadPage, plainPage, SECURITY_HEADERS } from './pages.ts';
import { SessionEnded, Sessions, type Session } from './sessions.ts';

const SESSION_COOKIE = '__Host-eirp';
/** Una por intento: varias pestañas pueden iniciar sesión a la vez. */
const LOGIN_COOKIE = '__Host-eirp-login-';
const LOGIN_SECONDS = 600;
const MAX_LOGIN_COOKIES = 5;
const MAX_BODY_BYTES = 64 * 1024;

export interface Console {
  http: FastifyInstance;
  sessions: Sessions;
  live: Live;
}

type Settings = Pick<Config, 'publicUrl' | 'gatewayUrl' | 'grafanaUrl' | 'pagesDirectory'> &
  Pick<LiveOptions, 'heartbeatMs' | 'batchMs'> & { log?: boolean; now?: () => number };

export async function createConsole(settings: Settings, identity: Identity): Promise<Console> {
  const { publicUrl } = settings;
  const http = Fastify({
    bodyLimit: MAX_BODY_BYTES,
    // Las direcciones de vuelta del inicio de sesión contienen códigos: no se registran las peticiones.
    logController: new LogController({ disableRequestLogging: true }),
    logger: settings.log ?? false,
  });
  const sessions = new Sessions(identity, settings.now);
  const live = new Live({
    ...settings,
    sessions,
    sessionOf: (request) => sessions.find(http.parseCookie(request.headers.cookie ?? '')[SESSION_COOKIE]),
  });
  sessions.onEnd = (session) => live.ended(session);
  live.attach(http.server);
  // Antes de cerrar el servidor, que espera a que terminen sus conexiones.
  http.addHook('preClose', async () => {
    live.close();
    sessions.close();
  });

  await http.register(cookies);
  http.addHook('onSend', async (_request, reply) => {
    reply.headers(SECURITY_HEADERS);
  });
  // El cuerpo se reenvía tal cual: quien lo valida es el servicio.
  http.removeAllContentTypeParsers();
  http.addContentTypeParser('application/json', { parseAs: 'string' }, (_request, body, done) => done(null, body));

  const sessionOf = (request: FastifyRequest): Session | undefined => sessions.find(request.cookies[SESSION_COOKIE]);
  const cookie = { path: '/', secure: true, httpOnly: true } as const;

  http.get<{ Querystring: { returnTo?: string } }>('/auth/login', async (request, reply) => {
    const { url, attempt } = await identity.startLogin();
    // Las de intentos abandonados. Si se acumularan, el navegador enviaría cabeceras demasiado grandes.
    const old = Object.keys(request.cookies).filter((name) => name.startsWith(LOGIN_COOKIE));
    old.slice(0, Math.max(0, old.length - MAX_LOGIN_COOKIES + 1)).forEach((name) => reply.clearCookie(name, cookie));
    const value = JSON.stringify({ ...attempt, returnTo: request.query.returnTo });
    return reply
      .setCookie(LOGIN_COOKIE + attempt.state, Buffer.from(value).toString('base64url'), {
        ...cookie,
        sameSite: 'lax', // Se vuelve desde otro sitio.
        maxAge: LOGIN_SECONDS,
      })
      .header('cache-control', 'no-store')
      .redirect(url.href);
  });

  http.get<{ Querystring: { state?: string } }>('/auth/callback', async (request, reply) => {
    reply.header('cache-control', 'no-store');
    const name = LOGIN_COOKIE + String(request.query.state);
    const attempt = readAttempt(request.cookies[name]);
    if (!attempt) {
      return failedLogin(reply, 400, 'Esta respuesta no corresponde a ningún inicio de sesión de este navegador.');
    }
    reply.clearCookie(name, cookie);
    try {
      const tokens = await identity.finishLogin(new URL(request.url, publicUrl), attempt);
      const previous = sessionOf(request);
      if (previous) {
        sessions.discard(previous);
      }
      return reply
        .setCookie(SESSION_COOKIE, sessions.create(tokens).id, { ...cookie, sameSite: 'strict' })
        .redirect(localPath(attempt.returnTo, publicUrl));
    } catch (error) {
      request.log.warn({ error: String(error) }, 'Login failed');
      return error instanceof Rejected
        ? failedLogin(reply, 400, 'El servidor de identidad no aceptó el inicio de sesión.')
        : failedLogin(reply, 503, 'El servidor de identidad no responde.');
    }
  });

  /** Todo lo que sigue exige que la petición la haga la propia página. */
  const protect = async (request: FastifyRequest, reply: FastifyReply) => {
    if (!comesFromConsole(request.headers, publicUrl)) {
      return send(reply, problem(403, 'foreign_origin', 'The request does not come from the console'));
    }
  };

  const withToken = async (
    request: FastifyRequest,
    reply: FastifyReply,
    action: (session: Session, token: string) => Promise<Answer> | Answer,
  ) => {
    const session = sessionOf(request);
    try {
      if (!session) {
        throw new SessionEnded();
      }
      return send(reply, await action(session, await sessions.accessToken(session)));
    } catch (error) {
      if (error instanceof SessionEnded) {
        reply.clearCookie(SESSION_COOKIE, cookie);
        return send(reply, problem(401, 'no_session', 'There is no session'));
      }
      request.log.warn({ error: String(error) }, 'Session not renewed');
      return send(reply, problem(503, 'identity_unavailable', 'The identity server does not answer. Nothing was processed'));
    }
  };

  http.get('/session', { onRequest: protect }, (request, reply) =>
    withToken(request, reply, ({ user }) => ({
      ...problem(200, '', ''),
      contentType: 'application/json',
      body: Buffer.from(JSON.stringify({ ...user, grafanaUrl: settings.grafanaUrl })),
    })),
  );

  http.post('/auth/logout', { onRequest: protect }, async (request, reply) => {
    const session = sessionOf(request);
    const complete = session ? await sessions.end(session) : true;
    return reply.clearCookie(SESSION_COOKIE, cookie).header('cache-control', 'no-store').send({ complete });
  });

  http.route({
    method: ['GET', 'POST'],
    url: '/api/*',
    onRequest: protect,
    handler: (request, reply) => {
      const { method, url } = request;
      if (!isForwarded(method, url)) {
        return send(reply, problem(404, 'unknown_route', 'The console does not offer this operation'));
      }
      const body = typeof request.body === 'string' ? request.body : undefined;
      return withToken(request, reply, (_session, token) =>
        forward(settings.gatewayUrl, { method, url, ...(body === undefined ? {} : { body }) }, token, (message, details) =>
          request.log.warn(details, message),
        ),
      );
    },
  });

  const page = await loadPage(settings.pagesDirectory);
  await http.register(files, {
    root: path.resolve(settings.pagesDirectory),
    index: false,
    // El nombre de cada archivo cambia con su contenido.
    maxAge: '1y',
    immutable: true,
    wildcard: false,
    globIgnore: ['**/index.html'],
  });
  http.setNotFoundHandler((request, reply) => {
    const isPage = request.method === 'GET' && !/^\/(api|auth|internal|actuator|live)(\/|$)|\.\w+$/.test(request.url.split('?', 1)[0]!);
    if (!isPage) {
      return send(reply, problem(404, 'not_found', 'Not found'));
    }
    const { html, policy } = page();
    return reply
      .type('text/html; charset=utf-8')
      .headers({ 'content-security-policy': policy, 'cache-control': 'no-store' })
      .send(html);
  });
  http.setErrorHandler((error: Error & { statusCode?: number }, request, reply) => {
    const status = error.statusCode ?? 500;
    const answer = problem(status, 'console_error', status < 500 ? error.message : 'Unexpected error in the console');
    if (status >= 500) {
      request.log.error({ error: error.stack, correlationId: answer.correlationId }, 'Unexpected error');
    }
    return send(reply, answer);
  });
  return { http, sessions, live };
}

function send(reply: FastifyReply, answer: Answer): FastifyReply {
  if (answer.retryAfter) {
    reply.header('retry-after', answer.retryAfter);
  }
  return reply
    .code(answer.status)
    .headers({
      'content-type': answer.contentType,
      'x-correlation-id': answer.correlationId,
      'cache-control': 'no-store',
      'content-security-policy': "default-src 'none'; frame-ancestors 'none'",
    })
    .send(answer.body);
}

function failedLogin(reply: FastifyReply, status: number, message: string): FastifyReply {
  return reply
    .code(status)
    .type('text/html; charset=utf-8')
    .header('content-security-policy', "default-src 'none'; frame-ancestors 'none'")
    .send(plainPage('No se pudo iniciar sesión', message, { href: '/auth/login', text: 'Intentarlo de nuevo' }));
}

/** La cookie es de quien la envía: lo peor que puede conseguir alterándola es que falle su propio inicio. */
function readAttempt(value: string | undefined): (LoginAttempt & { returnTo?: string }) | null {
  try {
    const attempt = JSON.parse(Buffer.from(value ?? '', 'base64url').toString()) as LoginAttempt;
    return typeof attempt.state === 'string' && typeof attempt.nonce === 'string' && typeof attempt.verifier === 'string'
      ? attempt
      : null;
  } catch {
    return null;
  }
}

/** Solo páginas de la consola. Resolverla descarta también variantes como «//otro.sitio» o «/\otro.sitio». */
export function localPath(returnTo: unknown, publicUrl: string): string {
  try {
    const url = new URL(String(returnTo ?? '/'), publicUrl);
    return url.origin === new URL(publicUrl).origin && !url.pathname.startsWith('/auth/')
      ? url.pathname + url.search
      : '/';
  } catch {
    return '/';
  }
}
