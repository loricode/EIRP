package com.eirp.testing;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/** Guarda en memoria las operaciones que en el entorno real se enviarían al colector. */
@TestConfiguration(proxyBeanMethods = false)
public class RecordedSpans {

    private final InMemorySpanExporter exporter = InMemorySpanExporter.create();

    @Bean
    InMemorySpanExporter spanExporter() {
        return exporter;
    }

    @Bean
    Reader spanReader(SdkTracerProvider provider) {
        return new Reader(exporter, provider);
    }

    public record Reader(InMemorySpanExporter exporter, SdkTracerProvider provider) {

        public void clear() {
            all();
            exporter.reset();
        }

        public List<SpanData> all() {
            provider.forceFlush().join(5, TimeUnit.SECONDS);
            return exporter.getFinishedSpanItems();
        }

        public List<SpanData> ofTrace(String traceId) {
            return all().stream().filter(span -> span.getTraceId().equals(traceId)).toList();
        }
    }
}
