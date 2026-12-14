package com.rollingstone.scm.platform.organization;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.platform.tenant.TenantDtos;

public final class OrganizationDtos {

    private OrganizationDtos() {
    }

    public record CreateOrganizationRequest(
            @NotBlank @Pattern(regexp = TenantDtos.CODE_PATTERN, message = "must be 2-64 upper-case letters, digits, '_' or '-'")
            String organizationCode,
            @NotBlank @Size(max = 200) String organizationName,
            @NotNull Organization.Type organizationType,
            String parentOrganizationId,
            @Size(max = 100) String taxIdentifier,
            @Pattern(regexp = "^[A-Z]{2}$", message = "must be an ISO-3166 alpha-2 code such as US") String countryCode) {
    }

    public record UpdateOrganizationRequest(
            @NotBlank @Size(max = 200) String organizationName,
            @NotNull Organization.Type organizationType,
            @NotNull Organization.Status status,
            String parentOrganizationId,
            @Size(max = 100) String taxIdentifier,
            @Pattern(regexp = "^[A-Z]{2}$", message = "must be an ISO-3166 alpha-2 code such as US") String countryCode) {
    }

    public record OrganizationResponse(String organizationId, String organizationCode, String organizationName,
                                       Organization.Type organizationType, Organization.Status status,
                                       String parentOrganizationId, String taxIdentifier, String countryCode,
                                       Instant createdAt, Instant updatedAt, long version) {
    }

    public record CreateBusinessUnitRequest(
            @NotBlank @Pattern(regexp = TenantDtos.CODE_PATTERN, message = "must be 2-64 upper-case letters, digits, '_' or '-'")
            String unitCode,
            @NotBlank @Size(max = 200) String unitName) {
    }

    public record UpdateBusinessUnitRequest(@NotBlank @Size(max = 200) String unitName, @NotNull Organization.Status status) {
    }

    public record BusinessUnitResponse(String businessUnitId, String organizationId, String unitCode, String unitName,
                                       Organization.Status status, Instant createdAt, long version) {
    }
}
