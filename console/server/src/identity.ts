import * as oidc from 'openid-client';

export interface Tokens {
  access: string;
  refresh: string;
  /** Milisegundos desde 1970. */
  accessExpiresAt: number;
  refreshExpiresAt: number;
  user: User;
}

export interface User {
  name: string;
  permissions: string[];
}

/** Lo que hay que recordar entre salir hacia el servidor de identidad y volver. */
export interface LoginAttempt {
  state: string;
  nonce: string;
  verifier: string;
}

/** El servidor de identidad contestó que no. Repetir no sirve. */
export class Rejected extends Error {}
/** No contestó, o no pudo. Más tarde puede funcionar. */
export class Unavailable extends Error {}

export interface Identity {
  startLogin(): Promise<{ url: URL; attempt: LoginAttempt }>;
  finishLogin(callback: URL, attempt: LoginAttempt): Promise<Tokens>;
  renew(refresh: string): Promise<Tokens>;
  end(refresh: string): Promise<void>;
}

const CLIENT = 'web-console';
const TIMEOUT_SECONDS = 3;

/** Las direcciones se escriben en lugar de descubrirlas: así la consola arranca aunque Keycloak esté caído. */
export function keycloak(options: {
  issuer: string;
  identityUrl: string;
  clientSecret: string;
  publicUrl: string;
}): Identity {
  const visible = `${options.issuer}/protocol/openid-connect`;
  const internal = `${options.identityUrl}/protocol/openid-connect`;
  const config = new oidc.Configuration(
    {
      issuer: options.issuer,
      authorization_endpoint: `${visible}/auth`,
      token_endpoint: `${internal}/token`,
      jwks_uri: `${internal}/certs`,
      authorization_response_iss_parameter_supported: true,
      code_challenge_methods_supported: ['S256'],
    },
    CLIENT,
    options.clientSecret,
  );
  config.timeout = TIMEOUT_SECONDS;
  oidc.allowInsecureRequests(config); // La red interna de Compose no tiene HTTPS.
  oidc.enableNonRepudiationChecks(config);

  return {
    async startLogin() {
      const attempt = {
        state: oidc.randomState(),
        nonce: oidc.randomNonce(),
        verifier: oidc.randomPKCECodeVerifier(),
      };
      const url = oidc.buildAuthorizationUrl(config, {
        redirect_uri: `${options.publicUrl}/auth/callback`,
        scope: 'openid',
        state: attempt.state,
        nonce: attempt.nonce,
        code_challenge: await oidc.calculatePKCECodeChallenge(attempt.verifier),
        code_challenge_method: 'S256',
      });
      return { url, attempt };
    },
    finishLogin: (callback, attempt) =>
      asking(() =>
        oidc.authorizationCodeGrant(config, callback, {
          expectedState: attempt.state,
          expectedNonce: attempt.nonce,
          pkceCodeVerifier: attempt.verifier,
          idTokenExpected: true,
        }),
      ).then(toTokens),
    renew: (refresh) => asking(() => oidc.refreshTokenGrant(config, refresh)).then(toTokens),
    async end(refresh) {
      // Se termina de servidor a servidor: hacerlo desde el navegador pondría un token en la dirección.
      const response = await fetch(`${internal}/logout`, {
        method: 'POST',
        body: new URLSearchParams({ client_id: CLIENT, client_secret: options.clientSecret, refresh_token: refresh }),
        signal: AbortSignal.timeout(TIMEOUT_SECONDS * 1000),
      });
      await response.body?.cancel();
      if (!response.ok) {
        throw new Unavailable(`Logout: HTTP ${response.status}`);
      }
    },
  };
}

async function asking<T>(question: () => Promise<T>): Promise<T> {
  try {
    return await question();
  } catch (error) {
    if (error instanceof oidc.AuthorizationResponseError || error instanceof oidc.ResponseBodyError) {
      // Un 5xx con cuerpo JSON también llega aquí: no es un rechazo.
      if (!(error instanceof oidc.ResponseBodyError && error.status >= 500)) {
        throw new Rejected(error.error, { cause: error });
      }
    }
    if (error instanceof oidc.ClientError && INVALID_ANSWERS.has(error.code ?? '')) {
      throw new Rejected(error.message, { cause: error });
    }
    throw new Unavailable(error instanceof Error ? error.message : String(error), { cause: error });
  }
}

/** Respuestas de inicio de sesión que no corresponden a lo que se pidió. */
const INVALID_ANSWERS = new Set([
  'OAUTH_INVALID_RESPONSE',
  'OAUTH_JWT_CLAIM_COMPARISON_FAILED',
  'OAUTH_JWT_TIMESTAMP_CHECK_FAILED',
]);

function toTokens(answer: oidc.TokenEndpointResponse): Tokens {
  const now = Date.now();
  // Llega directamente del servidor de identidad. Quien decide con él, el gateway y los servicios, valida su firma.
  const claims = JSON.parse(Buffer.from(answer.access_token.split('.')[1] ?? '', 'base64url').toString()) as Record<
    string,
    unknown
  >;
  const permissions = claims['permissions'];
  return {
    access: answer.access_token,
    refresh: answer.refresh_token ?? '',
    accessExpiresAt: now + (answer.expires_in ?? 0) * 1000,
    refreshExpiresAt: now + Number(answer['refresh_expires_in'] ?? 0) * 1000,
    user: {
      name: String(claims['preferred_username'] ?? claims['sub'] ?? ''),
      permissions: Array.isArray(permissions) ? permissions.map(String) : [],
    },
  };
}
