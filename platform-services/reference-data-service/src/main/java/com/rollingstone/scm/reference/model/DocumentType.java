package com.rollingstone.scm.reference.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A kind of business document (bill of lading, packing list ...) and how long it must be kept. */
@Entity
@Table(name = "document_type")
public class DocumentType extends CodedEntity {

    @Column(name = "retention_days", columnDefinition = "int unsigned")
    private Integer retentionDays;

    protected DocumentType() {
    }

    public DocumentType(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(Integer retentionDays) {
        this.retentionDays = retentionDays;
    }

    public Integer getRetentionDays() { return retentionDays; }

    public interface Repository extends CodedRepository<DocumentType> {
    }
}
