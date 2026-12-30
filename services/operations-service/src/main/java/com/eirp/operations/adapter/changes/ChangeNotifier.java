package com.eirp.operations.adapter.changes;

import com.eirp.operations.change.Change;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Avisa de los cambios ya confirmados. Es solo una ayuda: si un aviso se pierde, las consolas lo descubren en su
 * siguiente consulta. Por eso no usa el outbox ni reintenta, y nunca hace esperar a quien hizo el cambio.
 */
@Component
class ChangeNotifier implements DisposableBean {

    /** Lo que se junta antes de enviarlo. Reprocesar 100 fallos es un solo aviso. */
    private static final long GATHERING_MILLIS = 200;
    private static final int MAX_PENDING = 500;

    private static final Logger log = LoggerFactory.getLogger(ChangeNotifier.class);

    private final Channel channel;
    private final Set<Change> pending = new LinkedHashSet<>();
    private final Thread sender;
    private boolean failing;

    ChangeNotifier(Channel channel) {
        this.channel = channel;
        this.sender = Thread.ofPlatform().daemon().name("change-notifier").start(this::send);
    }

    /** Sin transacción también se avisa: la salud de un componente no se guarda en Oracle. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void changed(Change change) {
        synchronized (pending) {
            if (pending.size() < MAX_PENDING) {
                pending.add(change);
                pending.notifyAll();
            }
        }
    }

    private void send() {
        try {
            while (true) {
                List<Change> changes = next();
                try {
                    channel.send(Map.of("changes", changes.stream().map(ChangeNotifier::describe).toList()));
                    failing = false;
                } catch (RuntimeException e) {
                    if (!failing) {
                        log.warn("Changes are not being notified. Consoles will notice them later: {}", e.toString());
                    }
                    failing = true;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private List<Change> next() throws InterruptedException {
        synchronized (pending) {
            while (pending.isEmpty()) {
                pending.wait();
            }
        }
        Thread.sleep(GATHERING_MILLIS);
        synchronized (pending) {
            List<Change> changes = new ArrayList<>(pending);
            pending.clear();
            return changes;
        }
    }

    private static Map<String, String> describe(Change change) {
        return Map.of("type", change.type().name().toLowerCase(Locale.ROOT), "id", change.id());
    }

    @Override
    public void destroy() {
        sender.interrupt();
    }

    /** Puede bloquearse y puede fallar. */
    interface Channel {
        void send(Map<String, ?> message);
    }
}
