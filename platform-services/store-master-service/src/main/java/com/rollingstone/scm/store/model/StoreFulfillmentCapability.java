package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalTime;

/** An order service a store offers (pick-up, returns, ship-from-store, curbside, same day), its daily limit and cut-off. */
@Entity
@Table(name = "store_fulfillment_capability")
public class StoreFulfillmentCapability extends GovernedEntity {

    public enum Capability { BOPIS, BORIS, SHIP_FROM_STORE, CURBSIDE, SAME_DAY }

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "capability", nullable = false)
    private Capability capability;

    @Column(name = "enabled", nullable = false, columnDefinition = "tinyint unsigned")
    private Boolean enabled;

    @Column(name = "daily_order_limit", columnDefinition = "int unsigned")
    private Integer dailyOrderLimit;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "cutoff_local", columnDefinition = "time")
    private LocalTime cutoffLocal;

    protected StoreFulfillmentCapability() {
    }

    public StoreFulfillmentCapability(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public Capability getCapability() { return capability; }
    public void setCapability(Capability capability) { this.capability = capability; }
    public Boolean isEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }
    public Integer getDailyOrderLimit() { return dailyOrderLimit; }
    public void setDailyOrderLimit(Integer dailyOrderLimit) { this.dailyOrderLimit = dailyOrderLimit; }
    public LocalTime getCutoffLocal() { return cutoffLocal; }
    public void setCutoffLocal(LocalTime cutoffLocal) { this.cutoffLocal = cutoffLocal; }

    public interface Repository extends GovernedRepository<StoreFulfillmentCapability> {
        java.util.List<StoreFulfillmentCapability> findByTenantIdAndStoreId(String tenantId, Long storeId);
    }
}
