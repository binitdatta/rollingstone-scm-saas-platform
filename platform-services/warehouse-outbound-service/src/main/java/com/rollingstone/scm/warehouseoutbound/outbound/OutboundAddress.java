package com.rollingstone.scm.warehouseoutbound.outbound;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.model.GovernedRepository;

/**
 * Where an outbound order goes (role SHIP_TO), as order management sent it.
 */
@Entity
@Table(name = "outbound_address")
public class OutboundAddress extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "role_code", nullable = false, updatable = false, length = 64)
    private String roleCode;

    @Column(name = "recipient", nullable = false, updatable = false, length = 200)
    private String recipient;

    @Column(name = "line1", nullable = false, updatable = false, length = 200)
    private String line1;

    @Column(name = "line2", updatable = false, length = 200)
    private String line2;

    @Column(name = "city", nullable = false, updatable = false, length = 200)
    private String city;

    @Column(name = "subdivision", updatable = false, length = 64)
    private String subdivision;

    @Column(name = "postal_code", updatable = false, length = 64)
    private String postalCode;

    @Column(name = "country_code", nullable = false, updatable = false, columnDefinition = "char(2)")
    private String countryCode;

    protected OutboundAddress() {
    }

    public OutboundAddress(String tenantId, Long orderId, String roleCode, String recipient, String line1, String line2, String city, String subdivision, String postalCode, String countryCode) {
        super(tenantId);
        this.orderId = orderId;
        this.roleCode = roleCode;
        this.recipient = recipient;
        this.line1 = line1;
        this.line2 = line2;
        this.city = city;
        this.subdivision = subdivision;
        this.postalCode = postalCode;
        this.countryCode = countryCode;
    }

    public Long getOrderId() { return orderId; }
    public String getRoleCode() { return roleCode; }
    public String getRecipient() { return recipient; }
    public String getLine1() { return line1; }
    public String getLine2() { return line2; }
    public String getCity() { return city; }
    public String getSubdivision() { return subdivision; }
    public String getPostalCode() { return postalCode; }
    public String getCountryCode() { return countryCode; }

    public interface Repository extends GovernedRepository<OutboundAddress> {
        List<OutboundAddress> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
