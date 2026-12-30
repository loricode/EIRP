package com.eirp.operations.catalog.application;

import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.catalog.domain.Component;
import com.eirp.operations.catalog.domain.Health;
import com.eirp.operations.catalog.domain.Health.Status;
import com.eirp.operations.change.Change;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/** Última salud y versión conocidas de cada componente. Cada uno se comprueba aparte: ninguno retrasa a los demás. */
@Service
public class HealthMonitor {

    static final Duration PROBE_TIMEOUT = Duration.ofSeconds(3);
    /** Al arrancar todo el entorno, algunos componentes aún no han terminado: no es lo mismo que estar caídos. */
    static final Duration STARTUP_GRACE = Duration.ofSeconds(45);

    private static final Logger log = LoggerFactory.getLogger(HealthMonitor.class);

    private final Catalog catalog;
    private final ComponentProbe probe;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Health> health = new ConcurrentHashMap<>();
    private final Map<String, String> versions = new ConcurrentHashMap<>();
    private volatile Instant firstCheck;

    public HealthMonitor(Catalog catalog, ComponentProbe probe, Clock clock, ApplicationEventPublisher events) {
        this.catalog = catalog;
        this.probe = probe;
        this.clock = clock;
        this.events = events;
    }

    public Health healthOf(String component) {
        return health.getOrDefault(component, Health.UNKNOWN);
    }

    /** La última conocida, aunque ahora no responda. */
    public Optional<String> versionOf(String component) {
        return Optional.ofNullable(versions.get(component));
    }

    public void checkHealth() {
        if (firstCheck == null) {
            firstCheck = clock.instant();
        }
        forEach(component -> true, component -> {
            probe.check(component);
            return null;
        }, (component, result) -> record(component.name(), null), (component, error) -> record(component.name(), error));
    }

    public void refreshVersions() {
        forEach(
                component -> component.kind() == Component.Kind.SERVICE,
                probe::version,
                (component, version) -> {
                    if (version != null) {
                        versions.put(component.name(), version);
                    }
                },
                (component, error) -> log.debug("Version of {} not available: {}", component.name(), error.toString()));
    }

    private void record(String component, Throwable error) {
        Instant now = clock.instant();
        Health known = healthOf(component);
        boolean starting = known.status() == Status.UNKNOWN && now.isBefore(firstCheck.plus(STARTUP_GRACE));
        Status status = error == null ? Status.UP : starting ? Status.UNKNOWN : Status.DOWN;
        if (status != known.status()) {
            log.info("{} is {}{}", component, status, error == null ? "" : ": " + error);
        }
        health.put(component, known.observed(status, now));
        if (status != known.status()) {
            events.publishEvent(new Change(Change.Type.COMPONENT, component));
        }
    }

    private <T> void forEach(
            Predicate<Component> relevant,
            Question<T> question,
            Answer<T> answer,
            Answer<Throwable> failure) {
        Map<Component, Future<T>> asked = new LinkedHashMap<>();
        for (Component component : catalog.components()) {
            if (relevant.test(component)) {
                Callable<T> task = () -> question.ask(component);
                asked.put(component, threads.submit(task));
            }
        }
        long deadline = System.nanoTime() + PROBE_TIMEOUT.toNanos();
        asked.forEach((component, result) -> {
            try {
                answer.accept(component, result.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS));
            } catch (ExecutionException e) {
                failure.accept(component, e.getCause());
            } catch (TimeoutException e) {
                result.cancel(true);
                failure.accept(component, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private interface Question<T> {
        T ask(Component component) throws Exception;
    }

    private interface Answer<T> {
        void accept(Component component, T value);
    }
}
