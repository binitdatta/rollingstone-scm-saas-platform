package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;

/** What a store can take in one delivery: pallets, cases, trailer length, dock or liftgate, appointment. One per store. */
@Entity
@Table(name = "store_receiving_profile")
public class StoreReceivingProfile extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "max_pallets_per_delivery", nullable = false, columnDefinition = "int unsigned")
    private Integer maxPalletsPerDelivery;

    @Column(name = "max_cases_per_delivery", nullable = false, columnDefinition = "int unsigned")
    private Integer maxCasesPerDelivery;

    @Column(name = "max_trailer_length_ft", precision = 20, scale = 6)
    private BigDecimal maxTrailerLengthFt;

    @Column(name = "dock_available", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean dockAvailable;

    @Column(name = "liftgate_required", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean liftgateRequired;

    @Column(name = "appointment_required", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean appointmentRequired;

    protected StoreReceivingProfile() {
    }

    public StoreReceivingProfile(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public Integer getMaxPalletsPerDelivery() { return maxPalletsPerDelivery; }
    public void setMaxPalletsPerDelivery(Integer maxPalletsPerDelivery) { this.maxPalletsPerDelivery = maxPalletsPerDelivery; }
    public Integer getMaxCasesPerDelivery() { return maxCasesPerDelivery; }
    public void setMaxCasesPerDelivery(Integer maxCasesPerDelivery) { this.maxCasesPerDelivery = maxCasesPerDelivery; }
    public BigDecimal getMaxTrailerLengthFt() { return maxTrailerLengthFt; }
    public void setMaxTrailerLengthFt(BigDecimal maxTrailerLengthFt) { this.maxTrailerLengthFt = maxTrailerLengthFt; }
    public Boolean isDockAvailable() { return dockAvailable; }
    public void setDockAvailable(Boolean dockAvailable) { this.dockAvailable = dockAvailable; }
    public Boolean isLiftgateRequired() { return liftgateRequired; }
    public void setLiftgateRequired(Boolean liftgateRequired) { this.liftgateRequired = liftgateRequired; }
    public Boolean isAppointmentRequired() { return appointmentRequired; }
    public void setAppointmentRequired(Boolean appointmentRequired) { this.appointmentRequired = appointmentRequired; }

    public interface Repository extends GovernedRepository<StoreReceivingProfile> {
        java.util.Optional<StoreReceivingProfile> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
