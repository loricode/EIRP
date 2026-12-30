package com.eirp.operations;

import static com.eirp.operations.OperationsIntegrationTest.IDENTITY;
import static com.eirp.operations.OperationsIntegrationTest.ORACLE;
import static com.eirp.operations.OperationsIntegrationTest.RABBIT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.eirp.operations.application.AuditLog;
import com.eirp.operations.application.FailureStore;
import com.eirp.operations.catalog.application.HealthMonitor;
import com.eirp.operations.incident.application.AlertSupervision;
import com.eirp.operations.incident.application.IncidentStore;
import com.eirp.testing.MutableClock;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Sin Grafana: cada prueba envía sus avisos, con el mismo formato, y mueve el reloj. */
@Tag("integration")
@AutoConfigureMockMvc
@SpringBootTest(properties = {
    "eirp.replay.enabled=false", "eirp.catalog.enabled=false", "eirp.incidents.enabled=false",
    "TELEMETRY_ENABLED=false", "ALERTS_PASSWORD=alerts1", "CONFIG_SERVER_PASSWORD=config1",
    // Los mensajes de la DLQ son de la otra clase, que comparte los contenedores.
    "spring.rabbitmq.listener.simple.auto-startup=false"
})
class IncidentsIntegrationTest {

    private static final String GRAFANA = basic("grafana", "alerts1");
    private static final String OPERATOR = IDENTITY.bearer("olga", "incidents:read", "incidents:operate");
    private static final String OTHER_OPERATOR = IDENTITY.bearer("oscar", "incidents:read", "incidents:operate");
    private static final String VIEWER = IDENTITY.bearer("victor", "incidents:read", "catalog:read");
    private static final String AUDITOR = IDENTITY.bearer("ada", "audit:read");
    private static final Map<String, Integer> STATUSES = new ConcurrentHashMap<>();
    private static final Map<String, String> CREDENTIALS = new ConcurrentHashMap<>();
    private static final MutableClock CLOCK = new MutableClock(Instant.now());

    @TestConfiguration(proxyBeanMethods = false)
    static class Time {
        @Bean
        @Primary
        MutableClock testClock() {
            return CLOCK;
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        IDENTITY.register(registry);
        registry.add("spring.datasource.url", ORACLE::getJdbcUrl);
        registry.add("spring.datasource.password", () -> "app1");
        registry.add("spring.flyway.password", () -> "owner1");
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
        String stub = startComponents();
        registry.add("spring.security.oauth2.client.provider.identity.token-uri", () -> stub + "/token");
        registry.add("spring.security.oauth2.client.registration.event-processor.client-secret", () -> "secret");
        for (String component : List.of("api-gateway", "config-server", "order-service", "event-processor",
                "operations-service", "web-console", "dynamodb", "keycloak", "observability")) {
            registry.add("eirp.catalog.addresses." + component, () -> stub + "/" + component);
        }
    }

    /** Un servidor que responde como todos los componentes HTTP, cada uno en su ruta. */
    private static String startComponents() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String component = path.split("/")[1];
            String credentials = exchange.getRequestHeaders().getFirst("Authorization");
            if (path.endsWith("/info") && credentials != null) {
                CREDENTIALS.put(component, credentials);
            }
            String body = path.equals("/token")
                    ? "{\"access_token\":\"service-token\",\"token_type\":\"Bearer\",\"expires_in\":300}"
                    : "{\"build\":{\"version\":\"" + component + "-9\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(STATUSES.getOrDefault(component, 200), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Autowired
    MockMvcTester http;

    @Autowired
    HealthMonitor monitor;

    @Autowired
    AlertSupervision supervision;

    @Autowired
    JdbcClient app;

    @MockitoSpyBean
    AuditLog audit;

    @MockitoSpyBean
    IncidentStore incidents;

    @MockitoSpyBean
    FailureStore failures;

    private final JdbcClient owner =
            JdbcClient.create(new DriverManagerDataSource(ORACLE.getJdbcUrl(), "OPERATIONS_OWNER", "owner1"));

    @BeforeEach
    void reset() {
        for (String table : new String[] {"audit_entry", "incident_history", "incident_alert", "incident"}) {
            owner.sql("DELETE FROM " + table).update();
        }
        STATUSES.clear();
        // Más que cualquier plazo: nada de lo que hizo la prueba anterior cuenta como reciente.
        CLOCK.advance(Duration.ofHours(1));
        monitor.checkHealth();
        monitor.refreshVersions();
    }

    @Test
    void opensOneIncidentPerComponentWithItsContext() {
        STATUSES.put("dynamodb", 503);
        monitor.checkHealth();
        doThrow(new DataAccessResourceFailureException("simulated")).doReturn(3L).when(failures).countOpen();
        Instant start = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS);
        CLOCK.advance(Duration.ofMinutes(2));

        assertThat(send(firing("ErrorsA", "order-service", "warning", start))).hasStatus(204);
        assertThat(send(firing("ErrorsB", "event-processor", "critical", start))).hasStatus(204);
        assertThat(send(firing("ErrorsC", "event-processor", "warning", start.plusSeconds(5)))).hasStatus(204);

        MvcTestResult processor = detail("event-processor");
        assertThat(this.<List<String>>value(processor, "$.alerts[*].name")).containsExactly("ErrorsB", "ErrorsC");
        assertThat(read(processor, "$.incident.severity")).isEqualTo("CRITICAL");
        assertThat(read(processor, "$.incident.startedAt")).as("la del problema").isEqualTo(start.toString());
        assertThat(read(processor, "$.context.version")).isEqualTo("event-processor-9");
        assertThat(read(processor, "$.context.owner")).isEqualTo("inventario");
        assertThat(read(processor, "$.context.openFailures")).isEqualTo("3");
        assertThat(read(processor, "$.links.openFailures")).isEqualTo("/api/v1/failures?state=OPEN");
        assertThat(read(processor, "$.links.dashboard")).contains("/d/eirp?from=" + start.minusSeconds(300).toEpochMilli());
        assertThat(this.<List<String>>value(processor, "$.context.dependencies[?(@.component=='dynamodb')].health"))
                .containsExactly("DOWN");
        assertThat(this.<List<String>>value(processor, "$.context.impact[?(@.component=='api-gateway')].effect"))
                .containsExactly("DEGRADED");
        assertThat(read(detail("order-service"), "$.context.openFailures"))
                .as("una parte del contexto falla y el incidente se abre").isEqualTo("null");

        STATUSES.clear();
        monitor.checkHealth();
        assertThat(this.<List<String>>value(detail("event-processor"), "$.context.dependencies[?(@.component=='dynamodb')].health"))
                .as("el contexto no cambia").containsExactly("DOWN");
    }

    @Test
    void pointsToUnclosedIncidentsOfItsDependencies() {
        send(firing("Down", "event-processor", "critical", CLOCK.instant()));
        assertThat(this.<List<String>>value(detail("event-processor"), "$.possibleOrigins[*].component")).isEmpty();

        send(firing("Down", "dynamodb", "critical", CLOCK.instant()));

        assertThat(this.<List<String>>value(detail("event-processor"), "$.possibleOrigins[*].component"))
                .containsExactly("dynamodb");
        assertThat(this.<List<String>>value(detail("dynamodb"), "$.possibleOrigins[*].component")).isEmpty();
    }

    @Test
    void repeatedAndSimultaneousAlertsOpenOneIncident() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(6)) {
            List<Future<MvcTestResult>> answers = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String alert = firing("Alert" + i % 3, "order-service", "warning", CLOCK.instant());
                answers.add(threads.submit(() -> {
                    start.await();
                    return send(alert);
                }));
            }
            start.countDown();
            for (Future<MvcTestResult> answer : answers) {
                assertThat(answer.get()).hasStatus(204);
            }
        }

        MvcTestResult detail = detail("order-service");
        assertThat(this.<List<String>>value(detail, "$.alerts[*].name")).containsExactlyInAnyOrder("Alert0", "Alert1", "Alert2");
        assertThat(history(detail)).containsExactly("OPENED", "ALERT_STARTED", "ALERT_STARTED", "ALERT_STARTED");
        assertThat(count("incident")).isEqualTo(1);
    }

    @Test
    void goesThroughItsWholeLifeWithARelapse() {
        Instant start = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS);
        send(firing("Down", "order-service", "critical", start));
        String id = read(detail("order-service"), "$.incident.id");

        assertThat(read(acknowledge(OPERATOR, id), "$.state")).isEqualTo("ACKNOWLEDGED");
        assertThat(acknowledge(OTHER_OPERATOR, id)).hasStatus(409);
        assertThat(close(OPERATOR, id, "too early")).hasStatus(409);
        CLOCK.advance(Duration.ofMinutes(4));
        send(resolved("Down", "order-service", start, start.plusSeconds(200)));
        assertThat(read(detail("order-service"), "$.incident.state")).isEqualTo("RECOVERED");
        assertThat(read(detail("order-service"), "$.durationSeconds")).isEqualTo("200");

        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        MvcTestResult relapsed = detail("order-service");
        assertThat(read(relapsed, "$.incident.id")).isEqualTo(id);
        assertThat(read(relapsed, "$.incident.state")).isEqualTo("ACKNOWLEDGED");
        assertThat(read(relapsed, "$.incident.assignee.name")).isEqualTo("olga");
        assertThat(read(relapsed, "$.incident.relapses")).isEqualTo("1");

        send(resolved("Down", "order-service", start, CLOCK.instant()));
        assertThat(close(OPERATOR, id, " ")).hasStatus(400);
        assertThat(close(OPERATOR, id, "x".repeat(501))).hasStatus(400);
        assertThat(read(close(OPERATOR, id, "disk full"), "$.state")).isEqualTo("CLOSED");
        assertThat(close(OPERATOR, id, "again")).hasStatus(409);
        assertThat(close(OPERATOR, UUID.randomUUID().toString(), "unknown")).hasStatus(404);
        MvcTestResult closed = get(VIEWER, "/api/v1/incidents/" + id);
        assertThat(read(closed, "$.incident.cause")).isEqualTo("disk full");
        assertThat(history(closed)).containsExactly(
                "OPENED", "ALERT_STARTED", "ACKNOWLEDGED", "ALERT_ENDED", "RECOVERED",
                "RELAPSED", "ALERT_STARTED", "ALERT_ENDED", "RECOVERED", "CLOSED");

        MvcTestResult entries = get(AUDITOR, "/api/v1/audit?incidentId=" + id);
        assertThat(this.<List<String>>value(entries, "$.items[*].action"))
                .containsExactly("INCIDENT_CLOSED", "INCIDENT_ACKNOWLEDGED");
        assertThat(this.<List<String>>value(entries, "$.items[*].reason")).containsExactly("disk full", null);
        assertThat(this.<List<String>>value(entries, "$.items[*].operatorName")).containsOnly("olga");

        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        assertThat(read(detail("order-service"), "$.incident.id")).as("otro incidente").isNotEqualTo(id);
        assertThat(ids(get(VIEWER, "/api/v1/incidents?component=order-service"))).hasSize(2);
        assertThat(ids(get(VIEWER, "/api/v1/incidents?component=order-service&state=CLOSED"))).containsExactly(id);
        assertThat(ids(get(VIEWER, "/api/v1/incidents?component=oracle"))).isEmpty();
    }

    @Test
    void oneOfTwoOperatorsTakesCharge() throws Exception {
        send(firing("Down", "oracle", "critical", CLOCK.instant()));
        String id = read(detail("oracle"), "$.incident.id");
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            List<Future<MvcTestResult>> answers = new ArrayList<>();
            for (String operator : List.of(OPERATOR, OTHER_OPERATOR)) {
                answers.add(threads.submit(() -> {
                    start.await();
                    return acknowledge(operator, id);
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<MvcTestResult> answer : answers) {
                statuses.add(answer.get().getResponse().getStatus());
                if (statuses.getLast() == 409) {
                    assertThat(read(answer.get(), "$.state")).isEqualTo("ACKNOWLEDGED");
                }
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(count("audit_entry")).isEqualTo(1);
    }

    @Test
    void recoversWhenAllItsAlertsEnd() {
        Instant start = CLOCK.instant().truncatedTo(ChronoUnit.SECONDS);
        CLOCK.advance(Duration.ofMinutes(5));
        send(firing("A", "order-service", "critical", start));
        send(firing("B", "order-service", "warning", start));

        send(resolved("A", "order-service", start, start.plusSeconds(120)));
        assertThat(read(detail("order-service"), "$.incident.state")).isEqualTo("OPEN");
        send(resolved("B", "order-service", start, start));
        send(resolved("B", "order-service", start, start));
        send(resolved("Unknown", "rabbitmq", start, start));

        assertThat(read(detail("order-service"), "$.incident.state")).isEqualTo("RECOVERED");
        assertThat(read(detail("order-service"), "$.incident.recoveredAt")).as("la que terminó más tarde")
                .isEqualTo(start.plusSeconds(120).toString());
        assertThat(count("incident")).isEqualTo(1);
    }

    @Test
    void asksForTheAlertAgainWhenItCannotBeStored() {
        doThrow(new DataAccessResourceFailureException("simulated")).doCallRealMethod()
                .when(incidents).addHistory(any(), any(), any(), any(), any());
        String alert = firing("Down", "oracle", "critical", CLOCK.instant());

        assertThat(send(alert)).hasStatus(503);
        assertThat(count("incident")).as("no queda a medias").isZero();
        assertThat(send(alert)).hasStatus(204);
        assertThat(count("incident")).isEqualTo(1);
    }

    @Test
    void registersAlertsWithoutContext() {
        send(firing("Down", "legacy-system", "strange", CLOCK.instant()));
        assertThat(read(detail("legacy-system"), "$.context.inCatalog")).isEqualTo("false");

        send("{\"alerts\":[{\"status\":\"firing\",\"labels\":{\"alertname\":\"NoComponent\"}}]}");
        assertThat(read(detail("unknown"), "$.alerts[0].name")).isEqualTo("NoComponent");
    }

    @Test
    void aSilentAlertEndsOnlyWhileTheAlertingSystemWorks() {
        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        Instant lastSeen = CLOCK.instant().truncatedTo(ChronoUnit.MICROS);
        CLOCK.advance(Duration.ofMinutes(10));
        supervision.check();
        assertThat(read(detail("order-service"), "$.incident.state")).as("sin señal no se sabe").isEqualTo("OPEN");
        assertThat(read(detail("observability"), "$.incident.state")).isEqualTo("OPEN");
        assertThat(read(detail("observability"), "$.alerts[0].name")).isEqualTo("AlertsNotArriving");

        watchdogFor(Duration.ofMinutes(2));
        assertThat(read(detail("observability"), "$.incident.state")).isEqualTo("RECOVERED");
        assertThat(read(detail("order-service"), "$.incident.state")).as("aún podría repetirse").isEqualTo("OPEN");

        watchdogFor(Duration.ofMinutes(2));
        MvcTestResult ended = detail("order-service");
        assertThat(read(ended, "$.incident.state")).isEqualTo("RECOVERED");
        assertThat(Instant.parse(read(ended, "$.incident.recoveredAt"))).isEqualTo(lastSeen);
    }

    @Test
    void aRepeatedAlertStaysActive() {
        for (int minute = 0; minute < 6; minute++) {
            send(firing("Down", "order-service", "critical", CLOCK.instant()));
            watchdogFor(Duration.ofMinutes(1));
        }
        MvcTestResult detail = detail("order-service");
        assertThat(read(detail, "$.incident.state")).isEqualTo("OPEN");
        assertThat(history(detail)).containsExactly("OPENED", "ALERT_STARTED");
    }

    @Test
    void closesWhatNobodyAttended() {
        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        send(firing("Down", "rabbitmq", "critical", CLOCK.instant()));
        String attended = read(detail("rabbitmq"), "$.incident.id");
        acknowledge(OPERATOR, attended);
        send(resolved("Down", "order-service", CLOCK.instant(), CLOCK.instant()));
        send(resolved("Down", "rabbitmq", CLOCK.instant(), CLOCK.instant()));

        CLOCK.advance(Duration.ofMinutes(29));
        supervision.check();
        assertThat(read(detail("order-service"), "$.incident.state")).isEqualTo("RECOVERED");
        CLOCK.advance(Duration.ofMinutes(1));
        supervision.check();

        MvcTestResult closed = detail("order-service");
        assertThat(read(closed, "$.incident.state")).isEqualTo("CLOSED");
        assertThat(read(closed, "$.incident.cause")).isEqualTo("null");
        assertThat(this.<List<String>>value(closed, "$.history[?(@.type=='CLOSED')].detail"))
                .containsExactly("Nobody took charge: no cause was recorded");
        assertThat(read(detail("rabbitmq"), "$.incident.state")).as("espera a su responsable").isEqualTo("RECOVERED");
        assertThat(this.<List<String>>value(get(AUDITOR, "/api/v1/audit"), "$.items[*].incidentId")).containsExactly(attended);
    }

    @Test
    void appliesNoDecisionWithoutItsAuditEntry() {
        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        String id = read(detail("order-service"), "$.incident.id");
        doThrow(new DataAccessResourceFailureException("simulated")).when(audit)
                .appendIncident(any(), any(), any(), any(), any());

        assertThat(acknowledge(OPERATOR, id)).hasStatus(503);
        assertThat(read(detail("order-service"), "$.incident.state")).isEqualTo("OPEN");
        assertThat(history(detail("order-service"))).doesNotContain("ACKNOWLEDGED");
    }

    @Test
    void theHistoryAndTheAuditCannotBeAltered() {
        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        for (String statement : List.of("DELETE FROM incident", "DELETE FROM incident_history",
                "UPDATE incident_history SET detail = 'x'", "UPDATE audit_entry SET incident_id = NULL")) {
            assertThatThrownBy(() -> app.sql(statement).update()).as(statement)
                    .rootCause().hasMessageMatching("(?s).*ORA-(01031|41900|00942).*");
        }
        assertThatThrownBy(() -> owner.sql("""
                INSERT INTO audit_entry (occurred_at, operator_id, operator_name, action, reason)
                VALUES (SYSTIMESTAMP, 'x', 'x', 'x', 'x')""").update()).hasMessageContaining("CK_AUDIT_ENTRY_SUBJECT");
    }

    @Test
    void eachCredentialOpensOnlyItsDoor() {
        send(firing("Down", "order-service", "critical", CLOCK.instant()));
        String id = read(detail("order-service"), "$.incident.id");
        String alert = firing("Down", "oracle", "critical", CLOCK.instant());

        for (String wrong : List.of(basic("grafana", "other"), basic("admin", "alerts1"), basic("grafana", ""), OPERATOR)) {
            assertThat(post(wrong, "/internal/alerts", alert)).as(wrong).hasStatus(401);
        }
        assertThat(http.post().uri("/internal/alerts").contentType(MediaType.APPLICATION_JSON).content(alert)).hasStatus(401);
        assertThat(count("incident")).isEqualTo(1);
        assertThat(get(GRAFANA, "/api/v1/incidents")).hasStatus(401);
        assertThat(acknowledge(GRAFANA, id)).hasStatus(401);
        assertThat(acknowledge(VIEWER, id)).hasStatus(403);
        assertThat(close(VIEWER, id, "x")).hasStatus(403);
        assertThat(get(AUDITOR, "/api/v1/incidents")).hasStatus(403);
        assertThat(get(AUDITOR, "/api/v1/catalog/components")).hasStatus(403);
        assertThat(read(detail("order-service"), "$.incident.state")).isEqualTo("OPEN");
        assertThat(get(VIEWER, "/actuator/info")).hasStatus(403);
        assertThat(read(get(IDENTITY.bearer("m", "metrics:read"), "/actuator/info"), "$.build.version")).isEqualTo("0.6.0");
    }

    @Test
    void showsTheCatalogWithTheHealthOfRealComponents() {
        STATUSES.put("keycloak", 500);
        STATUSES.put("dynamodb", 400);
        monitor.checkHealth();

        MvcTestResult list = get(VIEWER, "/api/v1/catalog/components");
        assertThat(this.<List<String>>value(list, "$.items[?(@.health.status=='UP')].component.name"))
                .as("Oracle y RabbitMQ son reales; DynamoDB contesta aunque rechace la petición")
                .hasSize(10).contains("oracle", "rabbitmq", "dynamodb").doesNotContain("keycloak");
        assertThat(this.<List<String>>value(list, "$.items[?(@.component.kind=='INFRASTRUCTURE')].version")).containsOnlyNulls();
        assertThat(read(get(VIEWER, "/api/v1/catalog/components/order-service"), "$.version")).isEqualTo("order-service-9");
        assertThat(CREDENTIALS.get("order-service")).isEqualTo("Bearer service-token");
        assertThat(CREDENTIALS.get("config-server")).isEqualTo(basic("config", "config1"));
        assertThat(this.<List<String>>value(get(VIEWER, "/api/v1/catalog/components/rabbitmq/impact"),
                "$.affected[?(@.component=='order-service')].effect")).containsExactly("DEGRADED");
        assertThat(get(VIEWER, "/api/v1/catalog/components/unknown/impact")).hasStatus(404);
    }

    @Test
    void exposesHealthAndIncidentsAsMetrics() {
        STATUSES.put("keycloak", 503);
        monitor.checkHealth();
        send(firing("Down", "keycloak", "critical", CLOCK.instant()));
        String token = IDENTITY.bearer("prometheus", "metrics:read");

        assertThat(read(get(token, "/actuator/metrics/eirp.component.up?tag=component:keycloak"), "$.measurements[0].value"))
                .isEqualTo("0.0");
        assertThat(read(get(token, "/actuator/metrics/eirp.component.up?tag=component:oracle"), "$.measurements[0].value"))
                .isEqualTo("1.0");
        assertThat(read(get(token, "/actuator/metrics/eirp.incidents.unclosed?tag=severity:critical"), "$.measurements[0].value"))
                .isEqualTo("1.0");
    }

    @Test
    void keepsTheAuditEntriesOfPreviousVersions() {
        JdbcClient system = JdbcClient.create(
                new DriverManagerDataSource(ORACLE.getJdbcUrl(), "system", ORACLE.getPassword()));
        system.sql("CREATE USER PREVIOUS IDENTIFIED BY previous1 QUOTA UNLIMITED ON users DEFAULT TABLESPACE users").update();
        system.sql("GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE TO PREVIOUS").update();
        var database = new DriverManagerDataSource(ORACLE.getJdbcUrl(), "PREVIOUS", "previous1");
        var migrations = Flyway.configure().dataSource(database).placeholders(Map.of("app_user", "OPERATIONS_APP"));
        migrations.target("2").load().migrate();
        JdbcClient previous = JdbcClient.create(database);
        previous.sql("""
                INSERT INTO audit_entry (occurred_at, operator_id, operator_name, action, failure_id, reason)
                VALUES (SYSTIMESTAMP, '1', 'olga', 'FAILURE_DISCARDED', 'f-1', 'obsolete')""").update();
        Map<String, Object> before = previous.sql("SELECT * FROM audit_entry").query().singleRow();

        migrations.target("latest").load().migrate();

        Map<String, Object> after = previous.sql("SELECT * FROM audit_entry").query().singleRow();
        assertThat(after).containsAllEntriesOf(before).containsEntry("INCIDENT_ID", null);
    }

    /** La señal llega cada minuto y la revisión se hace cada 15 s. */
    private void watchdogFor(Duration time) {
        for (int second = 0; second < time.toSeconds(); second += 15) {
            if (second % 60 == 0) {
                send(firing("Watchdog", "observability", "warning", CLOCK.instant()));
            }
            CLOCK.advance(Duration.ofSeconds(15));
            supervision.check();
        }
    }

    private static String firing(String name, String component, String severity, Instant start) {
        return alert("firing", name, component, severity, start, "0001-01-01T00:00:00Z");
    }

    private static String resolved(String name, String component, Instant start, Instant end) {
        return alert("resolved", name, component, "critical", start, end.toString());
    }

    private static String alert(String status, String name, String component, String severity, Instant start, String end) {
        return """
                {"receiver":"operations-service","status":"%1$s","alerts":[{"status":"%1$s",
                 "labels":{"alertname":"%2$s","component":"%3$s","severity":"%4$s","grafana_folder":"EIRP"},
                 "annotations":{"summary":"something happened"},"startsAt":"%5$s","endsAt":"%6$s",
                 "fingerprint":"%2$s-%3$s","values":{"A":1}}],"groupLabels":{},"version":"1"}
                """.formatted(status, name, component, severity, start, end);
    }

    private MvcTestResult send(String notification) {
        return post(GRAFANA, "/internal/alerts", notification);
    }

    /** El incidente más reciente de un componente. */
    private MvcTestResult detail(String component) {
        return get(VIEWER, "/api/v1/incidents/" + ids(get(VIEWER, "/api/v1/incidents?component=" + component)).getFirst());
    }

    private MvcTestResult acknowledge(String token, String id) {
        return http.post().uri("/api/v1/incidents/" + id + "/acknowledge").header("Authorization", token).exchange();
    }

    private MvcTestResult close(String token, String id, String cause) {
        return post(token, "/api/v1/incidents/" + id + "/close", "{\"cause\":\"" + cause + "\"}");
    }

    private MvcTestResult get(String token, String uri) {
        return http.get().uri(uri).header("Authorization", token).exchange();
    }

    private MvcTestResult post(String token, String uri, String json) {
        return http.post().uri(uri).header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static String basic(String user, String password) {
        return "Basic " + java.util.Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private int count(String table) {
        return owner.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }

    private List<String> history(MvcTestResult detail) {
        return value(detail, "$.history[*].type");
    }

    private List<String> ids(MvcTestResult page) {
        return value(page, "$.items[*].id");
    }

    private String read(MvcTestResult response, String path) {
        return String.valueOf(this.<Object>value(response, path));
    }

    private <T> T value(MvcTestResult response, String path) {
        try {
            return JsonPath.read(response.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
