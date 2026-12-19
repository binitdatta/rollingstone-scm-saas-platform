package com.rollingstone.scm.inbound.model;

import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * A kind of inbound order (STANDARD, ASN_REQUIRED, DIRECT ...) and its receiving rules: whether receipts need an ASN
 * and whether received stock gets putaway tasks. Copied from the platform template into every tenant.
 */
@Entity
@Table(name = "inbound_order_type")
public class InboundOrderType extends GovernedEntity {

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "requires_asn", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean requiresAsn;

    @Column(name = "putaway_required", nullable = false, columnDefinition = "tinyint unsigned")
    private boolean putawayRequired;

    protected InboundOrderType() {
    }

    public InboundOrderType(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public boolean isRequiresAsn() { return requiresAsn; }
    public void setRequiresAsn(boolean requiresAsn) { this.requiresAsn = requiresAsn; }
    public boolean isPutawayRequired() { return putawayRequired; }
    public void setPutawayRequired(boolean putawayRequired) { this.putawayRequired = putawayRequired; }

    public interface Repository extends GovernedRepository<InboundOrderType> {
        Optional<InboundOrderType> findByTenantIdAndCode(String tenantId, String code);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from InboundOrderType e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<InboundOrderType> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                                      @Param("q") String q, Pageable pageable);
    }
}
