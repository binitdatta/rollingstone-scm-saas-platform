package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A store the tenant runs, on its STORE facility in enterprise-service, addressed by its code. */
@Entity
@Table(name = "retail_store")
public class RetailStore extends GovernedEntity {

    public enum StoreStatus { PLANNED, OPEN, TEMP_CLOSED, CLOSED }

    @Column(name = "store_code", nullable = false, updatable = false)
    private String storeCode;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "facility_ref", nullable = false)
    private String facilityRef;

    @Column(name = "organization_ref", nullable = false)
    private String organizationRef;

    @Column(name = "format_id", nullable = false)
    private Long formatId;

    @Column(name = "time_zone", nullable = false)
    private String timeZone;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "opening_date", columnDefinition = "date")
    private LocalDate openingDate;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "closing_date", columnDefinition = "date")
    private LocalDate closingDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private StoreStatus status;

    protected RetailStore() {
    }

    public RetailStore(String tenantId, String code) {
        super(tenantId);
        this.storeCode = code;
    }

    public String getStoreCode() { return storeCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getFacilityRef() { return facilityRef; }
    public void setFacilityRef(String facilityRef) { this.facilityRef = facilityRef; }
    public String getOrganizationRef() { return organizationRef; }
    public void setOrganizationRef(String organizationRef) { this.organizationRef = organizationRef; }
    public Long getFormatId() { return formatId; }
    public void setFormatId(Long formatId) { this.formatId = formatId; }
    public String getTimeZone() { return timeZone; }
    public void setTimeZone(String timeZone) { this.timeZone = timeZone; }
    public LocalDate getOpeningDate() { return openingDate; }
    public void setOpeningDate(LocalDate openingDate) { this.openingDate = openingDate; }
    public LocalDate getClosingDate() { return closingDate; }
    public void setClosingDate(LocalDate closingDate) { this.closingDate = closingDate; }
    public StoreStatus getStatus() { return status; }
    public void setStatus(StoreStatus status) { this.status = status; }

    public interface Repository extends GovernedRepository<RetailStore> {
        java.util.Optional<RetailStore> findByTenantIdAndStoreCode(String tenantId, String storeCode);
        boolean existsByTenantIdAndStoreCode(String tenantId, String storeCode);
        java.util.Optional<RetailStore> findByTenantIdAndFacilityRef(String tenantId, String facilityRef);
        java.util.List<RetailStore> findByTenantIdAndFormatId(String tenantId, Long formatId);
        java.util.List<RetailStore> findByTenantIdOrderByStoreCode(String tenantId);
        @org.springframework.data.jpa.repository.Query("select e from RetailStore e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.storeCode) like :q or lower(e.name) like :q)")
        org.springframework.data.domain.Page<RetailStore> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
