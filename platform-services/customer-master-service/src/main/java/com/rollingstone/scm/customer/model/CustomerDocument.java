package com.rollingstone.scm.customer.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalDate;

/** A document on file for a customer (tax exemption certificate, credit application, contract), by object-storage key and hash. */
@Entity
@Table(name = "customer_document")
public class CustomerDocument extends GovernedEntity {

    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    @Column(name = "document_type", nullable = false)
    private String documentType;

    @Column(name = "object_ref", nullable = false)
    private String objectRef;

    @Column(name = "content_sha256", nullable = false, columnDefinition = "binary(32)")
    private byte[] contentSha256;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "expires_on", columnDefinition = "date")
    private LocalDate expiresOn;

    protected CustomerDocument() {
    }

    public CustomerDocument(String tenantId) {
        super(tenantId);
    }

    public Long getCustomerId() { return customerId; }
    public void setCustomerId(Long customerId) { this.customerId = customerId; }
    public String getDocumentType() { return documentType; }
    public void setDocumentType(String documentType) { this.documentType = documentType; }
    public String getObjectRef() { return objectRef; }
    public void setObjectRef(String objectRef) { this.objectRef = objectRef; }
    public byte[] getContentSha256() { return contentSha256; }
    public void setContentSha256(byte[] contentSha256) { this.contentSha256 = contentSha256; }
    public LocalDate getExpiresOn() { return expiresOn; }
    public void setExpiresOn(LocalDate expiresOn) { this.expiresOn = expiresOn; }

    public interface Repository extends GovernedRepository<CustomerDocument> {
        java.util.List<CustomerDocument> findByTenantIdAndCustomerId(String tenantId, Long customerId);
    }
}
