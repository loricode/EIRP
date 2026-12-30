package com.eirp.operations.adapter.changes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eirp.operations.change.Change;
import com.eirp.operations.change.Change.Type;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ChangeNotifierTest {

    private final List<Map<String, ?>> sent = new CopyOnWriteArrayList<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile boolean hung;
    private volatile boolean broken;
    private final ChangeNotifier notifier = new ChangeNotifier(message -> {
        if (hung) {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (broken) {
            throw new IllegalStateException("no broker");
        }
        sent.add(message);
    });

    @AfterEach
    void stop() {
        notifier.destroy();
    }

    @Test
    void sendsManyChangesTogetherAndEachOneOnce() {
        for (int i = 0; i < 100; i++) {
            notifier.changed(new Change(Type.FAILURE, "a"));
            notifier.changed(new Change(Type.INCIDENT, "b"));
        }
        await().until(() -> !sent.isEmpty());
        assertThat(sent.getFirst().get("changes"))
                .isEqualTo(List.of(Map.of("type", "failure", "id", "a"), Map.of("type", "incident", "id", "b")));
    }

    @Test
    void aHungBrokerNeverDelaysTheOperationNorFillsTheMemory() {
        hung = true;
        long start = System.nanoTime();
        for (int i = 0; i < 100_000; i++) {
            notifier.changed(new Change(Type.FAILURE, "f" + i));
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

        hung = false;
        release.countDown();
        notifier.changed(new Change(Type.FAILURE, "last"));
        await().until(() -> !sent.isEmpty());
        assertThat(sent).allSatisfy(message -> assertThat((List<?>) message.get("changes")).hasSizeLessThanOrEqualTo(500));
    }

    @Test
    void keepsWorkingAfterAFailure() {
        broken = true;
        notifier.changed(new Change(Type.FAILURE, "lost"));
        await().pollDelay(Duration.ofMillis(500)).until(() -> true);
        broken = false;
        notifier.changed(new Change(Type.FAILURE, "next"));
        await().until(() -> !sent.isEmpty());
        assertThat(sent.getFirst().toString()).contains("next").doesNotContain("lost");
    }
}
