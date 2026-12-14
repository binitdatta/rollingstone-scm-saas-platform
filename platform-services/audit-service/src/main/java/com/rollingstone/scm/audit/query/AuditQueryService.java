package com.rollingstone.scm.audit.query;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.common.security.AuditAccessPolicy;
import com.rollingstone.scm.audit.common.security.Roles;
import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.event.AuditEvent;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditStore;
import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.ingestion.AuditIngestionReceipt;
import com.rollingstone.scm.audit.query.AuditQueryDtos.CountRow;
import com.rollingstone.scm.audit.query.AuditQueryDtos.Criteria;
import com.rollingstone.scm.audit.query.AuditQueryDtos.EventDetail;
import com.rollingstone.scm.audit.query.AuditQueryDtos.EventSummary;
import com.rollingstone.scm.audit.query.AuditQueryDtos.Receipt;
import com.rollingstone.scm.audit.query.AuditQueryDtos.SearchPage;
import com.rollingstone.scm.audit.query.AuditQueryDtos.Stats;

/**
 * Read side of the audit trail.
 *
 * <p><b>Keyset pagination.</b> Audit tables grow without bound; {@code OFFSET n} would read and discard n rows per
 * page. Results are ordered by {@code (occurred_at DESC, audit_id DESC)} and the next page starts strictly after the
 * last row returned, which the {@code (tenant_id, occurred_at, audit_id)} index serves directly. The cursor is opaque
 * to clients.</p>
 *
 * <p><b>Bounded windows.</b> Every search has a time window (default 24 h, max 92 days), so no query scans the whole
 * table.</p>
 */
@Service
public class AuditQueryService {

    private static final Sort ORDER = Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("auditId"));

    private final AuditEvent.Repository events;
    private final AuditIngestionReceipt.Repository receipts;
    private final AuditStore store;
    private final AuditAccessPolicy access;
    private final SelfAudit selfAudit;
    private final NamedParameterJdbcTemplate jdbc;
    private final ScmAuditProperties.Query limits;
    private final Clock clock;

    public AuditQueryService(AuditEvent.Repository events, AuditIngestionReceipt.Repository receipts, AuditStore store,
                             AuditAccessPolicy access, SelfAudit selfAudit, NamedParameterJdbcTemplate jdbc,
                             ScmAuditProperties properties, Clock clock) {
        this.events = events;
        this.receipts = receipts;
        this.store = store;
        this.access = access;
        this.selfAudit = selfAudit;
        this.jdbc = jdbc;
        this.limits = properties.query();
        this.clock = clock;
    }

    @PreAuthorize(Roles.CAN_READ_AUDIT)
    @Transactional(readOnly = true)
    public SearchPage search(Criteria requested, String cursor, int size) {
        if (size < 1 || size > limits.maxPageSize()) {
            throw new ApiException.BadRequest("INVALID_PAGE_SIZE", "size must be between 1 and " + limits.maxPageSize());
        }
        Criteria c = bounded(requested);
        AuditAccessPolicy.Scope scope = access.readScope();
        String tenant = access.resolveTenantFilter(c.tenantId());
        Cursor after = cursor == null || cursor.isBlank() ? null : Cursor.decode(cursor);

        Specification<AuditEvent> spec = (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            p.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), c.from()));
            p.add(cb.lessThan(root.get("occurredAt"), c.to()));
            if (tenant != null) {
                p.add(cb.equal(root.get("tenantId"), tenant));
            }
            p.add(root.get("dataClassification").in(scope.classifications()));
            if (c.category() != null) {
                p.add(cb.equal(root.get("category"), c.category()));
            }
            if (c.eventType() != null) {
                p.add(cb.equal(root.get("eventType"), c.eventType()));
            }
            if (c.outcome() != null) {
                p.add(cb.equal(root.get("outcome"), c.outcome()));
            }
            if (c.minSeverity() != null) {
                p.add(root.get("severity").in(EnumSet.range(c.minSeverity(), AuditTypes.Severity.CRITICAL)));
            }
            if (c.actorSubject() != null) {
                p.add(cb.equal(root.get("actorSubject"), c.actorSubject()));
            }
            if (c.resourceType() != null) {
                p.add(cb.equal(root.get("resourceType"), c.resourceType()));
            }
            if (c.resourceId() != null) {
                p.add(cb.equal(root.get("resourceId"), c.resourceId()));
            }
            if (c.correlationId() != null) {
                p.add(cb.equal(root.get("correlationId"), c.correlationId()));
            }
            if (c.sourceService() != null) {
                p.add(cb.equal(root.get("sourceService"), c.sourceService()));
            }
            if (after != null) {
                p.add(cb.or(cb.lessThan(root.get("occurredAt"), after.occurredAt()),
                        cb.and(cb.equal(root.get("occurredAt"), after.occurredAt()), cb.lessThan(root.get("auditId"), after.auditId()))));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
        List<AuditEvent> rows = events.findBy(spec, q -> q.sortBy(ORDER).limit(size + 1).all());
        boolean more = rows.size() > size;
        List<AuditEvent> pageRows = more ? rows.subList(0, size) : rows;
        String next = more ? Cursor.of(pageRows.getLast()).encode() : null;

        Map<String, Object> described = new java.util.LinkedHashMap<>(c.describe());
        described.put("returned", pageRows.size());
        selfAudit.dataAccess("audit.search", tenant, "AuditTrail", null, described);
        return new SearchPage(pageRows.stream().map(EventSummary::of).toList(), next, size, c.from(), c.to());
    }

    @PreAuthorize(Roles.CAN_READ_AUDIT)
    @Transactional(readOnly = true)
    public EventDetail get(String eventId) {
        AuditEvent e = events.findByEventId(eventId == null ? "" : eventId.toLowerCase())
                .orElseThrow(() -> new ApiException.NotFound("Audit event", eventId));
        access.assertCanRead(e);
        AuditRecord r = store.load(e);
        AuditStore.Integrity integrity = store.verify(e);
        List<Receipt> rs = receipts.findByAuditIdOrderByReceiptIdAsc(e.getAuditId()).stream().map(Receipt::of).toList();
        selfAudit.dataAccess("audit.read", e.getTenantId(), "AuditEvent", e.getEventId(), Map.of("integrityValid", integrity.valid()));
        return new EventDetail(EventSummary.of(e), r.schemaVersion(), r.sourceInstance(), r.environment(), r.actorIssuer(),
                r.reasonCode(), r.traceId(), r.spanId(), r.metadata(), r.http(), r.security(), r.dataChanges(), r.ai(), rs,
                integrity);
    }

    /** Counts for dashboards. Not self-audited: aggregate numbers reveal no individual evidence. */
    @PreAuthorize(Roles.CAN_READ_AUDIT)
    @Transactional(readOnly = true)
    public Stats stats(Duration window) {
        Duration w = window == null ? Duration.ofHours(24) : window;
        if (w.isNegative() || w.isZero() || w.compareTo(limits.maxWindow()) > 0) {
            throw new ApiException.BadRequest("INVALID_WINDOW", "window must be positive and at most " + limits.maxWindow().toDays() + " days");
        }
        Instant to = clock.instant();
        Instant from = to.minus(w);
        AuditAccessPolicy.Scope scope = access.readScope();
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("from", Timestamp.from(from)).addValue("to", Timestamp.from(to))
                .addValue("classes", scope.classifications().stream().map(Enum::name).toList());
        String where = " WHERE occurred_at >= :from AND occurred_at < :to AND data_classification IN (:classes)";
        if (!scope.global()) {
            where += " AND tenant_id = :tenant";
            params.addValue("tenant", scope.tenantId());
        }
        List<CountRow> byCategory = counts("event_category", where, params);
        List<CountRow> byOutcome = counts("outcome", where, params);
        List<CountRow> bySource = counts("source_service", where, params);
        long total = byCategory.stream().mapToLong(CountRow::count).sum();
        long bad = byOutcome.stream().filter(r -> !r.key().equals("SUCCESS") && !r.key().equals("PENDING"))
                .mapToLong(CountRow::count).sum();
        return new Stats(from, to, total, byCategory, byOutcome, bySource, bad);
    }

    private List<CountRow> counts(String column, String where, MapSqlParameterSource params) {
        return jdbc.query("SELECT " + column + " AS k, COUNT(*) AS n FROM audit_event" + where + " GROUP BY " + column
                + " ORDER BY n DESC, k", params, (rs, i) -> new CountRow(rs.getString("k"), rs.getLong("n")));
    }

    /** Applies the default window and enforces the maximum window. */
    Criteria bounded(Criteria c) {
        Instant to = c.to() != null ? c.to() : clock.instant().plus(1, ChronoUnit.MINUTES);
        Instant from = c.from() != null ? c.from() : to.minus(limits.defaultWindow());
        if (!from.isBefore(to)) {
            throw new ApiException.BadRequest("INVALID_WINDOW", "from must be before to");
        }
        if (Duration.between(from, to).compareTo(limits.maxWindow()) > 0) {
            throw new ApiException.BadRequest("WINDOW_TOO_LARGE",
                    "The time window may be at most " + limits.maxWindow().toDays() + " days; use an export for longer periods");
        }
        return new Criteria(from, to, blank(c.tenantId()), c.category(), blank(c.eventType()), c.outcome(), c.minSeverity(),
                blank(c.actorSubject()), blank(c.resourceType()), blank(c.resourceId()), blank(c.correlationId()),
                blank(c.sourceService()));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** Opaque keyset cursor: base64url("epochMicros:auditId"). */
    record Cursor(Instant occurredAt, long auditId) {

        static Cursor of(AuditEvent e) {
            return new Cursor(e.getOccurredAt(), e.getAuditId());
        }

        String encode() {
            long micros = ChronoUnit.MICROS.between(Instant.EPOCH, occurredAt);
            return Base64.getUrlEncoder().withoutPadding().encodeToString((micros + ":" + auditId).getBytes(StandardCharsets.US_ASCII));
        }

        static Cursor decode(String token) {
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.US_ASCII).split(":");
                if (parts.length != 2) {
                    throw new IllegalArgumentException();
                }
                return new Cursor(Instant.EPOCH.plus(Long.parseLong(parts[0]), ChronoUnit.MICROS), Long.parseLong(parts[1]));
            } catch (IllegalArgumentException e) {
                throw new ApiException.BadRequest("INVALID_CURSOR", "cursor is not a value returned by this API");
            }
        }
    }
}
