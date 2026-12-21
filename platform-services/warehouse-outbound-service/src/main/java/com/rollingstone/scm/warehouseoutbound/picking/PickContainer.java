package com.rollingstone.scm.warehouseoutbound.picking;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * A tote or carton a picker fills for one run (barcode as scanned). OPEN while it is filled, HANDED_OFF once it is
 * put down at staging.
 */
@Entity
@Table(name = "pick_container", catalog = "scm_picking_db")
public class PickContainer extends GovernedEntity {

    public enum Status { OPEN, HANDED_OFF }

    @Column(name = "run_id", nullable = false, updatable = false)
    private Long runId;

    @Column(name = "container_ref")
    private Long containerRef;

    @Column(name = "barcode", nullable = false, updatable = false, length = 100)
    private String barcode;

    @Column(name = "container_type", nullable = false, updatable = false, length = 64)
    private String containerType;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "outbound_order_ref", updatable = false)
    private Long outboundOrderRef;

    protected PickContainer() {
    }

    public PickContainer(String tenantId, Long runId, String barcode, String containerType, Long outboundOrderRef) {
        super(tenantId);
        this.runId = runId;
        this.barcode = barcode;
        this.containerType = containerType;
        this.outboundOrderRef = outboundOrderRef;
    }

    public Long getRunId() { return runId; }
    public Long getContainerRef() { return containerRef; }
    public void setContainerRef(Long containerRef) { this.containerRef = containerRef; }
    public String getBarcode() { return barcode; }
    public String getContainerType() { return containerType; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Long getOutboundOrderRef() { return outboundOrderRef; }

    public interface Repository extends GovernedRepository<PickContainer> {
        Optional<PickContainer> findByTenantIdAndRunIdAndBarcode(String tenantId, Long runId, String barcode);

        List<PickContainer> findByTenantIdAndRunIdOrderById(String tenantId, Long runId);

        List<PickContainer> findByTenantIdAndBarcodeAndStatus(String tenantId, String barcode, Status status);

        Optional<PickContainer> findByTenantIdAndId(String tenantId, Long id);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from PickContainer e where e.id = :id")
        PickContainer lockById(@Param("id") Long id);
    }
}
