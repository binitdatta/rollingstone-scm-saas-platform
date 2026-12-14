package com.rollingstone.scm.audit.ingestion;

import java.util.List;

/**
 * An incoming audit message that can never be stored as it is (malformed JSON, contract violation). Kafka records
 * that raise it are recorded in {@code audit_ingestion_failure} and skipped, so one bad producer cannot block a
 * partition; REST callers receive 400 with the same violation list.
 */
public class InvalidAuditEventException extends RuntimeException {

    private final String errorCode;
    private final List<String> violations;

    public InvalidAuditEventException(String errorCode, String message, List<String> violations) {
        super(message);
        this.errorCode = errorCode;
        this.violations = violations == null ? List.of() : List.copyOf(violations);
    }

    public InvalidAuditEventException(String errorCode, String message) {
        this(errorCode, message, List.of());
    }

    public String errorCode() {
        return errorCode;
    }

    public List<String> violations() {
        return violations;
    }

    /** Message safe to store and show: no payload content, bounded length. */
    public String sanitized() {
        String text = getMessage() + (violations.isEmpty() ? "" : ": " + String.join("; ", violations));
        return text.length() > 1000 ? text.substring(0, 997) + "..." : text;
    }
}
