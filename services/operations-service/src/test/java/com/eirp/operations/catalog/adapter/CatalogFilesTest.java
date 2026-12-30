package com.eirp.operations.catalog.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.catalog.domain.Catalog.Effect;
import com.eirp.operations.catalog.domain.Catalog.Impact;
import com.eirp.operations.catalog.domain.Component;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.yaml.snakeyaml.Yaml;

/** El catálogo, las guías y las reglas de alerta son archivos distintos que deben nombrar lo mismo. */
class CatalogFilesTest {

    private static final Path ROOT = Path.of("../..");

    private final Catalog catalog = read();
    private final Set<String> names =
            catalog.components().stream().map(Component::name).collect(Collectors.toSet());

    @Test
    void impactOfTheRealCatalog() {
        assertThat(catalog.impactOf("oracle")).contains(
                new Impact("order-service", Effect.UNAVAILABLE), new Impact("api-gateway", Effect.DEGRADED));
        assertThat(catalog.impactOf("rabbitmq")).contains(
                new Impact("order-service", Effect.DEGRADED), new Impact("event-processor", Effect.UNAVAILABLE));
    }

    @Test
    void everyServiceIsInTheCatalog() throws Exception {
        Matcher service = Pattern.compile("(?m)^  ([a-z-]+):\\R(?:    .*\\R|\\R)")
                .matcher(Files.readString(ROOT.resolve("compose.yaml")).split("\\nservices:")[1].split("\\nvolumes:")[0]);
        assertThat(service.results().map(found -> found.group(1))).containsExactlyInAnyOrderElementsOf(names);
    }

    @Test
    void everyRunbookExists() throws Exception {
        for (Component component : catalog.components()) {
            String[] link = component.runbook().split("#");
            assertThat(Files.readString(ROOT.resolve(link[0])).lines()).as(component.name())
                    .contains("## " + link[1]);
        }
    }

    @Test
    void alertRulesAreComplete() throws Exception {
        List<Map<String, Object>> rules = rules();
        assertThat(rules).extracting(rule -> rule.get("title")).containsExactlyInAnyOrder(
                "ComponentDown", "OperationsServiceDown", "HighErrorRate", "CircuitOpen", "OutboxDelayed",
                "FailuresPending", "QueueBacklog", "Watchdog");
        for (Map<String, Object> rule : rules) {
            boolean watchdog = rule.get("title").equals("Watchdog");
            assertThat(rule.get("keepFiringFor")).as(rule.toString()).isEqualTo(watchdog ? null : "1m");
            assertThat(rule.get("noDataState")).as(rule.toString()).isEqualTo(watchdog ? "OK" : "KeepLast");
            assertThat(rule.get("labels").toString()).matches("\\{severity=(warning|critical)}");
        }
    }

    @Test
    void alertRulesNameComponentsOfTheCatalog() throws Exception {
        String text = Files.readString(ROOT.resolve("infra/observability/alerts.yaml"));
        List<String> named = Pattern.compile("\"component\", \"([a-z-]+)\"").matcher(text).results()
                .map(found -> found.group(1)).toList();
        assertThat(named).isNotEmpty().isSubsetOf(names);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rules() throws Exception {
        Map<String, Object> file = new Yaml().load(Files.readString(ROOT.resolve("infra/observability/alerts.yaml")));
        var group = ((List<Map<String, Object>>) file.get("groups")).getFirst();
        return (List<Map<String, Object>>) group.get("rules");
    }

    private static Catalog read() {
        try {
            return CatalogConfiguration.read(new FileSystemResource(ROOT.resolve("catalog/components.yaml")));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
