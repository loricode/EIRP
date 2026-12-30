package com.eirp.gateway.routing;

import org.apache.hc.core5.util.TimeValue;
import org.springframework.boot.http.client.HttpComponentsClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.autoconfigure.ClientHttpRequestFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class HttpClientConfiguration {

    /**
     * Un proxy debe pasar cada petición una sola vez y tal como llega. Por defecto, este cliente repite algunas,
     * sigue redirecciones, descomprime respuestas y comparte las cookies entre todos los usuarios.
     */
    @Bean
    ClientHttpRequestFactoryBuilderCustomizer<HttpComponentsClientHttpRequestFactoryBuilder> transparentProxy(
            GatewayProperties properties) {
        // El doble: una llamada libera su permiso cuando llega la respuesta, antes de terminar de copiarla.
        int connections = properties.maxConcurrentCalls() * 2;
        return builder -> builder
                .withHttpClientCustomizer(client -> client
                        .disableAutomaticRetries()
                        .disableRedirectHandling()
                        .disableContentCompression()
                        .disableCookieManagement())
                // Sin reintentos, una conexión guardada de antes de reiniciar el servicio daría un error.
                .withConnectionConfigCustomizer(connection -> connection
                        .setValidateAfterInactivity(TimeValue.ofMilliseconds(100)))
                .withConnectionManagerCustomizer(pool -> pool
                        .setMaxConnPerRoute(connections)
                        .setMaxConnTotal(connections * properties.destinations().size()));
    }
}
