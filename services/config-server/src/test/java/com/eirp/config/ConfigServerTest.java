package com.eirp.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@AutoConfigureMockMvc
@SpringBootTest(properties = "CONFIG_SERVER_PASSWORD=test-password")
class ConfigServerTest {

    private static final Path CONFIG = Path.of("../../config");
    /** Valores que solo tienen sentido en la configuración central: un cliente concreto. */
    private static final String PER_CLIENT = "eirp.limits.clients.";

    @Autowired
    MockMvcTester http;

    @Test
    void requiresItsCredentials() {
        assertThat(http.get().uri("/order-service/default")).hasStatus(401);
        assertThat(http.get().uri("/order-service/default").headers(headers -> headers.setBasicAuth("config", "other")))
                .hasStatus(401);
        assertThat(http.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void servesTheValuesOfEachService() {
        assertThat(http.get().uri("/order-service/default").headers(ConfigServerTest::credentials))
                .hasStatusOk()
                .bodyText()
                .contains("eirp.outbox.batch-size", "spring.transaction.default-timeout")
                .doesNotContain("eirp.replay.batch-size");
    }

    /** Un nombre mal escrito no daría error: el servicio usaría su valor por defecto. */
    @ParameterizedTest
    @ValueSource(strings = {"api-gateway", "order-service", "event-processor", "operations-service"})
    void onlyOverridesValuesThatTheServiceHas(String service) throws IOException {
        Map<String, Object> packaged = read(Path.of("..", service, "src/main/resources/application.yaml"));

        assertThat(read(CONFIG.resolve(service + ".yaml")).keySet())
                .filteredOn(name -> !name.startsWith(PER_CLIENT))
                .isNotEmpty()
                .allSatisfy(name -> assertThat(packaged).containsKey(name));
        if (!service.equals("api-gateway")) {
            assertThat(packaged).containsKeys(read(CONFIG.resolve("application.yaml")).keySet().toArray(String[]::new));
        }
    }

    @Test
    void containsNoSecrets() throws IOException {
        try (Stream<Path> files = Files.list(CONFIG)) {
            for (Path file : files.toList()) {
                assertThat(read(file).keySet()).as(file.toString())
                        .noneMatch(name -> name.matches("(?i).*(password|secret|token|credential).*"));
            }
        }
    }

    private static void credentials(HttpHeaders headers) {
        headers.setBasicAuth("config", "test-password");
    }

    private static Map<String, Object> read(Path file) throws IOException {
        List<org.springframework.core.env.PropertySource<?>> documents =
                new YamlPropertySourceLoader().load(file.toString(), new FileSystemResource(file));
        Map<String, Object> values = new java.util.HashMap<>();
        for (var document : documents) {
            var source = (EnumerablePropertySource<?>) document;
            for (String name : source.getPropertyNames()) {
                values.put(name, source.getProperty(name));
            }
        }
        return values;
    }
}
