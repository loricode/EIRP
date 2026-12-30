package com.eirp.gateway.limits;

import java.util.Map;

/**
 * @param standard límite de cualquier cliente que no tenga uno propio
 * @param clients límites propios, por identificador del sistema (azp)
 */
public record Limits(Rate standard, Map<String, Rate> clients) {

    public Limits {
        if (standard == null) {
            throw new IllegalArgumentException("The standard limit is missing");
        }
        clients = clients == null ? Map.of() : Map.copyOf(clients);
    }

    Rate of(String client) {
        return client == null ? standard : clients.getOrDefault(client, standard);
    }

    /** @param burst peticiones que pueden llegar de golpe tras un periodo sin uso */
    public record Rate(int perSecond, int burst) {

        private static final int MAX = 100_000;

        public Rate {
            if (perSecond < 1 || perSecond > MAX || burst < 1 || burst > MAX) {
                throw new IllegalArgumentException("per-second and burst must be between 1 and " + MAX);
            }
        }
    }
}
