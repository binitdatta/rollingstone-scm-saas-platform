package com.rollingstone.scm.item.model;

import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A document about an item (safety data sheet, specification, certificate) kept in object storage, with its checksum. */
@Entity
@Table(name = "item_document")
public class ItemDocument extends GovernedEntity {

    @Column(name = "item_id", nullable = false)
    private Long itemId;

    @Column(name = "document_type", nullable = false)
    private String documentType;

    @Column(name = "object_key", nullable = false)
    private String objectKey;

    @Column(name = "sha256", nullable = false, columnDefinition = "binary(32)")
    private byte[] sha256;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "expires_on", columnDefinition = "date")
    private LocalDate expiresOn;

    protected ItemDocument() {
    }

    public ItemDocument(String tenantId) {
        super(tenantId);
    }

    public void update(Long itemId, String documentType, String objectKey, byte[] sha256, LocalDate expiresOn) {
        this.itemId = itemId;
        this.documentType = documentType;
        this.objectKey = objectKey;
        this.sha256 = sha256;
        this.expiresOn = expiresOn;
    }

    public Long getItemId() { return itemId; }
    public String getDocumentType() { return documentType; }
    public String getObjectKey() { return objectKey; }
    public byte[] getSha256() { return sha256; }
    public LocalDate getExpiresOn() { return expiresOn; }

    public interface Repository extends GovernedRepository<ItemDocument> {
        java.util.List<ItemDocument> findByTenantIdAndItemId(String tenantId, Long itemId);
        long countByTenantIdAndItemIdAndLifecycleStatus(String tenantId, Long itemId, GovernedEntity.Lifecycle status);
        java.util.List<ItemDocument> findByTenantIdAndLifecycleStatusAndExpiresOnLessThanEqualOrderByExpiresOn(String tenantId, GovernedEntity.Lifecycle status, java.time.LocalDate until);
    }
}
