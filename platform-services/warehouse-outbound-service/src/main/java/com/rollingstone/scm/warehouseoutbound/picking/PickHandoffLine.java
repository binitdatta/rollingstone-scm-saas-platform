package com.rollingstone.scm.warehouseoutbound.picking;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * What a hand-off carried: each confirmation in the container and its quantity (append-only).
 */
@Entity
@Table(name = "pick_handoff_line", catalog = "scm_picking_db")
public class PickHandoffLine extends GovernedEntity {

    @Column(name = "handoff_id", nullable = false, updatable = false)
    private Long handoffId;

    @Column(name = "confirmation_id", nullable = false, updatable = false)
    private Long confirmationId;

    @Column(name = "qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal qty;

    protected PickHandoffLine() {
    }

    public PickHandoffLine(String tenantId, Long handoffId, Long confirmationId, BigDecimal qty) {
        super(tenantId);
        this.handoffId = handoffId;
        this.confirmationId = confirmationId;
        this.qty = qty;
    }

    public Long getHandoffId() { return handoffId; }
    public Long getConfirmationId() { return confirmationId; }
    public BigDecimal getQty() { return qty; }

    public interface Repository extends GovernedRepository<PickHandoffLine> {
        List<PickHandoffLine> findByTenantIdAndHandoffIdInOrderById(String tenantId, Collection<Long> handoffIds);
    }
}
