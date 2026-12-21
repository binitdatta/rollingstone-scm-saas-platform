package com.rollingstone.scm.warehouseoutbound.model;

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
 * How picking is organised (governed setup, in scm_picking_db): the method (DISCRETE: one outbound order per pick run,
 * one pick work per source location, walked in location order), the container type pickers fill, and where picked
 * containers are handed off by default. facility NULL = every facility of the tenant; a strategy for the order's
 * facility wins over one without. Copied from the platform template into every tenant (without facility or staging
 * location: those belong to a tenant).
 */
@Entity
@Table(name = "pick_strategy", catalog = "scm_picking_db")
public class PickStrategy extends GovernedEntity {

    /** Picking methods this service can run now; ZONE and BATCH (several orders in one run) come with waves. */
    public static final List<String> METHODS = List.of("DISCRETE");
    /** What pickers fill. */
    public static final List<String> CONTAINER_TYPES = List.of("TOTE", "CARTON", "PALLET", "CART");

    @Column(name = "code", nullable = false, updatable = false, length = 100)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "facility_ref", length = 64)
    private String facilityRef;

    @Column(name = "method", nullable = false, length = 64)
    private String method;

    @Column(name = "container_type", nullable = false, length = 64)
    private String containerType;

    @Column(name = "staging_location_ref", length = 64)
    private String stagingLocationRef;

    /** Rules for later strategies (zones, batching); unused by DISCRETE. */
    @Column(name = "rules", columnDefinition = "json")
    private String rules;

    @Column(name = "version", nullable = false)
    private Integer version = 1;

    protected PickStrategy() {
    }

    public PickStrategy(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getFacilityRef() { return facilityRef; }
    public void setFacilityRef(String facilityRef) { this.facilityRef = facilityRef; }
    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method; }
    public String getContainerType() { return containerType; }
    public void setContainerType(String containerType) { this.containerType = containerType; }
    public String getStagingLocationRef() { return stagingLocationRef; }
    public void setStagingLocationRef(String stagingLocationRef) { this.stagingLocationRef = stagingLocationRef; }
    public String getRules() { return rules; }
    public Integer getVersion() { return version; }

    public interface Repository extends GovernedRepository<PickStrategy> {
        Optional<PickStrategy> findByTenantIdAndCode(String tenantId, String code);

        Optional<PickStrategy> findByTenantIdAndId(String tenantId, Long id);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        /** ACTIVE strategies that apply to a facility: its own first, then those for every facility; by code. */
        @Query("select e from PickStrategy e where e.tenantId = :tenantId and e.lifecycleStatus = com.rollingstone.scm.warehouseoutbound.model.GovernedEntity.Lifecycle.ACTIVE"
                + " and (e.facilityRef = :facility or e.facilityRef is null) order by case when e.facilityRef is null then 1 else 0 end, e.code")
        List<PickStrategy> applicable(@Param("tenantId") String tenantId, @Param("facility") String facility);

        @Query("select e from PickStrategy e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q or lower(e.facilityRef) like :q)")
        Page<PickStrategy> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                                  @Param("q") String q, Pageable pageable);
    }
}
