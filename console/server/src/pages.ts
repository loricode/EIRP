import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import path from 'node:path';

/** La página inicial, con un valor distinto en cada respuesta que autoriza sus propios estilos y código. */
export async function loadPage(directory: string): Promise<() => { html: string; policy: string }> {
  const html = await readFile(path.join(directory, 'index.html'), 'utf8');
  return () => {
    const nonce = randomBytes(16).toString('base64');
    return {
      html: html
        .replace('<app-root', `<app-root ngCspNonce="${nonce}"`)
        .replaceAll(/<(script|style)(?=[\s>])/g, `<$1 nonce="${nonce}"`),
      policy: [
        "default-src 'none'",
        `script-src 'self' 'nonce-${nonce}'`,
        `style-src 'self' 'nonce-${nonce}'`,
        "img-src 'self'",
        "connect-src 'self'",
        "base-uri 'self'",
        "form-action 'none'",
        "frame-ancestors 'none'",
      ].join('; '),
    };
  };
}

export const SECURITY_HEADERS = {
  'x-content-type-options': 'nosniff',
  'referrer-policy': 'same-origin',
  'cross-origin-opener-policy': 'same-origin',
  'cross-origin-resource-policy': 'same-origin',
  'permissions-policy': 'camera=(), microphone=(), geolocation=()',
};

/** Para lo que ocurre antes de que haya aplicación. Sin código ni estilos. */
export function plainPage(title: string, message: string, link: { href: string; text: string }): string {
  return `<!doctype html><html lang="es"><meta charset="utf-8"><title>${title}</title>
<h1>${title}</h1><p>${message}</p><p><a href="${link.href}">${link.text}</a></p></html>`;
}
