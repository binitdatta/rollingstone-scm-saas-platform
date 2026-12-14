package com.rollingstone.scm.audit.query;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.rollingstone.scm.audit.event.AuditEvent;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditStore;
import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.ingestion.AuditIngestionReceipt;

import tools.jackson.databind.JsonNode;

public final class AuditQueryDtos {

    private AuditQueryDtos() {
    }

    /** Search filter. Every search is bounded by a time window so it always uses an index. */
    public record Criteria(Instant from, Instant to, String tenantId, AuditTypes.Category category, String eventType,
                           AuditTypes.Outcome outcome, AuditTypes.Severity minSeverity, String actorSubject,
                           String resourceType, String resourceId, String correlationId, String sourceService) {

        public Map<String, Object> describe() {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("from", from == null ? null : from.toString());
            m.put("to", to == null ? null : to.toString());
            put(m, "tenantId", tenantId);
            put(m, "category", category);
            put(m, "eventType", eventType);
            put(m, "outcome", outcome);
            put(m, "minSeverity", minSeverity);
            put(m, "actorSubject", actorSubject);
            put(m, "resourceType", resourceType);
            put(m, "resourceId", resourceId);
            put(m, "correlationId", correlationId);
            put(m, "sourceService", sourceService);
            return m;
        }

        private static void put(Map<String, Object> m, String key, Object value) {
            if (value != null) {
                m.put(key, value.toString());
            }
        }
    }

    public record EventSummary(String eventId, String tenantId, AuditTypes.Category category, String eventType,
                               AuditTypes.ActorType actorType, String actorSubject, String actorClientId, String action,
                               String resourceType, String resourceId, AuditTypes.Outcome outcome,
                               AuditTypes.Severity severity, String sourceService, String correlationId,
                               Instant occurredAt, Instant receivedAt, AuditTypes.Classification classification) {

        public static EventSummary of(AuditEvent e) {
            return new EventSummary(e.getEventId(), e.getTenantId(), e.getCategory(), e.getEventType(), e.getActorType(),
                    e.getActorSubject(), e.getActorClientId(), e.getActionName(), e.getResourceType(), e.getResourceId(),
                    e.getOutcome(), e.getSeverity(), e.getSourceService(), e.getCorrelationId(), e.getOccurredAt(),
                    e.getReceivedAt(), e.getDataClassification());
        }
    }

    /** One page of results. {@code nextCursor} is null on the last page; pass it back unchanged to continue. */
    public record SearchPage(List<EventSummary> content, String nextCursor, int size, Instant from, Instant to) {
    }

    public record Receipt(String brokerCluster, String topic, int partition, long offset, Instant ingestedAt) {
        public static Receipt of(AuditIngestionReceipt r) {
            return new Receipt(r.getBrokerCluster(), r.getTopicName(), r.getPartitionNo(), r.getMessageOffset(), r.getIngestedAt());
        }
    }

    public record EventDetail(EventSummary summary, int schemaVersion, String sourceInstance, String environment,
                              String actorIssuer, String reasonCode, String traceId, String spanId, JsonNode metadata,
                              AuditRecord.HttpDetail http, AuditRecord.SecurityDetail security,
                              List<AuditRecord.DataChange> dataChanges, AuditRecord.AiDetail ai, List<Receipt> receipts,
                              AuditStore.Integrity integrity) {
    }

    public record CountRow(String key, long count) {
    }

    public record Stats(Instant from, Instant to, long total, List<CountRow> byCategory, List<CountRow> byOutcome,
                        List<CountRow> bySource, long deniedOrFailed) {
    }
}
