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
 * Quantity of a line the warehouse will not pick (cancelled before release to picking). command_id is the RELEASE
 * command that gives its reservation back to inventory; order-management hears of it once inventory confirmed.
 */
@Entity
@Table(name = "outbound_cancellation")
public class OutboundCancellation extends GovernedEntity {

    public enum Status { PENDING_RELEASE, RELEASED, FAILED }

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "command_id", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandId;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected OutboundCancellation() {
    }

    public OutboundCancellation(String tenantId, Long lineId, byte[] commandId, BigDecimal quantity, String reasonCode, String comment) {
        super(tenantId);
        this.lineId = lineId;
        this.commandId = commandId;
        this.quantity = quantity;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getLineId() { return lineId; }
    public byte[] getCommandId() { return commandId; }
    public BigDecimal getQuantity() { return quantity; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<OutboundCancellation> {
        List<OutboundCancellation> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);

        Optional<OutboundCancellation> findByTenantIdAndId(String tenantId, Long id);
    }
}
