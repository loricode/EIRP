import { OTLPMetricExporter } from '@opentelemetry/exporter-metrics-otlp-http';
import { resourceFromAttributes } from '@opentelemetry/resources';
import { AggregationTemporality, MeterProvider, PeriodicExportingMetricReader } from '@opentelemetry/sdk-metrics';
import { hostname } from 'node:os';
import type { Live } from './live.ts';
import type { Sessions } from './sessions.ts';

/** Se envían en segundo plano. Si el colector no responde, se pierden y nadie espera. */
export function publishMetrics(url: string, version: string, live: Live, sessions: Sessions): () => Promise<void> {
  const provider = new MeterProvider({
    resource: resourceFromAttributes({
      'service.name': 'web-console',
      'service.version': version,
      'service.instance.id': hostname(),
    }),
    readers: [
      new PeriodicExportingMetricReader({
        exporter: new OTLPMetricExporter({
          url: `${url}/v1/metrics`,
          temporalityPreference: AggregationTemporality.CUMULATIVE,
        }),
        exportIntervalMillis: 10_000,
        exportTimeoutMillis: 3_000,
      }),
    ],
  });
  const meter = provider.getMeter('eirp');
  meter
    .createObservableGauge('eirp.console.connections', { description: 'Consolas que reciben avisos' })
    .addCallback((result) => result.observe(live.connected));
  meter
    .createObservableGauge('eirp.console.sessions', { description: 'Sesiones abiertas' })
    .addCallback((result) => result.observe(sessions.size));
  meter
    .createObservableCounter('eirp.console.messages', { description: 'Mensajes enviados a las consolas' })
    .addCallback((result) => {
      result.observe(live.counters.delivered, { result: 'delivered' });
      result.observe(live.counters.dropped, { result: 'dropped' });
    });
  return () => provider.shutdown().catch(() => {});
}
