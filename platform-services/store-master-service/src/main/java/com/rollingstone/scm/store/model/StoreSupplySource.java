package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A facility (DC) that replenishes a store, in order of preference, with its lead time. */
@Entity
@Table(name = "store_supply_source")
public class StoreSupplySource extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "source_facility_ref", nullable = false)
    private String sourceFacilityRef;

    @Column(name = "priority", nullable = false, columnDefinition = "int unsigned")
    private Integer priority;

    @Column(name = "lead_time_days", nullable = false, columnDefinition = "int unsigned")
    private Integer leadTimeDays;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected StoreSupplySource() {
    }

    public StoreSupplySource(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getSourceFacilityRef() { return sourceFacilityRef; }
    public void setSourceFacilityRef(String sourceFacilityRef) { this.sourceFacilityRef = sourceFacilityRef; }
    public Integer getPriority() { return priority; }
    public void setPriority(Integer priority) { this.priority = priority; }
    public Integer getLeadTimeDays() { return leadTimeDays; }
    public void setLeadTimeDays(Integer leadTimeDays) { this.leadTimeDays = leadTimeDays; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<StoreSupplySource> {
        java.util.List<StoreSupplySource> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
