package com.rollingstone.scm.audit.export;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.common.security.AuditAccessPolicy;
import com.rollingstone.scm.audit.common.security.CurrentActor;
import com.rollingstone.scm.audit.common.security.Roles;
import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.export.ExportDtos.CreateExport;
import com.rollingstone.scm.audit.export.ExportDtos.ExportView;
import com.rollingstone.scm.audit.query.SelfAudit;

import tools.jackson.databind.json.JsonMapper;

/** Evidence export requests, listing and download. The file itself is produced by {@link ExportWorker}. */
@Service
public class ExportService {

    /** Exports may cover more than an interactive search, but are still bounded. */
    static final Duration MAX_EXPORT_WINDOW = Duration.ofDays(366);

    private final ExportJob.Repository jobs;
    private final AuditAccessPolicy access;
    private final CurrentActor currentActor;
    private final SelfAudit selfAudit;
    private final JsonMapper mapper;
    private final ScmAuditProperties.Export config;
    private final Clock clock;

    public ExportService(ExportJob.Repository jobs, AuditAccessPolicy access, CurrentActor currentActor, SelfAudit selfAudit,
                         JsonMapper mapper, ScmAuditProperties properties, Clock clock) {
        this.jobs = jobs;
        this.access = access;
        this.currentActor = currentActor;
        this.selfAudit = selfAudit;
        this.mapper = mapper;
        this.config = properties.export();
        this.clock = clock;
    }

    @PreAuthorize(Roles.CAN_EXPORT)
    @Transactional
    public ExportView request(CreateExport cmd) {
        if (!cmd.from().isBefore(cmd.to())) {
            throw new ApiException.BadRequest("INVALID_WINDOW", "from must be before to");
        }
        if (Duration.between(cmd.from(), cmd.to()).compareTo(MAX_EXPORT_WINDOW) > 0) {
            throw new ApiException.BadRequest("WINDOW_TOO_LARGE", "An export may cover at most 366 days");
        }
        AuditAccessPolicy.Scope scope = access.readScope();
        String tenant = access.resolveTenantFilter(cmd.tenantId());
        // The caller's scope is frozen into the job: the worker runs later, without the caller's token.
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("from", cmd.from().toString());
        filter.put("to", cmd.to().toString());
        filter.put("tenantId", tenant);
        filter.put("classifications", scope.classifications().stream().map(Enum::name).sorted().toList());
        filter.put("category", cmd.category() == null ? null : cmd.category().name());
        filter.put("outcome", cmd.outcome() == null ? null : cmd.outcome().name());
        filter.put("eventType", blank(cmd.eventType()));
        filter.put("actorSubject", blank(cmd.actorSubject()));
        String requestedBy = currentActor.get().auditName();
        ExportJob job = jobs.save(new ExportJob(UUID.randomUUID().toString(), tenant,
                requestedBy.length() > 255 ? requestedBy.substring(0, 255) : requestedBy, mapper.writeValueAsString(filter),
                cmd.purpose().trim(), clock.instant()));
        selfAudit.dataAccess("audit.export.request", tenant, "AuditExport", job.getPublicId(),
                Map.of("purpose", job.getPurpose(), "filter", filter));
        return view(job);
    }

    @PreAuthorize(Roles.CAN_EXPORT)
    @Transactional(readOnly = true)
    public List<ExportView> list() {
        AuditAccessPolicy.Scope scope = access.readScope();
        PageRequest top = PageRequest.of(0, 100);
        List<ExportJob> found = scope.global() ? jobs.findAllByOrderByRequestedAtDesc(top)
                : jobs.findByTenantIdOrderByRequestedAtDesc(scope.tenantId(), top);
        return found.stream().map(this::view).toList();
    }

    @PreAuthorize(Roles.CAN_EXPORT)
    @Transactional(readOnly = true)
    public ExportView get(String exportId) {
        return view(load(exportId));
    }

    /** The file to stream, after status and scope checks; the download is self-audited. */
    @PreAuthorize(Roles.CAN_EXPORT)
    @Transactional(readOnly = true)
    public Download download(String exportId) {
        ExportJob job = load(exportId);
        if (job.getStatus() == ExportJob.Status.EXPIRED) {
            throw new ApiException.Gone("EXPORT_EXPIRED", "The export file has expired and was deleted; request a new export");
        }
        if (job.getStatus() != ExportJob.Status.COMPLETED) {
            throw new ApiException.Conflict("EXPORT_NOT_READY", "The export is " + job.getStatus() + ", not COMPLETED");
        }
        Path file = Path.of(URI.create(job.getStorageObjectUri()));
        if (!Files.isRegularFile(file)) {
            throw new ApiException.Gone("EXPORT_FILE_MISSING", "The export file is no longer available; request a new export");
        }
        selfAudit.dataAccess("audit.export.download", job.getTenantId(), "AuditExport", job.getPublicId(),
                Map.of("resultCount", job.getResultCount()));
        return new Download(file, "audit-export-" + job.getPublicId() + ".jsonl.gz", sha256Of(file));
    }

    public record Download(Path file, String fileName, String sha256) {
    }

    private ExportJob load(String exportId) {
        ExportJob job = jobs.findByPublicId(exportId == null ? "" : exportId.toLowerCase())
                .orElseThrow(() -> new ApiException.NotFound("Export", exportId));
        AuditAccessPolicy.Scope scope = access.readScope();
        if (!scope.global() && !scope.tenantId().equals(job.getTenantId())) {
            throw new ApiException.NotFound("Export", exportId);
        }
        return job;
    }

    ExportView view(ExportJob j) {
        String sha = null;
        if (j.getStatus() == ExportJob.Status.COMPLETED && j.getStorageObjectUri() != null) {
            sha = sha256Of(Path.of(URI.create(j.getStorageObjectUri())));
        }
        return new ExportView(j.getPublicId(), j.getTenantId(), j.getRequestedBy(), j.getPurpose(), j.getStatus(),
                j.getRequestedAt(), j.getCompletedAt(), j.getExpiresAt(), j.getResultCount(), sha,
                j.getStatus() == ExportJob.Status.COMPLETED ? "/api/v1/exports/" + j.getPublicId() + "/download" : null);
    }

    /** The SHA-256 of the file, recorded in a sidecar when the worker wrote it. */
    static String sha256Of(Path file) {
        Path sidecar = file.resolveSibling(file.getFileName() + ".sha256");
        try {
            return Files.isRegularFile(sidecar) ? Files.readString(sidecar, StandardCharsets.US_ASCII).trim() : null;
        } catch (IOException e) {
            return null;
        }
    }

    Path directory() {
        return Path.of(config.directory());
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
