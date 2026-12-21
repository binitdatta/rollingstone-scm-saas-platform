package com.rollingstone.scm.ordermanagement.model;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Where an order comes from (WEB, CALL_CENTER, B2B, STORE ...) and, optionally, the facility its orders ship from
 * when the order taker names none. Copied from the platform template into every tenant (without a facility: facility
 * codes belong to a tenant).
 */
@Entity
@Table(name = "sales_channel")
public class SalesChannel extends GovernedEntity {

    /** The kinds of channel an order may come through. */
    public static final List<String> TYPES = List.of("WEB", "CALL_CENTER", "B2B", "EDI", "STORE", "MARKETPLACE");

    @Column(name = "channel_code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "channel_name", nullable = false, length = 200)
    private String name;

    @Column(name = "channel_type", nullable = false, length = 64)
    private String channelType;

    @Column(name = "default_facility_ref", length = 64)
    private String defaultFacilityRef;

    /** Kept equal to the life cycle for readers of the table; the life cycle decides. */
    @Column(name = "status", nullable = false, length = 64)
    private String status = "OPEN";

    protected SalesChannel() {
    }

    public SalesChannel(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getChannelType() { return channelType; }
    public void setChannelType(String channelType) { this.channelType = channelType; }
    public String getDefaultFacilityRef() { return defaultFacilityRef; }
    public void setDefaultFacilityRef(String defaultFacilityRef) { this.defaultFacilityRef = defaultFacilityRef; }
    public String getStatus() { return status; }

    public interface Repository extends GovernedRepository<SalesChannel> {
        Optional<SalesChannel> findByTenantIdAndCode(String tenantId, String code);

        List<SalesChannel> findByTenantIdOrderByCode(String tenantId);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from SalesChannel e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<SalesChannel> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                                  @Param("q") String q, Pageable pageable);
    }
}
