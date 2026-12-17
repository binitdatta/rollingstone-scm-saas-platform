package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A link between two customers for a period: corporate parent, bill-to parent, franchise, buying group. */
@Entity
@Table(name = "customer_relationship")
public class CustomerRelationship extends GovernedEntity {

    @Column(name = "parent_customer_id", nullable = false)
    private Long parentCustomerId;

    @Column(name = "child_customer_id", nullable = false)
    private Long childCustomerId;

    @Column(name = "relationship_type", nullable = false)
    private String relationshipType;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    protected CustomerRelationship() {
    }

    public CustomerRelationship(String tenantId) {
        super(tenantId);
    }

    public Long getParentCustomerId() { return parentCustomerId; }
    public void setParentCustomerId(Long parentCustomerId) { this.parentCustomerId = parentCustomerId; }
    public Long getChildCustomerId() { return childCustomerId; }
    public void setChildCustomerId(Long childCustomerId) { this.childCustomerId = childCustomerId; }
    public String getRelationshipType() { return relationshipType; }
    public void setRelationshipType(String relationshipType) { this.relationshipType = relationshipType; }
    public LocalDate getValidFrom() { return validFrom; }
    public void setValidFrom(LocalDate validFrom) { this.validFrom = validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public void setValidTo(LocalDate validTo) { this.validTo = validTo; }

    public interface Repository extends GovernedRepository<CustomerRelationship> {
        java.util.List<CustomerRelationship> findByTenantIdAndParentCustomerId(String tenantId, Long parentCustomerId);
        java.util.List<CustomerRelationship> findByTenantIdAndChildCustomerId(String tenantId, Long childCustomerId);
        java.util.List<CustomerRelationship> findByTenantIdAndRelationshipType(String tenantId, String relationshipType);
    }
}
