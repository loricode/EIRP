package com.eirp.orders;

import com.eirp.orders.application.EventOutbox;
import com.eirp.testing.RecordedSpans;
import com.eirp.testing.TestIdentityServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Contenedores y contexto compartidos por todas las pruebas del módulo: Oracle tarda en arrancar. */
@Tag("integration")
@AutoConfigureMockMvc
@AutoConfigureTracing
@Import(RecordedSpans.class)
@SpringBootTest(properties = {"eirp.outbox.enabled=false", "TELEMETRY_ENABLED=false"})
abstract class IntegrationTest {

    @ServiceConnection
    static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            // Con el equipo cargado supera el minuto que se espera por defecto.
            .withStartupTimeout(java.time.Duration.ofMinutes(3));

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");

    static final TestIdentityServer IDENTITY = new TestIdentityServer();

    static {
        ORACLE.start();
        RABBIT.start();
    }

    @DynamicPropertySource
    static void identity(DynamicPropertyRegistry registry) {
        IDENTITY.register(registry);
    }

    @Autowired
    MockMvcTester http;

    @Autowired
    JdbcClient jdbc;

    @MockitoSpyBean
    EventOutbox outbox;

    @BeforeEach
    void emptyTables() {
        for (String table : new String[] {"outbox_event", "order_line", "orders"}) {
            jdbc.sql("DELETE FROM " + table).update();
        }
    }

    int count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }
}
