import type { IncomingHttpHeaders } from 'node:http';

/** Solo un código de la propia página puede añadirla: a otro sitio, el navegador le pediría un permiso que no damos. */
export const CONSOLE_HEADER = 'x-eirp-console';

/**
 * Verdadero si la petición la hizo la página de la consola. SameSite no basta: para el navegador, otra aplicación
 * en otro puerto de localhost es el mismo sitio.
 */
export function comesFromConsole(headers: IncomingHttpHeaders, publicUrl: string): boolean {
  const { origin } = headers;
  const site = headers['sec-fetch-site'];
  return (
    headers[CONSOLE_HEADER] !== undefined &&
    (origin === undefined || origin === publicUrl) &&
    (site === undefined || site === 'same-origin')
  );
}
