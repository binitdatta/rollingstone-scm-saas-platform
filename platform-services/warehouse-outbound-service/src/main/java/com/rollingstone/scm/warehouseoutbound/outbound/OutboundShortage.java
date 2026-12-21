package com.rollingstone.scm.warehouseoutbound.outbound;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Quantity of a line that could not be picked (a short pick, or nothing reserved for it when the pick run was built).
 * REPORTED once inventory released the reservation and order-management was told (it backorders the quantity).
 */
@Entity
@Table(name = "outbound_shortage")
public class OutboundShortage extends GovernedEntity {

    public enum Status { OPEN, REPORTED }

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "shortage_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal shortageQty;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "resolution_code", length = 64)
    private String resolutionCode;

    @Column(name = "short_pick_ref", updatable = false)
    private Long shortPickRef;

    protected OutboundShortage() {
    }

    public OutboundShortage(String tenantId, Long lineId, BigDecimal shortageQty, String reasonCode, Long shortPickRef) {
        super(tenantId);
        this.lineId = lineId;
        this.shortageQty = shortageQty;
        this.reasonCode = reasonCode;
        this.shortPickRef = shortPickRef;
    }

    public Long getLineId() { return lineId; }
    public BigDecimal getShortageQty() { return shortageQty; }
    public String getReasonCode() { return reasonCode; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getResolutionCode() { return resolutionCode; }
    public void setResolutionCode(String resolutionCode) { this.resolutionCode = resolutionCode; }
    public Long getShortPickRef() { return shortPickRef; }

    public interface Repository extends GovernedRepository<OutboundShortage> {
        List<OutboundShortage> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);

        Optional<OutboundShortage> findByTenantIdAndShortPickRef(String tenantId, Long shortPickRef);
    }
}
