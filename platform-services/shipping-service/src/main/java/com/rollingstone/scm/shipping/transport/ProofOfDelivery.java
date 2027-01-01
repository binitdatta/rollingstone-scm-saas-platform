package com.rollingstone.scm.shipping.transport;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.shipping.model.GovernedEntity;
import com.rollingstone.scm.shipping.model.GovernedRepository;

/**
 * Who signed for the goods of a stop, and when. Append-only.
 */
@Entity
@Table(name = "proof_of_delivery", catalog = "scm_transportation_execution_db")
public class ProofOfDelivery extends GovernedEntity {

    @Column(name = "stop_id", nullable = false, updatable = false)
    private Long stopId;

    @Column(name = "pod_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] podUuid;

    @Column(name = "received_on", nullable = false, updatable = false)
    private LocalDate receivedOn;

    @Column(name = "received_by", nullable = false, updatable = false, length = 200)
    private String receivedBy;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    @Column(name = "status", nullable = false, updatable = false, length = 64)
    private String status;

    protected ProofOfDelivery() {
    }

    public ProofOfDelivery(String tenantId, Long stopId, byte[] podUuid, LocalDate receivedOn, String receivedBy, String comment, String status) {
        super(tenantId);
        this.stopId = stopId;
        this.podUuid = podUuid;
        this.receivedOn = receivedOn;
        this.receivedBy = receivedBy;
        this.comment = comment;
        this.status = status;
    }

    public Long getStopId() { return stopId; }
    public byte[] getPodUuid() { return podUuid; }
    public LocalDate getReceivedOn() { return receivedOn; }
    public String getReceivedBy() { return receivedBy; }
    public String getComment() { return comment; }
    public String getStatus() { return status; }

    public interface Repository extends GovernedRepository<ProofOfDelivery> {
        List<ProofOfDelivery> findByTenantIdAndStopIdInOrderById(String tenantId, Collection<Long> stopIds);
    }
}
