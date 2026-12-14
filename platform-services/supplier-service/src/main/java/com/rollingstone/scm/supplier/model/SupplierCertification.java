package com.rollingstone.scm.supplier.model;

import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A certificate or insurance of a supplier (ISO 9001, liability insurance ...) with its validity and document. */
@Entity
@Table(name = "supplier_certification")
public class SupplierCertification extends GovernedEntity {

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "certificate_type", nullable = false)
    private String certificateType;

    @Column(name = "certificate_number", nullable = false)
    private String certificateNumber;

    @Column(name = "issuer", nullable = false)
    private String issuer;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "issued_on", nullable = false, columnDefinition = "date")
    private LocalDate issuedOn;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "expires_on", columnDefinition = "date")
    private LocalDate expiresOn;

    @Column(name = "document_ref", nullable = false)
    private String documentRef;

    protected SupplierCertification() {
    }

    public SupplierCertification(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, String certificateType, String certificateNumber, String issuer, LocalDate issuedOn, LocalDate expiresOn, String documentRef) {
        this.supplierId = supplierId;
        this.certificateType = certificateType;
        this.certificateNumber = certificateNumber;
        this.issuer = issuer;
        this.issuedOn = issuedOn;
        this.expiresOn = expiresOn;
        this.documentRef = documentRef;
    }

    public Long getSupplierId() { return supplierId; }
    public String getCertificateType() { return certificateType; }
    public String getCertificateNumber() { return certificateNumber; }
    public String getIssuer() { return issuer; }
    public LocalDate getIssuedOn() { return issuedOn; }
    public LocalDate getExpiresOn() { return expiresOn; }
    public String getDocumentRef() { return documentRef; }

    public interface Repository extends GovernedRepository<SupplierCertification> {
        java.util.Optional<SupplierCertification> findByTenantIdAndSupplierIdAndCertificateTypeAndCertificateNumber(String tenantId, Long supplierId, String type, String number);
        java.util.List<SupplierCertification> findByTenantIdAndLifecycleStatusAndExpiresOnLessThanEqualOrderByExpiresOn(String tenantId, GovernedEntity.Lifecycle status, java.time.LocalDate until);
        java.util.List<SupplierCertification> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
