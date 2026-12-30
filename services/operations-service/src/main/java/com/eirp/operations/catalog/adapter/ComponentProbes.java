package com.eirp.operations.catalog.adapter;

import com.eirp.operations.adapter.ServiceIdentity;
import com.eirp.operations.catalog.application.ComponentProbe;
import com.eirp.operations.catalog.domain.Component;
import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Cada componente debe contestar algo propio: un contenedor colgado también acepta conexiones. Usa clientes sin
 * instrumentar, porque una comprobación periódica no es una operación que interese trazar.
 */
@org.springframework.stereotype.Component
@EnableConfigurationProperties(ComponentProbes.Settings.class)
class ComponentProbes implements ComponentProbe {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofMillis(2_500);

    private final Settings settings;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    private final RestClient services;
    private final RestClient configServer;
    private final DataSourceProperties database;
    private final ConnectionFactory broker = new ConnectionFactory();
    private Connection oracle;

    ComponentProbes(
            Settings settings,
            ServiceIdentity identity,
            DataSourceProperties database,
            @Value("${spring.rabbitmq.host}") String brokerHost,
            @Value("${spring.rabbitmq.port}") int brokerPort,
            @Value("${spring.rabbitmq.username}") String brokerUser,
            @Value("${spring.rabbitmq.password}") String brokerPassword,
            @Value("${spring.cloud.config.username}") String configUser,
            @Value("${spring.cloud.config.password}") String configPassword) {
        this.settings = settings;
        this.database = database;
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(READ_TIMEOUT);
        this.services = RestClient.builder().requestFactory(requests).requestInterceptor(identity.tokens()).build();
        this.configServer = RestClient.builder()
                .requestFactory(requests)
                .defaultHeaders(headers -> headers.setBasicAuth(configUser, configPassword))
                .build();
        broker.setHost(brokerHost);
        broker.setPort(brokerPort);
        broker.setUsername(brokerUser);
        broker.setPassword(brokerPassword);
        broker.setConnectionTimeout((int) CONNECT_TIMEOUT.toMillis());
        broker.setHandshakeTimeout((int) CONNECT_TIMEOUT.toMillis());
        broker.setAutomaticRecoveryEnabled(false);
    }

    @Override
    public void check(Component component) throws Exception {
        switch (component.name()) {
            case "oracle" -> checkOracle();
            case "rabbitmq" -> broker.newConnection("eirp-health").abort(1_000);
            default -> checkHttp(settings.address(component) + settings.healthPath(component));
        }
    }

    private void checkHttp(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(READ_TIMEOUT).build();
        int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        // DynamoDB responde 400 a una petición sin firmar: contesta, que es lo que se pregunta.
        if (status >= 500) {
            throw new IOException("HTTP " + status);
        }
    }

    /** Con una conexión propia: que el grupo esté agotado no significa que Oracle no responda. */
    private synchronized void checkOracle() throws SQLException {
        try {
            if (oracle == null) {
                Properties options = new Properties();
                options.put("user", database.determineUsername());
                options.put("password", database.determinePassword());
                options.put("oracle.net.CONNECT_TIMEOUT", String.valueOf(CONNECT_TIMEOUT.toMillis()));
                options.put("oracle.jdbc.ReadTimeout", String.valueOf(READ_TIMEOUT.toMillis()));
                oracle = DriverManager.getConnection(database.determineUrl(), options);
            }
            try (Statement statement = oracle.createStatement()) {
                statement.execute("SELECT 1 FROM DUAL");
            }
        } catch (SQLException e) {
            Connection broken = oracle;
            oracle = null;
            if (broken != null) {
                broken.abort(Runnable::run);
            }
            throw e;
        }
    }

    @Override
    public String version(Component component) {
        RestClient client = component.name().equals("config-server") ? configServer : services;
        Info info = client.get().uri(settings.address(component) + "/actuator/info").retrieve().body(Info.class);
        return info == null || info.build() == null ? null : info.build().version();
    }

    private record Info(Build build) {
        private record Build(String version) {}
    }

    /** {@code healthPaths}: para los componentes que no son servicios de la plataforma. */
    @ConfigurationProperties("eirp.catalog")
    record Settings(Map<String, String> addresses, Map<String, String> healthPaths) {

        String address(Component component) {
            String address = addresses.get(component.name());
            if (address == null) {
                throw new IllegalStateException("eirp.catalog.addresses has no entry for " + component.name());
            }
            return address;
        }

        String healthPath(Component component) {
            return healthPaths.getOrDefault(component.name(), "/actuator/health/liveness");
        }
    }
}
