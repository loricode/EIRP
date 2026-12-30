package com.eirp.gateway.routing;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * @param destinations servicios por nombre; cada uno tiene su propia protección
 * @param maxConcurrentCalls llamadas simultáneas a cada servicio
 * @param uploadTimeout plazo para recibir el cuerpo de una petición
 */
@ConfigurationProperties("eirp.gateway")
record GatewayProperties(
        Map<String, Destination> destinations,
        int maxConcurrentCalls,
        DataSize maxBodySize,
        Duration uploadTimeout,
        Breaker breaker) {

    record Destination(URI url, List<String> paths) {}

    /**
     * @param window llamadas recientes que se tienen en cuenta
     * @param minimumCalls con menos llamadas no se decide nada
     * @param failurePercentage porcentaje de llamadas fallidas, o de llamadas lentas, que lo abre
     * @param trialCalls peticiones de prueba tras {@code openFor}
     */
    record Breaker(
            int window, int minimumCalls, int failurePercentage, Duration slowCall, Duration openFor, int trialCalls) {}
}
