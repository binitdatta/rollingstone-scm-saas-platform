package com.rollingstone.scm.audit.ingestion;

import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Safety net against secrets in audit data: replaces the value of any JSON field whose NAME looks like a credential
 * with {@code "[REDACTED]"}, at every nesting level. ("Store no access tokens, passwords, raw prompts or unredacted
 * sensitive payloads" - schema file.) Producers remain responsible for redacting by meaning; this catches mistakes.
 */
@Component
public class Redactor {

    public static final String MASK = "[REDACTED]";

    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i).*(password|passwd|pwd|secret|token|credential|authorization|api[-_]?key|private[-_]?key|"
                    + "client[-_]?secret|session[-_]?id|cookie|ssn|social[-_]?security|card[-_]?number|cvv|iban).*");

    public JsonNode redact(JsonNode node) {
        if (node == null || node.isNull()) {
            return node;
        }
        JsonNode copy = node.deepCopy();
        walk(copy);
        return copy;
    }

    public static boolean isSensitiveName(String fieldName) {
        return fieldName != null && SENSITIVE.matcher(fieldName).matches();
    }

    private void walk(JsonNode node) {
        if (node instanceof ObjectNode obj) {
            // Copy first: values are replaced while walking.
            for (Map.Entry<String, JsonNode> field : new java.util.ArrayList<>(obj.properties())) {
                if (isSensitiveName(field.getKey()) && !field.getValue().isNull()) {
                    obj.put(field.getKey(), MASK);
                } else {
                    walk(field.getValue());
                }
            }
        } else if (node instanceof ArrayNode arr) {
            arr.forEach(this::walk);
        }
    }
}
