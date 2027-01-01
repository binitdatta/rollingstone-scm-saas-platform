package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * A load offered to one carrier service at the price of its contract, and what the carrier answered. One open tender per load.
 */
@Entity
@Table(name = "tender", catalog = "scm_transportation_execution_db")
public class Tender extends GovernedEntity {

    public enum Status { OFFERED, ACCEPTED, DECLINED, WITHDRAWN }

    @Column(name = "load_id", nullable = false, updatable = false)
    private Long loadId;

    @Column(name = "carrier_ref", nullable = false, updatable = false, length = 64)
    private String carrierRef;

    @Column(name = "carrier_service_ref", nullable = false, updatable = false, length = 64)
    private String carrierServiceRef;

    @Column(name = "mode", nullable = false, updatable = false, length = 64)
    private String mode;

    @Column(name = "tender_number", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer tenderNumber;

    @Column(name = "tender_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] tenderUuid;

    @Column(name = "offered_cost", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal offeredCost;

    @Column(name = "currency", nullable = false, updatable = false, columnDefinition = "char(3)")
    private String currency;

    @Column(name = "quote", nullable = false, updatable = false, columnDefinition = "json")
    private String quote;

    @Column(name = "planned_delivery", nullable = false, updatable = false)
    private LocalDate plannedDelivery;

    @Column(name = "response_due", nullable = false, updatable = false)
    private Instant responseDue;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "answered_at")
    private Instant answeredAt;

    @Column(name = "answered_by", length = 255)
    private String answeredBy;

    @Column(name = "carrier_reference", length = 100)
    private String carrierReference;

    @Column(name = "reason", length = 1000)
    private String reason;

    protected Tender() {
    }

    public Tender(String tenantId, Long loadId, String carrierRef, String carrierServiceRef, String mode, Integer tenderNumber, byte[] tenderUuid, BigDecimal offeredCost, String currency, String quote, LocalDate plannedDelivery, Instant responseDue) {
        super(tenantId);
        this.loadId = loadId;
        this.carrierRef = carrierRef;
        this.carrierServiceRef = carrierServiceRef;
        this.mode = mode;
        this.tenderNumber = tenderNumber;
        this.tenderUuid = tenderUuid;
        this.offeredCost = offeredCost;
        this.currency = currency;
        this.quote = quote;
        this.plannedDelivery = plannedDelivery;
        this.responseDue = responseDue;
    }

    public Long getLoadId() { return loadId; }
    public String getCarrierRef() { return carrierRef; }
    public String getCarrierServiceRef() { return carrierServiceRef; }
    public String getMode() { return mode; }
    public Integer getTenderNumber() { return tenderNumber; }
    public byte[] getTenderUuid() { return tenderUuid; }
    public BigDecimal getOfferedCost() { return offeredCost; }
    public String getCurrency() { return currency; }
    public String getQuote() { return quote; }
    public LocalDate getPlannedDelivery() { return plannedDelivery; }
    public Instant getResponseDue() { return responseDue; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getAnsweredAt() { return answeredAt; }
    public void setAnsweredAt(Instant answeredAt) { this.answeredAt = answeredAt; }
    public String getAnsweredBy() { return answeredBy; }
    public void setAnsweredBy(String answeredBy) { this.answeredBy = answeredBy; }
    public String getCarrierReference() { return carrierReference; }
    public void setCarrierReference(String carrierReference) { this.carrierReference = carrierReference; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public interface Repository extends GovernedRepository<Tender> {
        List<Tender> findByTenantIdAndLoadIdOrderByTenderNumber(String tenantId, Long loadId);
    }
}
