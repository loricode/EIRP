package com.eirp.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** El gateway espera 8 s: el servicio debe contestar antes, aunque Oracle no lo haga. */
class DeadlinesTest extends IntegrationTest {

    private static final Duration GATEWAY_DEADLINE = Duration.ofSeconds(8);
    private static final String TOKEN = IDENTITY.bearer("shop", "orders:write");

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void doesNotWaitForeverForAnotherSession() {
        // La primera petición de un servicio recién arrancado tarda más: no es lo que se mide.
        assertThat(post("warm-up").getResponse().getStatus()).isEqualTo(202);
        TransactionTemplate other = new TransactionTemplate(transactions);
        other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        other.setTimeout(60);
        Timed[] blocked = new Timed[1];
        other.executeWithoutResult(status -> {
            // Otra sesión registra la misma clave y no termina.
            jdbc.sql("""
                    INSERT INTO orders (order_id, event_id, customer_id, correlation_id, idempotency_key,
                        request_fingerprint, accepted_at, client_id)
                    VALUES (:id, :id, 'x', 'x', 'locked', 'x', SYSTIMESTAMP, 'shop')""")
                    .param("id", UUID.randomUUID().toString())
                    .update();
            blocked[0] = inAnotherThread(() -> post("locked"));
            status.setRollbackOnly();
        });

        assertThat(blocked[0].status()).isEqualTo(503);
        assertThat(blocked[0].elapsed()).isBetween(Duration.ofSeconds(3), GATEWAY_DEADLINE);
        assertThat(post("locked").getResponse().getStatus()).as("al liberarse").isEqualTo(202);
        assertThat(count("orders")).isEqualTo(2);
    }

    @Test
    void answersInTimeWhileOracleIsFrozenAndRecovers() {
        assertThat(post("before").getResponse().getStatus()).isEqualTo(202);
        var docker = ORACLE.getDockerClient();
        docker.pauseContainerCmd(ORACLE.getContainerId()).exec();
        try {
            // La primera usa una conexión ya abierta; la segunda, una que hay que comprobar o abrir.
            for (int i = 0; i < 2; i++) {
                Timed frozen = timed(() -> post("frozen"));
                assertThat(frozen.status()).isEqualTo(503);
                assertThat(frozen.elapsed()).isLessThan(GATEWAY_DEADLINE);
            }
        } finally {
            docker.unpauseContainerCmd(ORACLE.getContainerId()).exec();
        }

        await().atMost(Duration.ofSeconds(20)).until(() -> post("frozen").getResponse().getStatus() == 202);
        assertThat(count("orders")).isEqualTo(2);
        assertThat(count("outbox_event")).isEqualTo(2);
    }

    private record Timed(int status, Duration elapsed) {}

    private static Timed timed(java.util.function.Supplier<MvcTestResult> request) {
        long start = System.nanoTime();
        int status = request.get().getResponse().getStatus();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        System.out.println("Respuesta " + status + " en " + elapsed.toMillis() + " ms");
        return new Timed(status, elapsed);
    }

    private static Timed inAnotherThread(java.util.function.Supplier<MvcTestResult> request) {
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> timed(request)).join();
    }

    private MvcTestResult post(String key) {
        return http.post().uri("/api/v1/orders")
                .header("Authorization", TOKEN)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"customerId\":\"CUST-1\",\"lines\":[{\"sku\":\"A\",\"quantity\":1}]}")
                .exchange();
    }
}
