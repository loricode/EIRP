import { randomUUID } from 'node:crypto';

const ID = '[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}';
/** Lo único que la consola reenvía. Todo lo demás es 404, aunque la persona tenga permiso para usarlo. */
const ROUTES: Record<string, RegExp[]> = {
  GET: [
    new RegExp(`^/api/v1/incidents(/${ID})?$`),
    new RegExp(`^/api/v1/failures(/${ID})?$`),
    /^\/api\/v1\/catalog\/components(\/[a-z0-9-]+(\/impact)?)?$/,
    /^\/api\/v1\/audit$/,
  ],
  POST: [
    new RegExp(`^/api/v1/incidents/${ID}/(acknowledge|close)$`),
    /^\/api\/v1\/failures\/replays$/,
    new RegExp(`^/api/v1/failures/${ID}/discard$`),
  ],
};
/** El gateway abandona a los 8 s. */
const TIMEOUT_MS = 10_000;

export interface Answer {
  status: number;
  contentType: string;
  retryAfter: string | null;
  correlationId: string;
  body: Buffer;
}

export function isForwarded(method: string, url: string): boolean {
  return ROUTES[method]?.some((route) => route.test(url.split('?', 1)[0]!)) ?? false;
}

/** Reenvía con el token de la persona. De las cabeceras del navegador no pasa ninguna. */
export async function forward(
  gatewayUrl: string,
  request: { method: string; url: string; body?: string },
  token: string,
  log: (message: string, details: object) => void,
): Promise<Answer> {
  const correlationId = randomUUID();
  const { method, url, body } = request;
  try {
    const response = await fetch(gatewayUrl + url, {
      method,
      headers: {
        authorization: `Bearer ${token}`,
        accept: 'application/json',
        'x-correlation-id': correlationId,
        ...(method === 'POST' ? { 'content-type': 'application/json' } : {}),
      },
      ...(method === 'POST' ? { body: body ?? '{}' } : {}),
      redirect: 'manual',
      signal: AbortSignal.timeout(TIMEOUT_MS),
    });
    const answer = {
      status: response.status,
      contentType: response.headers.get('content-type') ?? 'application/json',
      retryAfter: response.headers.get('retry-after'),
      correlationId,
      body: Buffer.from(await response.arrayBuffer()),
    };
    if (response.status >= 500) {
      log('Request failed', { method, route: withoutQuery(url), status: response.status, correlationId });
    }
    if (response.status === 401) {
      // Repetir el inicio de sesión daría el mismo token, y así sin fin.
      log('The gateway rejected a valid session', { correlationId });
      return problem(502, 'token_rejected', 'The gateway rejected the session', correlationId);
    }
    return answer;
  } catch (error) {
    const reached = !isConnectionRefused(error);
    log('Gateway did not answer', { method, route: withoutQuery(url), correlationId, error: describe(error) });
    return reached
      ? problem(504, 'timeout', 'The gateway did not answer, but the operation may have completed', correlationId)
      : problem(503, 'unreachable', 'The gateway is unreachable. The request was not processed', correlationId);
  }
}

export function problem(status: number, reason: string, detail: string, correlationId: string = randomUUID()): Answer {
  return {
    status,
    contentType: 'application/problem+json',
    retryAfter: null,
    correlationId,
    body: Buffer.from(JSON.stringify({ status, reason, detail })),
  };
}

function withoutQuery(url: string): string {
  return url.split('?', 1)[0]!;
}

/** Si ni siquiera hubo conexión, es seguro que no se hizo nada. */
function isConnectionRefused(error: unknown): boolean {
  const code = (error as { cause?: { code?: string } }).cause?.code;
  return code !== undefined && ['ECONNREFUSED', 'ENOTFOUND', 'EAI_AGAIN', 'EHOSTUNREACH', 'UND_ERR_CONNECT_TIMEOUT'].includes(code);
}

function describe(error: unknown): string {
  const cause = (error as { cause?: { code?: string } }).cause?.code;
  return cause ?? (error instanceof Error ? error.name : String(error));
}
