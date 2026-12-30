package com.eirp.gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Servicio simulado. Atiende cada petición en su propio hilo para no ser él quien limite. */
final class StubService {

    final AtomicInteger received = new AtomicInteger();
    volatile HttpHandler behaviour;
    private HttpServer server;
    private int port;

    StubService() {
        start();
        reset();
    }

    void stop() {
        server.stop(0);
    }

    /** Vuelve a usar el mismo puerto. */
    void start() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
            port = server.getAddress().getPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            received.incrementAndGet();
            behaviour.handle(exchange);
        });
        server.start();
    }

    void reset() {
        behaviour = exchange -> answer(exchange, 200, "{}");
        received.set(0);
    }

    String url() {
        return "http://127.0.0.1:" + port;
    }

    static void answer(HttpExchange exchange, int status, String body) throws IOException {
        byte[] content = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, content.length);
        exchange.getResponseBody().write(content);
        exchange.close();
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
