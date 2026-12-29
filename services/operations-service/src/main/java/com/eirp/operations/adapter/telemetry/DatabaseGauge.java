package com.eirp.operations.adapter.telemetry;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.DoubleSupplier;

/**
 * Indicador que consulta la base de datos sin retener la publicación del resto de métricas. Si la consulta no
 * termina a tiempo, su valor es desconocido (NaN) hasta que responda: no se acumulan consultas.
 */
public class DatabaseGauge implements DoubleSupplier {

    private static final long TIMEOUT_MILLIS = 2_000;
    private static final ExecutorService QUERIES = Executors.newVirtualThreadPerTaskExecutor();

    private final DoubleSupplier query;
    private Future<Double> running;

    public DatabaseGauge(DoubleSupplier query) {
        this.query = query;
    }

    @Override
    public synchronized double getAsDouble() {
        if (running != null && !running.isDone()) {
            return Double.NaN;
        }
        running = QUERIES.submit(query::getAsDouble);
        try {
            return running.get(TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            return Double.NaN;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Double.NaN;
        }
    }
}
