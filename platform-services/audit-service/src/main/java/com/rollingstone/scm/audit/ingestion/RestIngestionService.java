package com.rollingstone.scm.audit.ingestion;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.common.security.Actor;
import com.rollingstone.scm.audit.common.security.CurrentActor;
import com.rollingstone.scm.audit.common.security.Roles;
import com.rollingstone.scm.audit.event.AuditEvent;
import com.rollingstone.scm.audit.event.AuditRecord;

/**
 * HTTP ingestion for producers that cannot use Kafka (e.g. Python AI agents behind a firewall). Same contract and
 * same idempotency as the topic. A writer whose token is bound to a tenant may only write that tenant's events.
 */
@Service
public class RestIngestionService {

    public record Accepted(String eventId, boolean created) {
    }

    private final AuditEnvelopeMapper mapper;
    private final IngestionService ingestion;
    private final CurrentActor currentActor;

    public RestIngestionService(AuditEnvelopeMapper mapper, IngestionService ingestion, CurrentActor currentActor) {
        this.mapper = mapper;
        this.ingestion = ingestion;
        this.currentActor = currentActor;
    }

    @PreAuthorize(Roles.CAN_WRITE_AUDIT)
    public Accepted ingest(String json) {
        AuditRecord record = mapper.fromJson(json);
        Actor writer = currentActor.get();
        if (writer.tenantId() != null && !writer.tenantId().equalsIgnoreCase(String.valueOf(record.tenantId()))) {
            throw new ApiException.Forbidden("TENANT_MISMATCH",
                    "This writer is bound to tenant " + writer.tenantId() + " and cannot write events of another tenant");
        }
        boolean existed = false;
        AuditEvent stored;
        try {
            existed = ingestionExists(record.eventId());
            stored = ingestion.ingestDirect(record);
        } catch (org.springframework.dao.DataIntegrityViolationException race) {
            existed = true;
            stored = ingestion.ingestDirect(record);
        }
        return new Accepted(stored.getEventId(), !existed);
    }

    private boolean ingestionExists(String eventId) {
        return ingestion.exists(eventId);
    }
}
