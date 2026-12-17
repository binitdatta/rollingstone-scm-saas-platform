package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** The delivery commitment of an account for a period: priority, days to deliver, partial shipments, backorders, signature. */
@Entity
@Table(name = "customer_service_profile")
public class CustomerServiceProfile extends GovernedEntity {

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "profile_code", nullable = false)
    private String profileCode;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned")
    private Integer priority;

    @Column(name = "delivery_days", nullable = false, columnDefinition = "int unsigned")
    private Integer deliveryDays;

    @Column(name = "partial_ship_allowed", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean partialShipAllowed;

    @Column(name = "backorder_allowed", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean backorderAllowed;

    @Column(name = "signature_required", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean signatureRequired;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CustomerServiceProfile() {
    }

    public CustomerServiceProfile(String tenantId) {
        super(tenantId);
    }

    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public String getProfileCode() { return profileCode; }
    public void setProfileCode(String profileCode) { this.profileCode = profileCode; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }
    public Integer getDeliveryDays() { return deliveryDays; }
    public void setDeliveryDays(Integer deliveryDays) { this.deliveryDays = deliveryDays; }
    public Boolean isPartialShipAllowed() { return partialShipAllowed; }
    public void setPartialShipAllowed(Boolean partialShipAllowed) { this.partialShipAllowed = partialShipAllowed; }
    public Boolean isBackorderAllowed() { return backorderAllowed; }
    public void setBackorderAllowed(Boolean backorderAllowed) { this.backorderAllowed = backorderAllowed; }
    public Boolean isSignatureRequired() { return signatureRequired; }
    public void setSignatureRequired(Boolean signatureRequired) { this.signatureRequired = signatureRequired; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CustomerServiceProfile> {
        java.util.List<CustomerServiceProfile> findByTenantIdAndAccountId(String tenantId, Long accountId);
    }
}
