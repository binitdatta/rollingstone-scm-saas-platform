package com.rollingstone.scm.warehouseoutbound.wave;

import java.time.Instant;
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
 * One outbound order in a wave. PLANNED -> RELEASED (its pick work exists), REFUSED (refusal says why) or REMOVED.
 */
@Entity
@Table(name = "wave_order", catalog = "scm_wave_db")
public class WaveOrder extends GovernedEntity {

    public enum Status { PLANNED, RELEASED, REFUSED, REMOVED }

    @Column(name = "wave_id", nullable = false, updatable = false)
    private Long waveId;

    @Column(name = "outbound_order_ref", nullable = false, updatable = false)
    private Long outboundOrderRef;

    @Column(name = "destination_type", nullable = false, length = 64, updatable = false)
    private String destinationType;

    @Column(name = "destination_ref", length = 64, updatable = false)
    private String destinationRef;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned", updatable = false)
    private Integer priority;

    @Column(name = "ship_by", updatable = false)
    private Instant shipBy;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "refusal", length = 500)
    private String refusal;

    protected WaveOrder() {
    }

    public WaveOrder(String tenantId, Long waveId, Long outboundOrderRef, String destinationType, String destinationRef, Integer priority, Instant shipBy) {
        super(tenantId);
        this.waveId = waveId;
        this.outboundOrderRef = outboundOrderRef;
        this.destinationType = destinationType;
        this.destinationRef = destinationRef;
        this.priority = priority;
        this.shipBy = shipBy;
    }

    public Long getWaveId() { return waveId; }
    public Long getOutboundOrderRef() { return outboundOrderRef; }
    public String getDestinationType() { return destinationType; }
    public String getDestinationRef() { return destinationRef; }
    public Integer getPriority() { return priority; }
    public Instant getShipBy() { return shipBy; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getRefusal() { return refusal; }
    public void setRefusal(String refusal) { this.refusal = refusal; }

    public interface Repository extends GovernedRepository<WaveOrder> {
        List<WaveOrder> findByTenantIdAndWaveIdOrderById(String tenantId, Long waveId);

        /** [outbound order id, Wave] of the orders that are in an open wave (an order is in one PLANNED or RELEASING wave at most). */
        @Query("select o.outboundOrderRef, w from WaveOrder o join Wave w on w.id = o.waveId where o.tenantId = :tenantId and o.outboundOrderRef in :orders and o.status = :planned and w.status in :open")
        List<Object[]> inOpenWaves(@Param("tenantId") String tenantId, @Param("orders") java.util.Collection<Long> orders, @Param("planned") Status planned, @Param("open") List<Wave.Status> open);

        Optional<WaveOrder> findByTenantIdAndWaveIdAndOutboundOrderRef(String tenantId, Long waveId, Long outboundOrderRef);

        /** The wave an order was released with, or still waits in, newest first. */
        @Query("select w from WaveOrder o join Wave w on w.id = o.waveId where o.tenantId = :tenantId and o.outboundOrderRef = :order and o.status in :in and w.status <> :not order by w.id desc")
        List<Wave> wavesOf(@Param("tenantId") String tenantId, @Param("order") Long order, @Param("in") List<Status> in, @Param("not") Wave.Status not);
    }
}
