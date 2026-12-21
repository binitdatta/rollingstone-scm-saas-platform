package com.rollingstone.scm.warehouseoutbound.picking;

import java.math.BigDecimal;
import java.time.Instant;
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
 * A quantity picked from a pick line's balance into a container (confirmation_uuid: counted once). PENDING_ISSUE
 * until inventory confirms the ISSUE command written with it; ISSUED, or FAILED when inventory refused it.
 */
@Entity
@Table(name = "pick_confirmation", catalog = "scm_picking_db")
public class PickConfirmation extends GovernedEntity {

    public enum Status { PENDING_ISSUE, ISSUED, FAILED }

    @Column(name = "pick_line_id", nullable = false, updatable = false)
    private Long pickLineId;

    @Column(name = "session_id", updatable = false)
    private Long sessionId;

    @Column(name = "container_id", nullable = false, updatable = false)
    private Long containerId;

    @Column(name = "confirmation_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] confirmationUuid;

    @Column(name = "qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal qty;

    @Column(name = "source_hu_ref", updatable = false, length = 64)
    private String sourceHuRef;

    @Column(name = "lot_ref", updatable = false, length = 64)
    private String lotRef;

    @Column(name = "confirmed_at", nullable = false, updatable = false)
    private Instant confirmedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected PickConfirmation() {
    }

    public PickConfirmation(String tenantId, Long pickLineId, Long sessionId, Long containerId, byte[] confirmationUuid, BigDecimal qty, String sourceHuRef, String lotRef, Instant confirmedAt) {
        super(tenantId);
        this.pickLineId = pickLineId;
        this.sessionId = sessionId;
        this.containerId = containerId;
        this.confirmationUuid = confirmationUuid;
        this.qty = qty;
        this.sourceHuRef = sourceHuRef;
        this.lotRef = lotRef;
        this.confirmedAt = confirmedAt;
    }

    public Long getPickLineId() { return pickLineId; }
    public Long getSessionId() { return sessionId; }
    public Long getContainerId() { return containerId; }
    public byte[] getConfirmationUuid() { return confirmationUuid; }
    public BigDecimal getQty() { return qty; }
    public String getSourceHuRef() { return sourceHuRef; }
    public String getLotRef() { return lotRef; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<PickConfirmation> {
        List<PickConfirmation> findByTenantIdAndPickLineIdInOrderById(String tenantId, Collection<Long> pickLineIds);

        List<PickConfirmation> findByTenantIdAndContainerIdOrderById(String tenantId, Long containerId);

        Optional<PickConfirmation> findByTenantIdAndId(String tenantId, Long id);
    }
}
