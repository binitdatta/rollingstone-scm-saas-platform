package com.rollingstone.scm.platform.tenant;

import java.time.Instant;
import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request / response contracts of the tenant API. Entities are never serialized directly. */
public final class TenantDtos {

    private TenantDtos() {
    }

    public static final String CODE_PATTERN = "^[A-Z][A-Z0-9_-]{1,63}$";
    public static final String LOCALE_PATTERN = "^[a-z]{2,3}(-[A-Z]{2})?$";
    public static final String CURRENCY_PATTERN = "^[A-Z]{3}$";

    public record CreateTenantRequest(
            @NotBlank @Pattern(regexp = CODE_PATTERN, message = "must be 2-64 upper-case letters, digits, '_' or '-', starting with a letter")
            String tenantCode,
            @NotBlank @Size(max = 200) String tenantName,
            @NotNull Tenant.IsolationMode isolationMode,
            @NotBlank @Pattern(regexp = LOCALE_PATTERN, message = "must be a locale such as en-US") String defaultLocale,
            @NotBlank @Pattern(regexp = CURRENCY_PATTERN, message = "must be an ISO-4217 code such as USD") String defaultCurrency,
            @NotBlank @Size(max = 64) String timeZone) {
    }

    public record UpdateTenantRequest(
            @NotBlank @Size(max = 200) String tenantName,
            @NotNull Tenant.IsolationMode isolationMode,
            @NotBlank @Pattern(regexp = LOCALE_PATTERN, message = "must be a locale such as en-US") String defaultLocale,
            @NotBlank @Pattern(regexp = CURRENCY_PATTERN, message = "must be an ISO-4217 code such as USD") String defaultCurrency,
            @NotBlank @Size(max = 64) String timeZone) {
    }

    public record TenantResponse(String tenantId, String tenantCode, String tenantName, Tenant.Status status,
                                 Tenant.IsolationMode isolationMode, String defaultLocale, String defaultCurrency,
                                 String timeZone, Instant createdAt, Instant updatedAt, String createdBy,
                                 String updatedBy, long version, List<String> allowedOperations) {

        public static TenantResponse of(Tenant t) {
            return new TenantResponse(t.getPublicId(), t.getTenantCode(), t.getTenantName(), t.getStatus(),
                    t.getIsolationMode(), t.getDefaultLocale(), t.getDefaultCurrency(), t.getTimeZone(),
                    t.getCreatedAt(), t.getUpdatedAt(), t.getCreatedBy(), t.getUpdatedBy(), t.getRowVersion(),
                    LifecycleRules.allowedOperations(t.getStatus()).stream().map(Enum::name).toList());
        }
    }
}
