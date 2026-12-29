package com.eirp.orders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

class OrderIntakeTest extends IntegrationTest {

    private static final String SHOP = IDENTITY.bearer("shop", "orders:write");
    private static final String MARKETPLACE = IDENTITY.bearer("marketplace", "orders:write");
    private static final String ORDER = """
            {"customerId":"CUST-1","lines":[{"sku":"A","quantity":2},{"sku":"B","quantity":1}]}""";
    private static final String SAME_ORDER_OTHER_LINE_ORDER = """
            {"lines":[{"quantity":1,"sku":"B"},{"quantity":2,"sku":"A"}],"customerId":"CUST-1"}""";
    private static final String OTHER_ORDER = """
            {"customerId":"CUST-1","lines":[{"sku":"A","quantity":3},{"sku":"B","quantity":1}]}""";

    @Test
    void registersAndReturnsAnOrder() {
        MvcTestResult response = post("key", "trace-42", ORDER);

        assertThat(response).hasStatus(202).hasHeader("X-Correlation-Id", "trace-42");
        MvcTestResult found = get(SHOP, read(response, "$.orderId"));
        assertThat(found).hasStatusOk();
        assertThat(read(found, "$.eventId")).isEqualTo(read(response, "$.eventId"));
        assertThat(read(found, "$.customerId")).isEqualTo("CUST-1");
        assertThat(read(found, "$.correlationId")).isEqualTo("trace-42");
        assertThat(read(found, "$.lines[0].sku")).isEqualTo("A");
        assertThat(read(found, "$.acceptedAt")).endsWith("Z");
        assertThat(count("outbox_event")).isEqualTo(1);
    }

    @Test
    void rejectsInvalidOrdersWithoutStoringThem() {
        MvcTestResult response = post("key", null, """
                {"customerId":"CUST-1","lines":[{"sku":"A","quantity":0},{"sku":"A","quantity":1}]}""");

        assertThat(response).hasStatus(400);
        assertThat(read(response, "$.violations[0].field")).isEqualTo("lines[0].quantity");
        assertThat(read(response, "$.violations[1].field")).isEqualTo("lines[1].sku");
        assertThat(post("key", null, "{not json")).hasStatus(400);
        assertThat(post("key", null, """
                {"customerId":"CUST-1","lines":[{"sku":"A","quantity":1.5}]}""")).hasStatus(400);
        assertThat(post(null, null, ORDER)).hasStatus(400);
        assertThat(count("orders")).isZero();
        assertThat(count("outbox_event")).isZero();
    }

    @Test
    void repeatsTheResponseForAnIdenticalRetry() {
        MvcTestResult first = post("key", null, ORDER);
        MvcTestResult retry = post("key", null, SAME_ORDER_OTHER_LINE_ORDER);

        assertThat(retry).hasStatus(202);
        assertThat(read(retry, "$.orderId")).isEqualTo(read(first, "$.orderId"));
        assertThat(read(retry, "$.eventId")).isEqualTo(read(first, "$.eventId"));
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("outbox_event")).isEqualTo(1);
    }

    @Test
    void rejectsAKeyReusedWithOtherContent() {
        MvcTestResult first = post("key", null, ORDER);

        assertThat(post("key", null, OTHER_ORDER)).hasStatus(422);
        MvcTestResult found = get(SHOP, read(first, "$.orderId"));
        assertThat(read(found, "$.lines[0].quantity")).isEqualTo("2");
        assertThat(count("orders")).isEqualTo(1);
    }

    @Test
    void createsOneOrderForSimultaneousRequestsWithTheSameKey() throws Exception {
        int requests = 8;
        CountDownLatch start = new CountDownLatch(1);
        Set<String> orderIds = new HashSet<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(requests)) {
            List<Future<MvcTestResult>> responses = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                responses.add(threads.submit(() -> {
                    start.await();
                    return post("key", null, ORDER);
                }));
            }
            start.countDown();
            for (Future<MvcTestResult> response : responses) {
                assertThat(response.get()).hasStatus(202);
                orderIds.add(read(response.get(), "$.orderId"));
            }
        }

        assertThat(orderIds).hasSize(1);
        assertThat(count("orders")).isEqualTo(1);
        assertThat(count("outbox_event")).isEqualTo(1);
    }

    @Test
    void storesNothingWhenTheEventCannotBeStored() {
        doThrow(new DataAccessResourceFailureException("simulated")).when(outbox).append(any());

        assertThat(post("key", null, ORDER)).hasStatus(503);
        assertThat(count("orders")).isZero();
        assertThat(count("order_line")).isZero();
    }

    @Test
    void generatesACorrelationIdWhenMissingOrInvalid() {
        assertThat(correlationOf(post("k1", null, ORDER))).hasSize(36);
        assertThat(correlationOf(post("k2", "not valid!", ORDER))).hasSize(36);
        assertThat(correlationOf(post("k3", "x".repeat(65), ORDER))).hasSize(36);
    }

    @Test
    void returnsNotFoundForUnknownOrders() {
        assertThat(get(SHOP, UUID.randomUUID().toString())).hasStatus(404);
    }

    @Test
    void separatesTheKeysAndOrdersOfEachClient() {
        MvcTestResult shop = post(SHOP, "key", null, ORDER);
        MvcTestResult marketplace = post(MARKETPLACE, "key", null, OTHER_ORDER);

        assertThat(marketplace).hasStatus(202);
        assertThat(read(marketplace, "$.orderId")).isNotEqualTo(read(shop, "$.orderId"));
        assertThat(get(MARKETPLACE, read(marketplace, "$.orderId"))).hasStatusOk();
        assertThat(get(MARKETPLACE, read(shop, "$.orderId"))).hasStatus(404);
        assertThat(count("orders")).isEqualTo(2);
    }

    @Test
    void requiresAValidTokenWithPermission() {
        for (String invalid : IDENTITY.invalidBearers("shop", "orders:write")) {
            assertThat(post(invalid, "key", null, ORDER)).hasStatus(401);
        }
        assertThat(post("", "key", null, ORDER)).hasStatus(401);
        assertThat(post(IDENTITY.bearer("shop", "events:read"), "key", null, ORDER)).hasStatus(403);
        assertThat(count("orders")).isZero();
    }

    @Test
    void onlyHealthIsPublic() {
        assertThat(http.get().uri("/actuator/health")).hasStatusOk().bodyJson().doesNotHavePath("$.components");
        assertThat(http.get().uri("/actuator/metrics")).hasStatus(401);
        assertThat(http.get().uri("/actuator/metrics").header("Authorization", SHOP)).hasStatus(403);
        assertThat(http.get().uri("/actuator/metrics").header("Authorization", IDENTITY.bearer("m", "metrics:read")))
                .hasStatusOk();
    }

    private MvcTestResult get(String token, String orderId) {
        return http.get().uri("/api/v1/orders/{id}", orderId).header("Authorization", token).exchange();
    }

    private MvcTestResult post(String key, String correlationId, String body) {
        return post(SHOP, key, correlationId, body);
    }

    private MvcTestResult post(String token, String key, String correlationId, String body) {
        var request = http.post().uri("/api/v1/orders").header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request = request.header("Idempotency-Key", key);
        }
        if (correlationId != null) {
            request = request.header("X-Correlation-Id", correlationId);
        }
        return request.exchange();
    }

    private static String correlationOf(MvcTestResult response) {
        return response.getResponse().getHeader("X-Correlation-Id");
    }

    private static String read(MvcTestResult response, String path) {
        try {
            return JsonPath.read(response.getResponse().getContentAsString(), path).toString();
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
