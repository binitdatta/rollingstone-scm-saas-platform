package com.rollingstone.scm.platform.ui;

import java.time.LocalDate;
import java.time.ZoneOffset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.rollingstone.scm.platform.organization.Organization;
import com.rollingstone.scm.platform.organization.OrganizationDtos.CreateOrganizationRequest;
import com.rollingstone.scm.platform.subscription.SubscriptionDtos.SubscriptionRequest;
import com.rollingstone.scm.platform.subscription.TenantSubscription;
import com.rollingstone.scm.platform.tenant.Tenant;
import com.rollingstone.scm.platform.tenant.TenantDtos;
import com.rollingstone.scm.platform.tenant.TenantDtos.CreateTenantRequest;
import com.rollingstone.scm.platform.tenant.TenantDtos.UpdateTenantRequest;

/**
 * Form-backing objects for the Thymeleaf UI. HTML forms bind to mutable beans, so they are kept apart from the
 * immutable API records; each form converts itself into the API request the services already validate.
 */
public final class UiForms {

    private UiForms() {
    }

    public static class TenantForm {
        /** Generated when the form is rendered: a double-click or browser re-submit replays instead of duplicating. */
        private String idempotencyKey;
        private long version;
        @NotBlank @Pattern(regexp = TenantDtos.CODE_PATTERN, message = "2-64 upper-case letters, digits, '_' or '-', starting with a letter")
        private String tenantCode;
        @NotBlank @Size(max = 200)
        private String tenantName;
        @NotNull
        private Tenant.IsolationMode isolationMode = Tenant.IsolationMode.SHARED;
        @NotBlank @Pattern(regexp = TenantDtos.LOCALE_PATTERN, message = "a locale such as en-US")
        private String defaultLocale = "en-US";
        @NotBlank @Pattern(regexp = TenantDtos.CURRENCY_PATTERN, message = "an ISO-4217 code such as USD")
        private String defaultCurrency = "USD";
        @NotBlank @Size(max = 64)
        private String timeZone = "UTC";

        public static TenantForm of(Tenant t) {
            TenantForm f = new TenantForm();
            f.version = t.getRowVersion();
            f.tenantCode = t.getTenantCode();
            f.tenantName = t.getTenantName();
            f.isolationMode = t.getIsolationMode();
            f.defaultLocale = t.getDefaultLocale();
            f.defaultCurrency = t.getDefaultCurrency();
            f.timeZone = t.getTimeZone();
            return f;
        }

        public CreateTenantRequest toCreate() {
            return new CreateTenantRequest(tenantCode, tenantName, isolationMode, defaultLocale, defaultCurrency, timeZone);
        }

        public UpdateTenantRequest toUpdate() {
            return new UpdateTenantRequest(tenantName, isolationMode, defaultLocale, defaultCurrency, timeZone);
        }

        public String getIdempotencyKey() { return idempotencyKey; }
        public void setIdempotencyKey(String v) { idempotencyKey = v; }
        public long getVersion() { return version; }
        public void setVersion(long v) { version = v; }
        public String getTenantCode() { return tenantCode; }
        public void setTenantCode(String v) { tenantCode = v == null ? null : v.trim().toUpperCase(); }
        public String getTenantName() { return tenantName; }
        public void setTenantName(String v) { tenantName = v; }
        public Tenant.IsolationMode getIsolationMode() { return isolationMode; }
        public void setIsolationMode(Tenant.IsolationMode v) { isolationMode = v; }
        public String getDefaultLocale() { return defaultLocale; }
        public void setDefaultLocale(String v) { defaultLocale = v; }
        public String getDefaultCurrency() { return defaultCurrency; }
        public void setDefaultCurrency(String v) { defaultCurrency = v == null ? null : v.trim().toUpperCase(); }
        public String getTimeZone() { return timeZone; }
        public void setTimeZone(String v) { timeZone = v; }
    }

    public static class OrganizationForm {
        @NotBlank @Pattern(regexp = TenantDtos.CODE_PATTERN, message = "upper-case letters, digits, '_' or '-'")
        private String organizationCode;
        @NotBlank @Size(max = 200)
        private String organizationName;
        @NotNull
        private Organization.Type organizationType = Organization.Type.LEGAL_ENTITY;
        private String parentOrganizationId;
        @Pattern(regexp = "^$|^[A-Z]{2}$", message = "ISO-3166 alpha-2, e.g. US")
        private String countryCode;

        public CreateOrganizationRequest toRequest() {
            return new CreateOrganizationRequest(organizationCode, organizationName, organizationType,
                    parentOrganizationId == null || parentOrganizationId.isBlank() ? null : parentOrganizationId, null,
                    countryCode == null || countryCode.isBlank() ? null : countryCode);
        }

        public String getOrganizationCode() { return organizationCode; }
        public void setOrganizationCode(String v) { organizationCode = v == null ? null : v.trim().toUpperCase(); }
        public String getOrganizationName() { return organizationName; }
        public void setOrganizationName(String v) { organizationName = v; }
        public Organization.Type getOrganizationType() { return organizationType; }
        public void setOrganizationType(Organization.Type v) { organizationType = v; }
        public String getParentOrganizationId() { return parentOrganizationId; }
        public void setParentOrganizationId(String v) { parentOrganizationId = v; }
        public String getCountryCode() { return countryCode; }
        public void setCountryCode(String v) { countryCode = v == null ? null : v.trim().toUpperCase(); }
    }

    public static class SubscriptionForm {
        @NotBlank
        private String planCode = "ESSENTIALS";
        @NotNull
        private TenantSubscription.Status status = TenantSubscription.Status.TRIAL;
        @NotNull
        private LocalDate startsOn = LocalDate.now(ZoneOffset.UTC);
        private LocalDate endsOn;
        @Size(max = 128)
        private String externalContractRef;

        public SubscriptionRequest toRequest() {
            return new SubscriptionRequest(planCode, status, startsOn.atStartOfDay().toInstant(ZoneOffset.UTC),
                    endsOn == null ? null : endsOn.atStartOfDay().toInstant(ZoneOffset.UTC),
                    externalContractRef == null || externalContractRef.isBlank() ? null : externalContractRef);
        }

        public String getPlanCode() { return planCode; }
        public void setPlanCode(String v) { planCode = v; }
        public TenantSubscription.Status getStatus() { return status; }
        public void setStatus(TenantSubscription.Status v) { status = v; }
        public LocalDate getStartsOn() { return startsOn; }
        public void setStartsOn(LocalDate v) { startsOn = v; }
        public LocalDate getEndsOn() { return endsOn; }
        public void setEndsOn(LocalDate v) { endsOn = v; }
        public String getExternalContractRef() { return externalContractRef; }
        public void setExternalContractRef(String v) { externalContractRef = v; }
    }
}
