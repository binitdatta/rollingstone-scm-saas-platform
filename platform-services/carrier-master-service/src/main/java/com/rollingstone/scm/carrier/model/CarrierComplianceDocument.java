package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A permit or registration a carrier must hold (operating authority, hazmat permit, customs bond), by storage key. */
@Entity
@Table(name = "carrier_compliance_document")
public class CarrierComplianceDocument extends GovernedEntity {

    @Column(name = "carrier_id", nullable = false)
    private Long carrierId;

    @Column(name = "document_type", nullable = false)
    private String documentType;

    @Column(name = "document_number", nullable = false)
    private String documentNumber;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "issued_on", nullable = false, columnDefinition = "date")
    private LocalDate issuedOn;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "expires_on", columnDefinition = "date")
    private LocalDate expiresOn;

    @Column(name = "object_ref", nullable = false)
    private String objectRef;

    protected CarrierComplianceDocument() {
    }

    public CarrierComplianceDocument(String tenantId) {
        super(tenantId);
    }

    public Long getCarrierId() { return carrierId; }
    public void setCarrierId(Long carrierId) { this.carrierId = carrierId; }
    public String getDocumentType() { return documentType; }
    public void setDocumentType(String documentType) { this.documentType = documentType; }
    public String getDocumentNumber() { return documentNumber; }
    public void setDocumentNumber(String documentNumber) { this.documentNumber = documentNumber; }
    public LocalDate getIssuedOn() { return issuedOn; }
    public void setIssuedOn(LocalDate issuedOn) { this.issuedOn = issuedOn; }
    public LocalDate getExpiresOn() { return expiresOn; }
    public void setExpiresOn(LocalDate expiresOn) { this.expiresOn = expiresOn; }
    public String getObjectRef() { return objectRef; }
    public void setObjectRef(String objectRef) { this.objectRef = objectRef; }

    public interface Repository extends GovernedRepository<CarrierComplianceDocument> {
        java.util.List<CarrierComplianceDocument> findByTenantIdAndCarrierId(String tenantId, Long carrierId);
    }
}
