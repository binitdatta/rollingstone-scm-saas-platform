package com.rollingstone.scm.platform.outbox;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, String> {

    /**
     * Claims a batch for this relay instance. {@code FOR UPDATE SKIP LOCKED} lets several service replicas relay in
     * parallel without double-publishing: rows locked by one replica are skipped by the others. Expired leases
     * (a replica crashed mid-publish) become claimable again.
     */
    @Query(value = """
            SELECT event_id FROM outbox_event
             WHERE (status = 'PENDING' AND next_attempt_at <= :now)
                OR (status = 'PROCESSING' AND lease_until < :now)
             ORDER BY occurred_at
             LIMIT :limit
             FOR UPDATE SKIP LOCKED""", nativeQuery = true)
    List<String> lockClaimable(@Param("now") Instant now, @Param("limit") int limit);

    @Modifying
    @Query("update OutboxEvent e set e.status = com.rollingstone.scm.platform.outbox.OutboxEvent.Status.PROCESSING, "
            + "e.leaseUntil = :leaseUntil where e.eventId in :ids")
    int lease(@Param("ids") List<String> ids, @Param("leaseUntil") Instant leaseUntil);

    long countByStatus(OutboxEvent.Status status);

    Page<OutboxEvent> findByStatus(OutboxEvent.Status status, Pageable pageable);

    Page<OutboxEvent> findByTenantPublicId(String tenantPublicId, Pageable pageable);

    Page<OutboxEvent> findByStatusAndTenantPublicId(OutboxEvent.Status status, String tenantPublicId, Pageable pageable);

    java.util.Optional<OutboxEvent> findFirstByStatusOrderByOccurredAtAsc(OutboxEvent.Status status);
}
