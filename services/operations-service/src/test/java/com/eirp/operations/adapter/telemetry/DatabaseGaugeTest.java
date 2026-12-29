package com.eirp.operations.adapter.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DatabaseGaugeTest {

    @Test
    void doesNotWaitForAHungDatabase() throws Exception {
        CountDownLatch database = new CountDownLatch(1);
        AtomicInteger queries = new AtomicInteger();
        DatabaseGauge gauge = new DatabaseGauge(() -> {
            queries.incrementAndGet();
            try {
                database.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return 7;
        });

        long start = System.nanoTime();
        assertThat(gauge.getAsDouble()).isNaN();
        assertThat(gauge.getAsDouble()).isNaN();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(4));
        assertThat(queries).as("no se acumulan consultas").hasValue(1);
        database.countDown();
        Thread.sleep(100);
        assertThat(gauge.getAsDouble()).isEqualTo(7);
    }

    @Test
    void isUnknownWhenTheQueryFails() {
        assertThat(new DatabaseGauge(() -> { throw new IllegalStateException("down"); }).getAsDouble()).isNaN();
    }
}
