/** Todo lo que cambia entre entornos llega por variables. Si falta alguna, el servidor no arranca. */
export interface Config {
  port: number;
  internalPort: number;
  /** La dirección que ve el usuario, sin barra final. */
  publicUrl: string;
  issuer: string;
  /** El mismo servidor de identidad, por la red interna. */
  identityUrl: string;
  clientSecret: string;
  gatewayUrl: string;
  grafanaUrl: string;
  rabbit: { hostname: string; port: number; username: string; password: string };
  telemetryUrl: string | null;
  pagesDirectory: string;
}

export function readConfig(env: NodeJS.ProcessEnv): Config {
  const required = (name: string): string => {
    const value = env[name];
    if (!value) {
      throw new Error(`Falta la variable ${name}`);
    }
    return value;
  };
  return {
    port: Number(env['PORT'] ?? 4200),
    internalPort: Number(env['SERVER_PORT'] ?? 4201),
    publicUrl: required('PUBLIC_URL'),
    issuer: required('TOKEN_ISSUER'),
    identityUrl: required('IDENTITY_URL'),
    clientSecret: required('CONSOLE_CLIENT_SECRET'),
    gatewayUrl: required('API_GATEWAY_URL'),
    grafanaUrl: required('GRAFANA_PUBLIC_URL'),
    rabbit: {
      hostname: required('RABBITMQ_HOST'),
      port: Number(env['RABBITMQ_PORT'] ?? 5672),
      username: required('RABBITMQ_USER'),
      password: required('RABBITMQ_PASSWORD'),
    },
    telemetryUrl: env['TELEMETRY_ENABLED'] === 'false' ? null : (env['TELEMETRY_URL'] ?? null),
    pagesDirectory: env['PAGES_DIRECTORY'] ?? 'pages',
  };
}
