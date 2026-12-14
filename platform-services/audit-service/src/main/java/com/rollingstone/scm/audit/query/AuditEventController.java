package com.rollingstone.scm.audit.query;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.ingestion.RestIngestionService;
import com.rollingstone.scm.audit.query.AuditQueryDtos.Criteria;
import com.rollingstone.scm.audit.query.AuditQueryDtos.EventDetail;
import com.rollingstone.scm.audit.query.AuditQueryDtos.SearchPage;
import com.rollingstone.scm.audit.query.AuditQueryDtos.Stats;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/audit-events")
@Tag(name = "Audit events")
public class AuditEventController {

    private final AuditQueryService queries;
    private final RestIngestionService restIngestion;

    public AuditEventController(AuditQueryService queries, RestIngestionService restIngestion) {
        this.queries = queries;
        this.restIngestion = restIngestion;
    }

    @GetMapping
    @Operation(summary = "Search the audit trail (time-bounded, keyset-paginated, tenant-scoped; the search itself is audited)")
    public SearchPage search(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                             @RequestParam(required = false) String tenantId,
                             @RequestParam(required = false) AuditTypes.Category category,
                             @RequestParam(required = false) String eventType,
                             @RequestParam(required = false) AuditTypes.Outcome outcome,
                             @RequestParam(required = false) AuditTypes.Severity minSeverity,
                             @RequestParam(required = false) String actorSubject,
                             @RequestParam(required = false) String resourceType,
                             @RequestParam(required = false) String resourceId,
                             @RequestParam(required = false) String correlationId,
                             @RequestParam(required = false) String sourceService,
                             @RequestParam(required = false) String cursor,
                             @RequestParam(defaultValue = "50") int size) {
        return queries.search(new Criteria(from, to, tenantId, category, eventType, outcome, minSeverity, actorSubject,
                resourceType, resourceId, correlationId, sourceService), cursor, size);
    }

    @GetMapping("/stats")
    @Operation(summary = "Counts by category, outcome and source over a window (ISO-8601 duration, default PT24H)")
    public Stats stats(@RequestParam(defaultValue = "PT24H") Duration window) {
        return queries.stats(window);
    }

    @GetMapping("/{eventId}")
    @Operation(summary = "One event with all detail, its Kafka receipts and a fresh integrity verification")
    public EventDetail get(@PathVariable String eventId) {
        return queries.get(eventId);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Write one audit event (role audit-writer). 201 when stored, 200 when the event id was already stored")
    public ResponseEntity<RestIngestionService.Accepted> ingest(@RequestBody String body) {
        RestIngestionService.Accepted accepted = restIngestion.ingest(body);
        URI location = URI.create("/api/v1/audit-events/" + accepted.eventId());
        return accepted.created() ? ResponseEntity.created(location).body(accepted)
                : ResponseEntity.ok().location(location).body(accepted);
    }
}
