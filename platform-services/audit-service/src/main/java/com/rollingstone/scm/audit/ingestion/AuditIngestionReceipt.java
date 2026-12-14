package com.rollingstone.scm.audit.ingestion;

import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Proof of ingestion: which Kafka message (cluster, topic, partition, offset) produced which audit event. The unique
 * key on the coordinates makes redelivery of the same message a no-op; a duplicate event published twice by a
 * producer (two offsets, one event id) yields two receipts pointing at the single stored event.
 */
@Entity
@Immutable
@Table(name = "audit_ingestion_receipt")
public class AuditIngestionReceipt {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "receipt_id")
    private Long receiptId;

    @Column(name = "audit_id", nullable = false)
    private Long auditId;

    @Column(name = "broker_cluster", nullable = false, length = 128)
    private String brokerCluster;

    @Column(name = "topic_name", nullable = false, length = 249)
    private String topicName;

    @Column(name = "partition_no", nullable = false, columnDefinition = "int unsigned")
    private Integer partitionNo;

    @Column(name = "message_offset", nullable = false)
    private Long messageOffset;

    @Column(name = "ingested_at", nullable = false)
    private Instant ingestedAt;

    protected AuditIngestionReceipt() {
    }

    public AuditIngestionReceipt(Long auditId, String brokerCluster, String topicName, int partitionNo, long messageOffset,
                                 Instant ingestedAt) {
        this.auditId = auditId;
        this.brokerCluster = brokerCluster;
        this.topicName = topicName;
        this.partitionNo = partitionNo;
        this.messageOffset = messageOffset;
        this.ingestedAt = ingestedAt;
    }

    public Long getReceiptId() { return receiptId; }
    public Long getAuditId() { return auditId; }
    public String getBrokerCluster() { return brokerCluster; }
    public String getTopicName() { return topicName; }
    public Integer getPartitionNo() { return partitionNo; }
    public Long getMessageOffset() { return messageOffset; }
    public Instant getIngestedAt() { return ingestedAt; }

    public interface Repository extends JpaRepository<AuditIngestionReceipt, Long> {
        boolean existsByBrokerClusterAndTopicNameAndPartitionNoAndMessageOffset(String cluster, String topic, Integer partition,
                                                                               Long offset);

        List<AuditIngestionReceipt> findByAuditIdOrderByReceiptIdAsc(Long auditId);
    }
}
