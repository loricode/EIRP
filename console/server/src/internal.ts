import { createServer, type Server } from 'node:http';

/** Salud y versión, en un puerto que no se publica y con el mismo formato que los demás servicios. */
export function createInternalServer(version: string): Server {
  const answers: Record<string, object> = {
    '/actuator/health/liveness': { status: 'UP' },
    '/actuator/info': { build: { version } },
  };
  return createServer((request, response) => {
    const answer = answers[request.url ?? ''];
    response.writeHead(answer ? 200 : 404, { 'content-type': 'application/json' });
    response.end(JSON.stringify(answer ?? { status: 404 }));
  });
}
