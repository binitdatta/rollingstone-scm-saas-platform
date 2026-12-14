package com.rollingstone.scm.audit.export;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.audit.event.AuditTypes;

public final class ExportDtos {

    private ExportDtos() {
    }

    /** Exports need a stated purpose: evidence leaves the system, and the reason is part of the audit trail. */
    public record CreateExport(
            @NotBlank @Size(min = 15, max = 500, message = "must state the purpose in 15 to 500 characters") String purpose,
            @NotNull Instant from,
            @NotNull Instant to,
            @Pattern(regexp = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", message = "must be a lower-case UUID")
            String tenantId,
            AuditTypes.Category category,
            AuditTypes.Outcome outcome,
            @Size(max = 128) String eventType,
            @Size(max = 255) String actorSubject) {
    }

    public record ExportView(String exportId, String tenantId, String requestedBy, String purpose, ExportJob.Status status,
                             Instant requestedAt, Instant completedAt, Instant expiresAt, Long resultCount,
                             String sha256, String downloadUrl) {
    }
}
