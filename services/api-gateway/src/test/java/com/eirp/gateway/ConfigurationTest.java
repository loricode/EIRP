package com.eirp.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.eirp.testing.RecordedSpans;
import com.eirp.testing.TestIdentityServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** Arranca con un servidor de configuración simulado y cambia lo que entrega. */
@AutoConfigureMockMvc
@AutoConfigureTracing
@Import(RecordedSpans.class)
@SpringBootTest(properties = {"TELEMETRY_ENABLED=false", "CONFIG_ENABLED=true", "CONFIG_SERVER_PASSWORD=test-password"})
class ConfigurationTest {

    private static final TestIdentityServer IDENTITY = new TestIdentityServer();
    private static final StubService CONFIG = new StubService();
    private static final StubService ORDERS = new StubService();
    private static final String MAINTAINER = IDENTITY.bearer("maintainer", "config:refresh");

    static {
        deliver("2", "2");
        // Se necesita antes de que exista el contexto: la configuración es lo primero que se lee.
        System.setProperty("CONFIG_URL", CONFIG.url());
    }

    @AfterAll
    static void clean() {
        System.clearProperty("CONFIG_URL");
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IDENTITY.register(registry);
        registry.add("eirp.gateway.destinations.order-service.url", ORDERS::url);
    }

    @Autowired
    MockMvcTester http;

    @Autowired
    MeterRegistry metrics;

    @Test
    void appliesValidLimitsAndKeepsThemWhenTheNextOnesCannotBeUsed() {
        assertThat(metrics.get("eirp.config.central").gauge().value()).isEqualTo(1);
        deliver("2", "2");
        assertThat(refresh(MAINTAINER)).hasStatusOk();
        assertThat(acceptedOf("a", 6)).as("límite central al arrancar").isEqualTo(2);

        deliver("1", "4");
        assertThat(acceptedOf("b", 6)).as("aún sin aplicar").isEqualTo(2);
        assertThat(refresh(IDENTITY.bearer("operator", "failures:operate"))).hasStatus(403);
        assertThat(acceptedOf("c", 6)).as("sin permiso no cambia").isEqualTo(2);
        assertThat(refresh(MAINTAINER)).hasStatusOk().bodyJson().extractingPath("$.standard.burst").isEqualTo(4);
        assertThat(acceptedOf("a", 6)).as("también para clientes ya conocidos").isEqualTo(4);

        for (String invalid : new String[] {"-5", "0", "many"}) {
            deliver("1", invalid);
            assertThat(refresh(MAINTAINER)).as(invalid).hasStatus(422);
        }
        CONFIG.behaviour = exchange -> StubService.answer(exchange, 200, document("\"eirp.limits.standard.brust\":\"9\""));
        assertThat(refresh(MAINTAINER)).as("nombre mal escrito").hasStatus(422);
        CONFIG.behaviour = exchange -> StubService.answer(exchange, 500, "{}");
        assertThat(refresh(MAINTAINER)).hasStatus(503);
        assertThat(acceptedOf("d", 6)).as("se mantiene el último válido").isEqualTo(4);
    }

    @Test
    void doesNotInterruptRequestsInProgress() throws Exception {
        deliver("5", "5");
        ORDERS.behaviour = exchange -> {
            StubService.sleep(1_500);
            StubService.answer(exchange, 200, "{}");
        };
        ORDERS.received.set(0);
        try {
            var slow = CompletableFuture.supplyAsync(() -> acceptedOf("slow", 1));
            await().until(() -> ORDERS.received.get() == 1);
            assertThat(refresh(MAINTAINER)).hasStatusOk();
            assertThat(slow).as("sigue en curso").isNotDone();
            assertThat(slow.get()).isEqualTo(1);
        } finally {
            ORDERS.reset();
        }
    }

    @Test
    void doesNotStartWithInvalidLimits() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(ApiGatewayApplication.class)
                .properties("CONFIG_ENABLED=false", "TELEMETRY_ENABLED=false", "server.port=0")
                .run("--CONFIG_ENABLED=false", "--TELEMETRY_ENABLED=false", "--server.port=0",
                        "--eirp.limits.standard.burst=-1"))
                .rootCause().hasMessageContaining("must be between 1 and");
    }

    private MvcTestResult refresh(String bearer) {
        return http.post().uri("/api/v1/config/refresh").header("Authorization", bearer).exchange();
    }

    /** Peticiones aceptadas de una ráfaga. */
    private int acceptedOf(String client, int requests) {
        String bearer = IDENTITY.bearer(client, "orders:write");
        int accepted = 0;
        for (int i = 0; i < requests; i++) {
            MvcTestResult result = http.get().uri("/api/v1/orders/1").header("Authorization", bearer).exchange();
            accepted += result.getResponse().getStatus() == 200 ? 1 : 0;
        }
        return accepted;
    }

    private static void deliver(String perSecond, String burst) {
        String expected = "Basic " + Base64.getEncoder().encodeToString("config:test-password".getBytes());
        CONFIG.behaviour = exchange -> {
            boolean known = expected.equals(exchange.getRequestHeaders().getFirst("Authorization"));
            StubService.answer(exchange, known ? 200 : 401, document("\"eirp.limits.standard.per-second\":\"" + perSecond
                    + "\",\"eirp.limits.standard.burst\":\"" + burst + "\""));
        };
    }

    private static String document(String values) {
        return "{\"name\":\"api-gateway\",\"profiles\":[\"default\"],\"propertySources\":"
                + "[{\"name\":\"file:/config/api-gateway.yaml\",\"source\":{" + values + "}}]}";
    }
}
