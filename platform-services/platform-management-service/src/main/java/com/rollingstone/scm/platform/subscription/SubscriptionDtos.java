package com.rollingstone.scm.platform.subscription;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import tools.jackson.databind.JsonNode;

public final class SubscriptionDtos {

    private SubscriptionDtos() {
    }

    public record SubscriptionRequest(@NotBlank String planCode, @NotNull TenantSubscription.Status status,
                                      @NotNull Instant startsAt, Instant endsAt, @Size(max = 128) String externalContractRef) {
    }

    public record SubscriptionResponse(long subscriptionId, String planCode, TenantSubscription.Status status,
                                       Instant startsAt, Instant endsAt, String externalContractRef, boolean inForce,
                                       long version) {
    }

    public record EntitlementRequest(@NotNull Boolean enabled, Instant validFrom, Instant validUntil, JsonNode limits) {
    }

    public record EntitlementResponse(String moduleCode, boolean enabled, Instant validFrom, Instant validUntil,
                                      JsonNode limits, boolean effective, long version) {
    }
}
