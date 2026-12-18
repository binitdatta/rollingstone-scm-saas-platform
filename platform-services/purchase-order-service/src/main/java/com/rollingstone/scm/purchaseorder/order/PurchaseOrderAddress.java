package com.rollingstone.scm.purchaseorder.order;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * An address printed on the order: where the supplier ships from, where to invoice, where to deliver.
 */
@Entity
@Table(name = "purchase_order_address")
public class PurchaseOrderAddress extends GovernedEntity {

    public enum Role { SHIP_FROM, BILL_TO, SHIP_TO }

    @Column(name = "po_id", nullable = false, updatable = false)
    private Long poId;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "address_role", nullable = false, length = 64)
    private Role addressRole;

    @Column(name = "address_code", nullable = false, length = 64)
    private String addressCode;

    @Column(name = "party_name", nullable = false, length = 200)
    private String partyName;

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

    protected PurchaseOrderAddress() {
    }

    public PurchaseOrderAddress(String tenantId, Long poId) {
        super(tenantId);
        this.poId = poId;
    }

    public Long getPoId() { return poId; }
    public Role getAddressRole() { return addressRole; }
    public void setAddressRole(Role addressRole) { this.addressRole = addressRole; }
    public String getAddressCode() { return addressCode; }
    public void setAddressCode(String addressCode) { this.addressCode = addressCode; }
    public String getPartyName() { return partyName; }
    public void setPartyName(String partyName) { this.partyName = partyName; }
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

    public interface Repository extends GovernedRepository<PurchaseOrderAddress> {
        List<PurchaseOrderAddress> findByTenantIdAndPoIdOrderById(String tenantId, Long poId);
    }
}
