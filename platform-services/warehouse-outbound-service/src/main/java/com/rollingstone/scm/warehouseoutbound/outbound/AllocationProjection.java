package com.rollingstone.scm.warehouseoutbound.outbound;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * What inventory holds for a line, mirrored from inventory's own answers (GET at release, every issue and release
 * after): allocated (reserved), consumed (issued) and released, base unit. source_version counts the answers taken.
 */
@Entity
@Table(name = "allocation_projection")
public class AllocationProjection extends GovernedEntity {

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "allocation_ref", nullable = false, updatable = false)
    private Long allocationRef;

    @Column(name = "allocation_key", nullable = false, updatable = false, length = 64)
    private String allocationKey;

    @Column(name = "allocated_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal allocatedQty;

    @Column(name = "consumed_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal consumedQty;

    @Column(name = "released_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal releasedQty;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    @Column(name = "source_version", nullable = false)
    private Long sourceVersion;

    protected AllocationProjection() {
    }

    public AllocationProjection(String tenantId, Long lineId, Long allocationRef, String allocationKey) {
        super(tenantId);
        this.lineId = lineId;
        this.allocationRef = allocationRef;
        this.allocationKey = allocationKey;
    }

    public Long getLineId() { return lineId; }
    public Long getAllocationRef() { return allocationRef; }
    public String getAllocationKey() { return allocationKey; }
    public BigDecimal getAllocatedQty() { return allocatedQty; }
    public void setAllocatedQty(BigDecimal allocatedQty) { this.allocatedQty = allocatedQty; }
    public BigDecimal getConsumedQty() { return consumedQty; }
    public void setConsumedQty(BigDecimal consumedQty) { this.consumedQty = consumedQty; }
    public BigDecimal getReleasedQty() { return releasedQty; }
    public void setReleasedQty(BigDecimal releasedQty) { this.releasedQty = releasedQty; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Long getSourceVersion() { return sourceVersion; }
    public void setSourceVersion(Long sourceVersion) { this.sourceVersion = sourceVersion; }

    public interface Repository extends GovernedRepository<AllocationProjection> {
        List<AllocationProjection> findByTenantIdAndLineIdInOrderById(String tenantId, Collection<Long> lineIds);

        Optional<AllocationProjection> findByTenantIdAndLineIdAndAllocationRef(String tenantId, Long lineId, Long allocationRef);

        List<AllocationProjection> findByTenantIdAndAllocationKey(String tenantId, String allocationKey);
    }
}
