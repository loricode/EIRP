import packageJson from '../package.json' with { type: 'json' };
import { createConsole } from './app.ts';
import { listen } from './changes.ts';
import { readConfig } from './config.ts';
import { keycloak } from './identity.ts';
import { createInternalServer } from './internal.ts';
import { publishMetrics } from './telemetry.ts';

const config = readConfig(process.env);
const { http, sessions, live } = await createConsole({ ...config, log: true }, keycloak(config));
const internal = createInternalServer(packageJson.version);
const stopListening = listen(config.rabbit, live, (message) => http.log.info(message));
const stopMetrics = config.telemetryUrl
  ? publishMetrics(config.telemetryUrl, packageJson.version, live, sessions)
  : async () => {};

await http.listen({ port: config.port, host: '::' });
internal.listen(config.internalPort);

let stopping = false;
for (const signal of ['SIGTERM', 'SIGINT']) {
  process.on(signal, async () => {
    if (stopping) {
      return;
    }
    stopping = true;
    setTimeout(() => process.exit(1), 8_000).unref();
    stopListening();
    internal.close();
    await http.close();
    await stopMetrics();
    process.exit(0);
  });
}
