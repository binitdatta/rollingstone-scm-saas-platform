package com.rollingstone.scm.ordermanagement.order;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The ship-to or bill-to address of an order (one per role), as the customer gave it.
 */
@Entity
@Table(name = "order_address")
public class OrderAddress extends GovernedEntity {

    @Column(name = "order_id", nullable = false, updatable = false)
    private Long orderId;

    @Column(name = "address_role", nullable = false, updatable = false, length = 64)
    private String addressRole;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "line1", nullable = false, length = 200)
    private String line1;

    @Column(name = "line2", length = 200)
    private String line2;

    @Column(name = "city", nullable = false, length = 200)
    private String city;

    @Column(name = "subdivision", length = 64)
    private String subdivision;

    @Column(name = "postal_code", length = 64)
    private String postalCode;

    @Column(name = "country_code", nullable = false, columnDefinition = "char(2)")
    private String countryCode;

    protected OrderAddress() {
    }

    public OrderAddress(String tenantId, Long orderId, String addressRole) {
        super(tenantId);
        this.orderId = orderId;
        this.addressRole = addressRole;
    }

    public Long getOrderId() { return orderId; }
    public String getAddressRole() { return addressRole; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getLine1() { return line1; }
    public void setLine1(String line1) { this.line1 = line1; }
    public String getLine2() { return line2; }
    public void setLine2(String line2) { this.line2 = line2; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getSubdivision() { return subdivision; }
    public void setSubdivision(String subdivision) { this.subdivision = subdivision; }
    public String getPostalCode() { return postalCode; }
    public void setPostalCode(String postalCode) { this.postalCode = postalCode; }
    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }

    public interface Repository extends GovernedRepository<OrderAddress> {
        List<OrderAddress> findByTenantIdAndOrderIdOrderById(String tenantId, Long orderId);
    }
}
