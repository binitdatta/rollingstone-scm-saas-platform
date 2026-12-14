package com.rollingstone.scm.audit.governance;

import java.time.Instant;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.audit.event.AuditTypes;

public final class GovernanceDtos {

    static final String CODE = "^[A-Z0-9][A-Z0-9_-]{2,63}$";
    static final String UUID = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

    private GovernanceDtos() {
    }

    public record CreatePolicy(
            @NotNull @Pattern(regexp = CODE, message = "3-64 upper-case letters, digits, _ or -") String policyCode,
            @Pattern(regexp = UUID, message = "must be a lower-case UUID") String tenantId,
            @NotNull AuditTypes.Category eventCategory,
            @NotNull @Min(1) @Max(36500) Integer onlineRetentionDays,
            @NotNull @Min(1) @Max(36500) Integer archiveRetentionDays) {
    }

    public record ChangePolicyState(@NotNull Boolean enabled) {
    }

    public record PolicyView(String policyCode, String tenantId, String eventCategory, int onlineRetentionDays,
                             int archiveRetentionDays, boolean enabled, String approvedBy, Instant effectiveAt) {
        static PolicyView of(RetentionPolicy p) {
            return new PolicyView(p.getPolicyCode(), p.getTenantId(), p.getEventCategory(), p.getOnlineRetentionDays(),
                    p.getArchiveRetentionDays(), p.isEnabled(), p.getApprovedBy(), p.getEffectiveAt());
        }
    }

    public record CreateHold(
            @NotNull @Pattern(regexp = CODE, message = "3-64 upper-case letters, digits, _ or -") String holdCode,
            @Pattern(regexp = UUID, message = "must be a lower-case UUID") String tenantId,
            @NotNull Instant fromTime,
            Instant toTime,
            @NotBlank @Size(min = 10, max = 1000, message = "must explain the hold in 10 to 1000 characters") String reason) {
    }

    public record HoldView(String holdCode, String tenantId, Instant fromTime, Instant toTime, String reason,
                           String createdBy, Instant createdAt, String releasedBy, Instant releasedAt, boolean active) {
        static HoldView of(LegalHold h) {
            return new HoldView(h.getHoldCode(), h.getTenantId(), h.getFromTime(), h.getToTime(), h.getReason(),
                    h.getCreatedBy(), h.getCreatedAt(), h.getReleasedBy(), h.getReleasedAt(), h.isActive());
        }
    }

    /** What the effective policy would remove from online storage today, and how much legal holds protect. */
    public record PreviewRow(String policyCode, String tenantId, String eventCategory, int onlineRetentionDays,
                             Instant cutoff, long eligibleEvents, long heldEvents, long removableEvents) {
    }
}
