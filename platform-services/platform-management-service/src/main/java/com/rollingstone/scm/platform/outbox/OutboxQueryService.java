package com.rollingstone.scm.platform.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.error.ApiException;
import com.rollingstone.scm.platform.common.json.JsonSupport;
import com.rollingstone.scm.platform.common.security.Roles;

import tools.jackson.databind.JsonNode;

/** Operations view of the outbox: what is waiting, what failed, and a manual re-drive for poison events. */
@Service
@Transactional(readOnly = true)
public class OutboxQueryService {

    public record OutboxEventView(String eventId, String tenantId, String aggregateType, String aggregateId,
                                  long aggregateVersion, String eventType, int schemaVersion, JsonNode payload,
                                  JsonNode headers, Instant occurredAt, OutboxEvent.Status status, int attemptCount,
                                  Instant nextAttemptAt, Instant publishedAt) {
    }

    public record OutboxStats(Map<OutboxEvent.Status, Long> byStatus, Instant oldestPendingAt) {
    }

    private final OutboxEventRepository events;
    private final JsonSupport json;
    private final Clock clock;

    public OutboxQueryService(OutboxEventRepository events, JsonSupport json, Clock clock) {
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    @PreAuthorize(Roles.IS_PLATFORM_STAFF)
    public Page<OutboxEventView> search(OutboxEvent.Status status, String tenantPublicId, Pageable pageable) {
        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "occurredAt"));
        Page<OutboxEvent> page;
        if (status != null && tenantPublicId != null) {
            page = events.findByStatusAndTenantPublicId(status, tenantPublicId, sorted);
        } else if (status != null) {
            page = events.findByStatus(status, sorted);
        } else if (tenantPublicId != null) {
            page = events.findByTenantPublicId(tenantPublicId, sorted);
        } else {
            page = events.findAll(sorted);
        }
        return page.map(this::toView);
    }

    @PreAuthorize(Roles.IS_PLATFORM_STAFF)
    public OutboxEventView get(String eventId) {
        return toView(events.findById(eventId).orElseThrow(() -> new ApiException.NotFound("Outbox event", eventId)));
    }

    @PreAuthorize(Roles.IS_PLATFORM_STAFF)
    public OutboxStats stats() {
        Map<OutboxEvent.Status, Long> counts = new EnumMap<>(OutboxEvent.Status.class);
        for (OutboxEvent.Status s : OutboxEvent.Status.values()) {
            counts.put(s, events.countByStatus(s));
        }
        Instant oldest = events.findFirstByStatusOrderByOccurredAtAsc(OutboxEvent.Status.PENDING)
                .map(OutboxEvent::getOccurredAt).orElse(null);
        return new OutboxStats(counts, oldest);
    }

    /** Re-drives a FAILED event (after the cause - e.g. a broker ACL - was fixed). Only FAILED events can be retried. */
    @PreAuthorize(Roles.IS_PLATFORM_ADMIN)
    @Transactional
    public OutboxEventView retry(String eventId) {
        OutboxEvent e = events.findById(eventId).orElseThrow(() -> new ApiException.NotFound("Outbox event", eventId));
        if (e.getStatus() != OutboxEvent.Status.FAILED) {
            throw new ApiException.BusinessRule("EVENT_NOT_FAILED", "Only FAILED events can be retried; this one is " + e.getStatus());
        }
        e.requeue(clock.instant());
        return toView(e);
    }

    private OutboxEventView toView(OutboxEvent e) {
        return new OutboxEventView(e.getEventId(), e.getTenantPublicId(), e.getAggregateType(), e.getAggregateId(),
                e.getAggregateVersion(), e.getEventType(), e.getSchemaVersion(), json.read(e.getPayload()),
                json.read(e.getHeaders()), e.getOccurredAt(), e.getStatus(), e.getAttemptCount(), e.getNextAttemptAt(),
                e.getPublishedAt());
    }
}
