package com.rollingstone.scm.audit.export;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import jakarta.persistence.criteria.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.event.AuditEvent;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditRecordHasher;
import com.rollingstone.scm.audit.event.AuditStore;
import com.rollingstone.scm.audit.event.AuditTypes;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Produces export files: gzip-compressed JSON Lines, one full audit record per line (with its stored hash), plus a
 * {@code .sha256} sidecar of the file so a recipient can prove the file was not altered after it left the system.
 *
 * <p>Jobs are claimed with {@code FOR UPDATE SKIP LOCKED}. Files are written to a temporary name and atomically
 * renamed, so a half-written file is never offered for download. Exports that exceed the size cap fail instead of
 * silently truncating evidence.</p>
 */
@Component
@ConditionalOnProperty(prefix = "scm.export", name = "worker-enabled", havingValue = "true", matchIfMissing = true)
public class ExportWorker {

    private static final Logger log = LoggerFactory.getLogger(ExportWorker.class);
    private static final int PAGE = 500;
    private static final Sort ORDER = Sort.by(Sort.Order.asc("occurredAt"), Sort.Order.asc("auditId"));

    private final ExportJob.Repository jobs;
    private final AuditEvent.Repository events;
    private final AuditStore store;
    private final TransactionTemplate tx;
    private final JsonMapper mapper;
    private final ScmAuditProperties.Export config;
    private final Clock clock;

    public ExportWorker(ExportJob.Repository jobs, AuditEvent.Repository events, AuditStore store, TransactionTemplate tx,
                        JsonMapper mapper, ScmAuditProperties properties, Clock clock) {
        this.jobs = jobs;
        this.events = events;
        this.store = store;
        this.tx = tx;
        this.mapper = mapper;
        this.config = properties.export();
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${scm.export.poll-interval:2s}", initialDelayString = "${scm.export.initial-delay:5s}")
    public void poll() {
        Long id;
        while ((id = claim()) != null) {
            run(id);
        }
    }

    /** Claims one pending job and marks it RUNNING in a short transaction. */
    Long claim() {
        return tx.execute(s -> jobs.lockNextPending().map(jobId -> {
            jobs.findById(jobId).ifPresent(ExportJob::running);
            return jobId;
        }).orElse(null));
    }

    void run(Long jobId) {
        ExportJob job = jobs.findById(jobId).orElseThrow();
        Path dir = Path.of(config.directory());
        Path target = dir.resolve(job.getPublicId() + ".jsonl.gz");
        Path temp = dir.resolve(job.getPublicId() + ".jsonl.gz.part");
        try {
            createPrivateDirectory(dir);
            JsonNode filter = mapper.readTree(job.getQueryFilter());
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long count = 0;
            try (OutputStream file = Files.newOutputStream(temp);
                 DigestOutputStream digest = new DigestOutputStream(file, sha);
                 GZIPOutputStream gzip = new GZIPOutputStream(digest);
                 BufferedWriter out = new BufferedWriter(new OutputStreamWriter(gzip, StandardCharsets.UTF_8))) {
                AuditEvent last = null;
                while (true) {
                    AuditEvent after = last;
                    List<AuditEvent> page = tx.execute(s -> events.findBy(spec(filter, after), q -> q.sortBy(ORDER).limit(PAGE).all()));
                    if (page == null || page.isEmpty()) {
                        break;
                    }
                    List<AuditRecord> records = store.loadAll(page);
                    for (int i = 0; i < page.size(); i++) {
                        AuditEvent e = page.get(i);
                        if (++count > config.maxEvents()) {
                            throw new ExportTooLargeException();
                        }
                        Map<String, Object> line = new LinkedHashMap<>();
                        line.put("record", records.get(i));
                        line.put("receivedAt", e.getReceivedAt().toString());
                        line.put("payloadSha256", AuditRecordHasher.hex(e.getPayloadSha256()));
                        out.write(mapper.writeValueAsString(line));
                        out.write('\n');
                    }
                    last = page.getLast();
                }
            }
            String hex = HexFormat.of().formatHex(sha.digest());
            Files.writeString(dir.resolve(target.getFileName() + ".sha256"), hex + "\n", StandardCharsets.US_ASCII);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            long total = count;
            Instant now = clock.instant();
            tx.executeWithoutResult(s -> jobs.findById(jobId).ifPresent(j ->
                    j.completed(target.toUri().toString(), total, now, now.plus(config.timeToLive()))));
            log.info("Export {} completed: {} events, sha256 {}", job.getPublicId(), total, hex);
        } catch (ExportTooLargeException e) {
            fail(jobId, temp, "more than " + config.maxEvents() + " events; narrow the filter");
        } catch (Exception e) {
            log.error("Export {} failed", job.getPublicId(), e);
            fail(jobId, temp, e.getClass().getSimpleName());
        }
    }

    private void fail(Long jobId, Path temp, String reason) {
        log.warn("Export job {} failed: {}", jobId, reason);
        try {
            Files.deleteIfExists(temp);
        } catch (IOException ignored) {
            // best effort
        }
        tx.executeWithoutResult(s -> jobs.findById(jobId).ifPresent(j -> j.failed(clock.instant())));
    }

    /** Deletes expired files and marks their jobs EXPIRED; re-queues jobs orphaned by a crashed instance. */
    @Scheduled(fixedDelayString = "${scm.export.housekeeping-interval:5m}", initialDelayString = "${scm.export.initial-delay:5s}")
    public void housekeeping() {
        Instant now = clock.instant();
        tx.executeWithoutResult(s -> {
            for (ExportJob j : jobs.findByStatusAndExpiresAtBefore(ExportJob.Status.COMPLETED, now)) {
                try {
                    Path file = Path.of(java.net.URI.create(j.getStorageObjectUri()));
                    Files.deleteIfExists(file);
                    Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".sha256"));
                } catch (IOException | RuntimeException e) {
                    log.warn("Could not delete expired export file of {}: {}", j.getPublicId(), e.toString());
                }
                j.expired();
            }
            for (ExportJob j : jobs.findByStatusAndRequestedAtBefore(ExportJob.Status.RUNNING, now.minus(Duration.ofMinutes(30)))) {
                j.requeue();
            }
        });
    }

    Specification<AuditEvent> spec(JsonNode f, AuditEvent after) {
        return (root, query, cb) -> {
            List<Predicate> p = new ArrayList<>();
            p.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), Instant.parse(f.get("from").asString())));
            p.add(cb.lessThan(root.get("occurredAt"), Instant.parse(f.get("to").asString())));
            if (has(f, "tenantId")) {
                p.add(cb.equal(root.get("tenantId"), f.get("tenantId").asString()));
            }
            List<AuditTypes.Classification> classes = new ArrayList<>();
            f.get("classifications").forEach(n -> classes.add(AuditTypes.Classification.valueOf(n.asString())));
            p.add(root.get("dataClassification").in(classes));
            if (has(f, "category")) {
                p.add(cb.equal(root.get("category"), AuditTypes.Category.valueOf(f.get("category").asString())));
            }
            if (has(f, "outcome")) {
                p.add(cb.equal(root.get("outcome"), AuditTypes.Outcome.valueOf(f.get("outcome").asString())));
            }
            if (has(f, "eventType")) {
                p.add(cb.equal(root.get("eventType"), f.get("eventType").asString()));
            }
            if (has(f, "actorSubject")) {
                p.add(cb.equal(root.get("actorSubject"), f.get("actorSubject").asString()));
            }
            if (after != null) {
                p.add(cb.or(cb.greaterThan(root.get("occurredAt"), after.getOccurredAt()),
                        cb.and(cb.equal(root.get("occurredAt"), after.getOccurredAt()),
                                cb.greaterThan(root.get("auditId"), after.getAuditId()))));
            }
            return cb.and(p.toArray(Predicate[]::new));
        };
    }

    private static boolean has(JsonNode f, String field) {
        return f.hasNonNull(field);
    }

    private static void createPrivateDirectory(Path dir) throws IOException {
        if (Files.notExists(dir)) {
            Files.createDirectories(dir);
            try {
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
            } catch (UnsupportedOperationException ignored) {
                // non-POSIX file system (Windows): rely on the default ACLs
            }
        }
    }

    private static final class ExportTooLargeException extends RuntimeException {
    }
}
