package com.eirp.operations.catalog.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.catalog.domain.Component;
import com.eirp.operations.catalog.domain.Health;
import com.eirp.operations.catalog.domain.Health.Status;
import com.eirp.operations.change.Change;
import com.eirp.testing.MutableClock;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class HealthMonitorTest {

    private static final Instant START = Instant.parse("2026-12-29T10:00:00Z");

    private final MutableClock clock = new MutableClock(START);
    private final Map<String, String> down = new ConcurrentHashMap<>();
    private final CountDownLatch never = new CountDownLatch(1);
    private final List<Object> changes = new ArrayList<>();
    private final HealthMonitor monitor = new HealthMonitor(
            new Catalog(List.of(component("orders"), component("oracle"))), new Probe(), clock, changes::add);

    @Test
    void remembersSinceWhenAComponentIsDown() {
        assertThat(monitor.healthOf("orders")).isEqualTo(Health.UNKNOWN);
        monitor.checkHealth();
        clock.advance(Duration.ofSeconds(10));
        down.put("orders", "refused");
        monitor.checkHealth();
        clock.advance(Duration.ofSeconds(10));
        monitor.checkHealth();

        assertThat(monitor.healthOf("orders"))
                .isEqualTo(new Health(Status.DOWN, START.plusSeconds(10), START.plusSeconds(20)));
        assertThat(monitor.healthOf("oracle")).isEqualTo(new Health(Status.UP, START, START.plusSeconds(20)));
    }

    @Test
    void notifiesOnlyWhenTheHealthChanges() {
        monitor.checkHealth();
        changes.clear();
        monitor.checkHealth();
        assertThat(changes).isEmpty();

        down.put("orders", "refused");
        monitor.checkHealth();
        monitor.checkHealth();
        assertThat(changes).containsExactly(new Change(Change.Type.COMPONENT, "orders"));
    }

    @Test
    void aHungComponentDoesNotDelayTheOthers() {
        monitor.checkHealth();
        down.put("orders", "hang");
        long start = System.nanoTime();
        monitor.checkHealth();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(monitor.healthOf("orders").status()).isEqualTo(Status.DOWN);
        assertThat(monitor.healthOf("oracle").status()).isEqualTo(Status.UP);
    }

    @Test
    void aComponentThatHasNotStartedYetIsUnknownForAWhile() {
        down.put("orders", "refused");
        monitor.checkHealth();
        assertThat(monitor.healthOf("orders").status()).isEqualTo(Status.UNKNOWN);

        clock.advance(HealthMonitor.STARTUP_GRACE);
        monitor.checkHealth();
        assertThat(monitor.healthOf("orders").status()).isEqualTo(Status.DOWN);
    }

    @Test
    void keepsTheLastKnownVersion() {
        assertThat(monitor.versionOf("orders")).isEmpty();
        monitor.refreshVersions();
        down.put("orders", "refused");
        monitor.refreshVersions();

        assertThat(monitor.versionOf("orders")).contains("orders-1");
    }

    private static Component component(String name) {
        return new Component(name, Component.Kind.SERVICE, "x", "x", "x", null);
    }

    private class Probe implements ComponentProbe {

        @Override
        public void check(Component component) throws Exception {
            String reason = down.get(component.name());
            if ("hang".equals(reason)) {
                never.await();
            } else if (reason != null) {
                throw new IOException(reason);
            }
        }

        @Override
        public String version(Component component) throws Exception {
            check(component);
            return component.name() + "-1";
        }
    }
}
