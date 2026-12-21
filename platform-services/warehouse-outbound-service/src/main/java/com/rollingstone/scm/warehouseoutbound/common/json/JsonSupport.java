package com.rollingstone.scm.warehouseoutbound.common.json;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON helpers for MySQL {@code JSON} columns (stored as validated strings) and for request hashing.
 */
@Component
public class JsonSupport {

    private final JsonMapper mapper;

    public JsonSupport(JsonMapper mapper) {
        this.mapper = mapper;
    }

    /** Serializes a value for a JSON column; null stays SQL NULL. */
    public String write(Object value) {
        if (value == null) {
            return null;
        }
        return mapper.writeValueAsString(value);
    }

    /** Parses a JSON column for API responses; malformed stored JSON is impossible (MySQL validates it). */
    public JsonNode read(String json) {
        if (json == null) {
            return null;
        }
        return mapper.readTree(json);
    }

    /** Parses user-entered JSON text (Thymeleaf forms); rejects invalid documents with a 400. */
    public JsonNode parseUserJson(String field, String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(text);
        } catch (JacksonException e) {
            throw new ApiException.BadRequest("INVALID_JSON", field + " is not a valid JSON document");
        }
    }

    public String pretty(String json) {
        if (json == null) {
            return "";
        }
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(mapper.readTree(json));
    }

    /** SHA-256 of the canonical JSON of a request; used to detect Idempotency-Key reuse with a different body. */
    public byte[] sha256OfJson(Object value) {
        return sha256(value == null ? "" : mapper.writeValueAsString(value));
    }

    /**
     * The same JSON with object keys sorted and numbers re-parsed, compact. A JSON column (MySQL) stores its own
     * normalized text, so hashes of stored documents are taken over this form, which survives that round trip.
     */
    public String canonical(String json) {
        return mapper.writeValueAsString(sorted(read(json)));
    }

    private JsonNode sorted(JsonNode n) {
        if (n.isObject()) {
            java.util.TreeMap<String, JsonNode> m = new java.util.TreeMap<>();
            n.properties().forEach(e -> m.put(e.getKey(), e.getValue()));
            tools.jackson.databind.node.ObjectNode o = mapper.createObjectNode();
            m.forEach((k, v) -> o.set(k, sorted(v)));
            return o;
        }
        if (n.isArray()) {
            tools.jackson.databind.node.ArrayNode a = mapper.createArrayNode();
            n.forEach(c -> a.add(sorted(c)));
            return a;
        }
        return n;
    }

    public static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public JsonMapper mapper() {
        return mapper;
    }
}
