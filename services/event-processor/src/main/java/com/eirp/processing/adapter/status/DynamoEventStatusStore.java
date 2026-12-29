package com.eirp.processing.adapter.status;

import com.eirp.processing.adapter.status.DynamoConfiguration.DynamoProperties;
import com.eirp.processing.application.EventStatusStore;
import com.eirp.processing.domain.EventStatus;
import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;

/**
 * Una partición por evento: el elemento SUMMARY guarda el estado actual y cada H#... un cambio de estado.
 * Las claves son deterministas, así que repetir una escritura no duplica el historial.
 */
@Component
class DynamoEventStatusStore implements EventStatusStore {

    private static final String SUMMARY = "SUMMARY";

    private final DynamoDbClient dynamo;
    private final DynamoProperties properties;

    DynamoEventStatusStore(DynamoDbClient dynamo, DynamoProperties properties) {
        this.dynamo = dynamo;
        this.properties = properties;
    }

    @PostConstruct
    @SuppressWarnings("unchecked") // Los varargs genéricos del SDK de AWS.
    void createTableIfConfigured() {
        if (!properties.createTable()) {
            return;
        }
        try {
            dynamo.createTable(table -> table.tableName(properties.table())
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(
                            a -> a.attributeName("eventId").attributeType(ScalarAttributeType.S),
                            a -> a.attributeName("item").attributeType(ScalarAttributeType.S))
                    .keySchema(
                            k -> k.attributeName("eventId").keyType(KeyType.HASH),
                            k -> k.attributeName("item").keyType(KeyType.RANGE)));
        } catch (ResourceInUseException e) {
            // Ya existe.
        }
    }

    @Override
    public void record(Transition transition) {
        try {
            putHistory(transition);
            updateSummary(transition);
        } catch (SdkException e) {
            throw new UnavailableException(e);
        }
    }

    private void putHistory(Transition t) {
        // Un estado definitivo ocurre una sola vez, sea cual sea el intento que lo vuelva a comunicar.
        String item = t.status().terminal() ? "H#" + t.status()
                : "H#%03d#%03d#%s".formatted(t.delivery().replay(), t.delivery().attempt(), t.status());
        Map<String, AttributeValue> values = new HashMap<>();
        values.put("eventId", text(t.eventId().toString()));
        values.put("item", text(item));
        values.put("status", text(t.status().name()));
        values.put("replay", number(t.delivery().replay()));
        values.put("attempt", number(t.delivery().attempt()));
        values.put("occurredAt", text(t.occurredAt().toString()));
        if (t.reason() != null) {
            values.put("reason", text(t.reason()));
        }
        ignoringFailedCondition(() -> dynamo.putItem(put -> put.tableName(properties.table())
                .item(values)
                .conditionExpression("attribute_not_exists(eventId)")));
    }

    private void updateSummary(Transition t) {
        Map<String, AttributeValue> values = new HashMap<>();
        values.put(":status", text(t.status().name()));
        values.put(":replays", number(t.delivery().replay()));
        values.put(":attempts", number(t.delivery().attempt()));
        values.put(":correlationId", text(t.correlationId()));
        values.put(":processed", text(EventStatus.PROCESSED.name()));
        values.put(":rejected", text(EventStatus.REJECTED.name()));
        // Nada reemplaza a un estado definitivo, ni un intento antiguo a uno posterior.
        String condition = "attribute_not_exists(eventId) OR (NOT #status IN (:processed, :rejected)"
                + (t.status().terminal() ? ")" : " AND (replays < :replays OR (replays = :replays AND attempts <= :attempts)))");
        ignoringFailedCondition(() -> dynamo.updateItem(update -> update.tableName(properties.table())
                .key(Map.of("eventId", text(t.eventId().toString()), "item", text(SUMMARY)))
                .updateExpression("SET #status = :status, replays = :replays, attempts = :attempts, "
                        + "correlationId = :correlationId")
                .conditionExpression(condition)
                .expressionAttributeNames(Map.of("#status", "status"))
                .expressionAttributeValues(values)));
    }

    @Override
    public Optional<EventView> find(UUID eventId) {
        List<Map<String, AttributeValue>> items = new ArrayList<>();
        try {
            dynamo.queryPaginator(query -> query.tableName(properties.table())
                            .consistentRead(true)
                            .keyConditionExpression("eventId = :id")
                            .expressionAttributeValues(Map.of(":id", text(eventId.toString()))))
                    .items()
                    .forEach(items::add);
        } catch (SdkException e) {
            throw new UnavailableException(e);
        }
        List<HistoryEntry> history = items.stream()
                .filter(item -> !SUMMARY.equals(item.get("item").s()))
                .map(item -> new HistoryEntry(
                        EventStatus.valueOf(item.get("status").s()),
                        Integer.parseInt(item.get("replay").n()),
                        Integer.parseInt(item.get("attempt").n()),
                        item.containsKey("reason") ? item.get("reason").s() : null,
                        Instant.parse(item.get("occurredAt").s())))
                .sorted(Comparator.comparing(HistoryEntry::occurredAt))
                .toList();
        return items.stream()
                .filter(item -> SUMMARY.equals(item.get("item").s()))
                .findFirst()
                .map(summary -> new EventView(
                        eventId,
                        summary.get("correlationId").s(),
                        EventStatus.valueOf(summary.get("status").s()),
                        Integer.parseInt(summary.get("replays").n()),
                        Integer.parseInt(summary.get("attempts").n()),
                        history));
    }

    private static void ignoringFailedCondition(Runnable write) {
        try {
            write.run();
        } catch (ConditionalCheckFailedException e) {
            // La escritura ya se había hecho o hay un estado posterior.
        }
    }

    private static AttributeValue text(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue number(int value) {
        return AttributeValue.fromN(Integer.toString(value));
    }
}
