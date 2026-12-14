package com.rollingstone.scm.audit.ingestion;

import java.time.Clock;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.json.JsonSupport;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Records (or updates) the failure row of a message that could not be ingested, in its own transaction. */
@Component
public class FailureRecorder {

    private static final Pattern UUID = Pattern.compile(AuditEnvelope.UUID);
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    private final AuditIngestionFailure.Repository failures;
    private final JsonMapper mapper;
    private final Clock clock;

    public FailureRecorder(AuditIngestionFailure.Repository failures, JsonMapper mapper, Clock clock) {
        this.failures = failures;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditIngestionFailure record(String topic, Integer partition, Long offset, String value, String errorCode,
                                        String sanitizedError) {
        var existing = partition == null ? java.util.Optional.<AuditIngestionFailure>empty()
                : failures.findFirstByTopicNameAndPartitionNoAndMessageOffset(topic, partition, offset);
        if (existing.isPresent()) {
            existing.get().failedAgain(errorCode, sanitizedError, clock.instant());
            return existing.get();
        }
        String eventId = null;
        String sourceService = null;
        try {
            JsonNode node = mapper.readTree(value == null ? "" : value);
            String id = node.path("eventId").asString(null);
            eventId = id != null && UUID.matcher(id).matches() ? id.toLowerCase() : null;
            String svc = node.path("source").path("service").asString(null);
            if (svc == null) {
                svc = node.path("metadata").path("sourceService").asString(null);
            }
            sourceService = svc != null && NAME.matcher(svc).matches() ? svc : null;
        } catch (RuntimeException ignored) {
            // Unparseable message: coordinates and hash are all we keep.
        }
        return failures.save(new AuditIngestionFailure(eventId, sourceService, topic, partition, offset, errorCode,
                sanitizedError, value == null ? null : JsonSupport.sha256(value), clock.instant()));
    }
}
