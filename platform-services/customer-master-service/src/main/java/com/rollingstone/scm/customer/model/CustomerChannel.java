package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** How a sales channel (web shop, marketplace, EDI) identifies the customer, for a period. */
@Entity
@Table(name = "customer_channel")
public class CustomerChannel extends GovernedEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "channel_ref", nullable = false)
    private String channelRef;

    @Column(name = "channel_customer_code", nullable = false)
    private String channelCustomerCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CustomerChannel() {
    }

    public CustomerChannel(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getChannelRef() { return channelRef; }
    public void setChannelRef(String channelRef) { this.channelRef = channelRef; }
    public String getChannelCustomerCode() { return channelCustomerCode; }
    public void setChannelCustomerCode(String channelCustomerCode) { this.channelCustomerCode = channelCustomerCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CustomerChannel> {
        java.util.List<CustomerChannel> findByTenantIdAndChannelRefAndChannelCustomerCode(String tenantId, String channelRef, String channelCustomerCode);
        java.util.List<CustomerChannel> findByTenantIdAndCustomerId(String tenantId, Long customerId);
    }
}
