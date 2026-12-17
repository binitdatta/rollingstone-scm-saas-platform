package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalTime;

/** When a ship-to of an account accepts deliveries: weekday (1 = Monday) and local wall-clock times. */
@Entity
@Table(name = "customer_delivery_window")
public class CustomerDeliveryWindow extends GovernedEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "address_id", nullable = false)
    private Long addressId;

    @Column(name = "weekday", nullable = false, columnDefinition = "int unsigned")
    private Integer weekday;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "start_local", nullable = false, columnDefinition = "time")
    private LocalTime startLocal;

    @Convert(converter = WallClockTimeConverter.class)
    @Column(name = "end_local", nullable = false, columnDefinition = "time")
    private LocalTime endLocal;

    @Column(name = "time_zone", nullable = false)
    private String timeZone;

    protected CustomerDeliveryWindow() {
    }

    public CustomerDeliveryWindow(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Long getAddressId() { return addressId; }
    public void setAddressId(Long addressId) { this.addressId = addressId; }
    public Integer getWeekday() { return weekday; }
    public void setWeekday(Integer weekday) { this.weekday = weekday; }
    public LocalTime getStartLocal() { return startLocal; }
    public void setStartLocal(LocalTime startLocal) { this.startLocal = startLocal; }
    public LocalTime getEndLocal() { return endLocal; }
    public void setEndLocal(LocalTime endLocal) { this.endLocal = endLocal; }
    public String getTimeZone() { return timeZone; }
    public void setTimeZone(String timeZone) { this.timeZone = timeZone; }

    public interface Repository extends GovernedRepository<CustomerDeliveryWindow> {
        java.util.List<CustomerDeliveryWindow> findByTenantIdAndAccountId(String tenantId, Long accountId);
        java.util.List<CustomerDeliveryWindow> findByTenantIdAndAccountIdAndAddressId(String tenantId, Long accountId, Long addressId);
    }
}
