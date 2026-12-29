package com.eirp.orders;

import com.eirp.orders.application.EventOutbox;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Contenedores y contexto compartidos por todas las pruebas del módulo: Oracle tarda en arrancar. */
@Tag("integration")
@AutoConfigureMockMvc
@SpringBootTest(properties = "eirp.outbox.enabled=false")
abstract class IntegrationTest {

    @ServiceConnection
    static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");

    static {
        ORACLE.start();
        RABBIT.start();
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
