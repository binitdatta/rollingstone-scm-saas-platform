package com.rollingstone.scm.warehouseoutbound.outbox;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Claims a batch for this relay instance. {@code FOR UPDATE SKIP LOCKED} lets several replicas relay in parallel
     * without double-publishing; a claim whose lease expired (the replica crashed) becomes claimable again.
     */
    @Query(value = """
            SELECT event_id FROM outbox_event
             WHERE (publish_status = 'PENDING' AND available_at <= :now)
                OR (publish_status = 'CLAIMED' AND lease_until < :now)
             ORDER BY occurred_at
             LIMIT :limit
             FOR UPDATE SKIP LOCKED""", nativeQuery = true)
    List<byte[]> lockClaimable(@Param("now") Instant now, @Param("limit") int limit);

    @Modifying
    @Query("update OutboxEvent e set e.publishStatus = com.rollingstone.scm.warehouseoutbound.outbox.OutboxEvent.Status.CLAIMED, "
            + "e.leaseOwner = :owner, e.leaseUntil = :leaseUntil where e.eventId in :ids")
    int claim(@Param("ids") List<UUID> ids, @Param("owner") String owner, @Param("leaseUntil") Instant leaseUntil);

    long countByPublishStatus(OutboxEvent.Status status);

    List<OutboxEvent> findByTenantIdOrderByOccurredAtDesc(String tenantId, Pageable pageable);
}
