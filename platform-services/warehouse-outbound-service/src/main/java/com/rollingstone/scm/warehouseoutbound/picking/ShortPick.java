package com.rollingstone.scm.warehouseoutbound.picking;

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
 * Quantity of a pick line that is not there (reason: NOT_FOUND, DAMAGED, NOT_RESERVED ...). PENDING_RELEASE until
 * inventory confirms the RELEASE command that gives the reservation of that balance back; RELEASED, or FAILED.
 */
@Entity
@Table(name = "short_pick", catalog = "scm_picking_db")
public class ShortPick extends GovernedEntity {

    public enum Status { PENDING_RELEASE, RELEASED, FAILED }

    @Column(name = "pick_line_id", nullable = false, updatable = false)
    private Long pickLineId;

    @Column(name = "shortage_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] shortageUuid;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal qty;

    @Column(name = "resolution", nullable = false, length = 64)
    private String resolution;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected ShortPick() {
    }

    public ShortPick(String tenantId, Long pickLineId, byte[] shortageUuid, String reasonCode, BigDecimal qty, String comment) {
        super(tenantId);
        this.pickLineId = pickLineId;
        this.shortageUuid = shortageUuid;
        this.reasonCode = reasonCode;
        this.qty = qty;
        this.comment = comment;
    }

    public Long getPickLineId() { return pickLineId; }
    public byte[] getShortageUuid() { return shortageUuid; }
    public String getReasonCode() { return reasonCode; }
    public BigDecimal getQty() { return qty; }
    public String getResolution() { return resolution; }
    public void setResolution(String resolution) { this.resolution = resolution; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<ShortPick> {
        List<ShortPick> findByTenantIdAndPickLineIdInOrderById(String tenantId, Collection<Long> pickLineIds);

        Optional<ShortPick> findByTenantIdAndId(String tenantId, Long id);
    }
}
