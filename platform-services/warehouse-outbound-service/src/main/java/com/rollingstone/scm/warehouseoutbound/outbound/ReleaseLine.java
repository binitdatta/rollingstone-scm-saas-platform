package com.rollingstone.scm.warehouseoutbound.outbound;

import java.math.BigDecimal;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * How much of a line a release passed to picking (base unit).
 */
@Entity
@Table(name = "release_line")
public class ReleaseLine extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "request_id", nullable = false, updatable = false)
    private Long requestId;

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "release_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal releaseQty;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    protected ReleaseLine() {
    }

    public ReleaseLine(String tenantId, Long orderId, Long requestId, Long lineId, BigDecimal releaseQty) {
        super(tenantId);
        this.orderId = orderId;
        this.requestId = requestId;
        this.lineId = lineId;
        this.releaseQty = releaseQty;
    }

    public Long getOrderId() { return orderId; }
    public Long getRequestId() { return requestId; }
    public Long getLineId() { return lineId; }
    public BigDecimal getReleaseQty() { return releaseQty; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReleaseLine> {
        List<ReleaseLine> findByTenantIdAndRequestIdOrderById(String tenantId, Long requestId);
    }
}
