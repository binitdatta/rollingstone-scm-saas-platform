package com.rollingstone.scm.audit.event;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.audit.common.json.JsonSupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Computes the integrity hash of an {@link AuditRecord}: SHA-256 over a canonical JSON form in which
 * <ul>
 *   <li>every object's keys are sorted, at every nesting level (so MySQL's own JSON key re-ordering is irrelevant);</li>
 *   <li>absent values are written as explicit {@code null} (so "missing" and "null" cannot be swapped);</li>
 *   <li>timestamps are truncated to microseconds, the precision of {@code DATETIME(6)};</li>
 *   <li>decimals are written without trailing zeros.</li>
 * </ul>
 * The same canonicalization is used when a record is stored and when it is rebuilt from the database for
 * verification, so a mismatch means a stored row was changed after ingestion.
 */
@Component
public class AuditRecordHasher {

    public static final String ALGORITHM = "SHA-256 over canonical JSON (sorted keys, explicit nulls, micro-second time)";

    private final JsonMapper mapper;

    public AuditRecordHasher(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public byte[] hash(AuditRecord r) {
        return JsonSupport.sha256(canonicalJson(r));
    }

    public static String hex(byte[] bytes) {
        return bytes == null ? null : HexFormat.of().formatHex(bytes);
    }

    /** Canonical JSON text of the whole record. Package-visible for tests. */
    String canonicalJson(AuditRecord r) {
        Map<String, Object> m = new TreeMap<>();
        m.put("eventId", r.eventId());
        m.put("tenantId", r.tenantId());
        m.put("category", name(r.category()));
        m.put("eventType", r.eventType());
        m.put("schemaVersion", r.schemaVersion());
        m.put("sourceService", r.sourceService());
        m.put("sourceInstance", r.sourceInstance());
        m.put("environment", r.environment());
        m.put("actorType", name(r.actorType()));
        m.put("actorIssuer", r.actorIssuer());
        m.put("actorSubject", r.actorSubject());
        m.put("actorClientId", r.actorClientId());
        m.put("actionName", r.actionName());
        m.put("resourceType", r.resourceType());
        m.put("resourceId", r.resourceId());
        m.put("outcome", name(r.outcome()));
        m.put("severity", name(r.severity()));
        m.put("reasonCode", r.reasonCode());
        m.put("correlationId", r.correlationId());
        m.put("traceId", r.traceId());
        m.put("spanId", r.spanId());
        m.put("occurredAt", time(r.occurredAt()));
        m.put("metadata", canonical(r.metadata()));
        m.put("dataClassification", name(r.dataClassification()));
        m.put("http", http(r.http()));
        m.put("security", security(r.security()));
        m.put("ai", ai(r.ai()));
        List<Object> changes = new ArrayList<>();
        for (AuditRecord.DataChange c : r.dataChanges()) {
            Map<String, Object> cm = new TreeMap<>();
            cm.put("entityType", c.entityType());
            cm.put("entityId", c.entityId());
            cm.put("operation", name(c.operation()));
            cm.put("changedFields", canonical(c.changedFields()));
            cm.put("beforeRedacted", canonical(c.beforeRedacted()));
            cm.put("afterRedacted", canonical(c.afterRedacted()));
            changes.add(cm);
        }
        m.put("dataChanges", changes);
        return mapper.writeValueAsString(m);
    }

    /**
     * A JSON document with sorted keys at every level, as text: what is written to the MySQL JSON columns, so the
     * value stored is the value hashed.
     */
    public String canonicalText(JsonNode node) {
        return node == null || node.isNull() ? null : mapper.writeValueAsString(canonical(node));
    }

    /** Sorted-key plain Java structure (TreeMap / ArrayList / scalars) for a JSON node. */
    Object canonical(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        return sortKeys(mapper.convertValue(node, Object.class));
    }

    @SuppressWarnings("unchecked")
    private static Object sortKeys(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), sortKeys(v)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(v -> out.add(sortKeys(v)));
            return out;
        }
        if (value instanceof BigDecimal d) {
            return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
        }
        return value;
    }

    private Map<String, Object> http(AuditRecord.HttpDetail h) {
        if (h == null) {
            return null;
        }
        Map<String, Object> m = new TreeMap<>();
        m.put("httpMethod", h.httpMethod());
        m.put("routeTemplate", h.routeTemplate());
        m.put("statusCode", h.statusCode());
        m.put("sourceIp", h.sourceIp());
        m.put("userAgent", h.userAgent());
        m.put("durationMs", h.durationMs());
        m.put("requestId", h.requestId());
        return m;
    }

    private Map<String, Object> security(AuditRecord.SecurityDetail s) {
        if (s == null) {
            return null;
        }
        Map<String, Object> m = new TreeMap<>();
        m.put("authenticationMethod", s.authenticationMethod());
        m.put("authorizationPolicy", s.authorizationPolicy());
        m.put("decision", name(s.decision()));
        m.put("tokenIdHash", s.tokenIdHash());
        m.put("sessionIdHash", s.sessionIdHash());
        m.put("requestedScopes", canonical(s.requestedScopes()));
        m.put("grantedScopes", canonical(s.grantedScopes()));
        m.put("failureCode", s.failureCode());
        return m;
    }

    private Map<String, Object> ai(AuditRecord.AiDetail a) {
        if (a == null) {
            return null;
        }
        Map<String, Object> m = new TreeMap<>();
        m.put("agentId", a.agentId());
        m.put("executionId", a.executionId());
        m.put("parentExecutionId", a.parentExecutionId());
        m.put("modelProvider", a.modelProvider());
        m.put("modelName", a.modelName());
        m.put("modelVersion", a.modelVersion());
        m.put("toolName", a.toolName());
        m.put("promptTemplateId", a.promptTemplateId());
        m.put("promptHash", a.promptHash());
        m.put("responseHash", a.responseHash());
        m.put("inputTokens", a.inputTokens());
        m.put("outputTokens", a.outputTokens());
        m.put("estimatedCost", a.estimatedCost() == null ? null : sortKeys(a.estimatedCost()));
        m.put("currency", a.currency());
        m.put("approvalRequired", a.approvalRequired());
        m.put("approvalId", a.approvalId());
        m.put("approvalStatus", name(a.approvalStatus()));
        return m;
    }

    private static String name(Enum<?> e) {
        return e == null ? null : e.name();
    }

    public static Instant micros(Instant t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.MICROS);
    }

    private static String time(Instant t) {
        return t == null ? null : micros(t).toString();
    }
}
