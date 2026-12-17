package de.seschiessl.migrationconsumer.apply;

import java.util.HashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Reads the JSON that Debezium writes (converter without the schema in every message). */
public final class EventParser {

    private final ObjectMapper mapper = JsonMapper.builder().build();

    /** An event of a table topic; null for a tombstone (an empty value). */
    public ChangeEvent parseChange(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        JsonNode root = mapper.readTree(json);
        JsonNode source = root.required("source");
        JsonNode transaction = root.get("transaction");
        return new ChangeEvent(
                source.required("schema").asString(), source.required("table").asString(),
                Op.of(root.required("op").asString()),
                fields(root.get("before")), fields(root.get("after")),
                source.path("txId").asLong(0), source.path("lsn").asLong(0),
                transaction == null || transaction.isNull() ? 0 : transaction.path("total_order").asInt(0),
                "true".equals(source.path("snapshot").asString("false")) || source.path("snapshot").asBoolean(false));
    }

    /** An event of the transaction topic. */
    public TransactionMarker parseTransaction(String json) {
        JsonNode root = mapper.readTree(json);
        String id = root.required("id").asString();
        long txId = Long.parseLong(id.substring(0, id.indexOf(':')));
        TransactionMarker.Kind kind = TransactionMarker.Kind.valueOf(root.required("status").asString());
        Map<String, Integer> perTable = new HashMap<>();
        JsonNode collections = root.get("data_collections");
        if (collections != null && collections.isArray()) {
            for (JsonNode c : collections) {
                perTable.put(c.required("data_collection").asString(), c.required("event_count").asInt());
            }
        }
        return new TransactionMarker(kind, txId, root.path("event_count").asInt(0), perTable, root.path("ts_ms").asLong(0));
    }

    private static Map<String, JsonNode> fields(JsonNode node) {
        Map<String, JsonNode> result = new java.util.LinkedHashMap<>();
        if (node != null && node.isObject()) {
            node.properties().forEach(e -> result.put(e.getKey(), e.getValue()));
        }
        return result;
    }
}
