package com.rollingstone.scm.item.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** Dangerous-goods data: UN number, hazard class, packing group, safety data sheet. */
@Entity
@Table(name = "hazmat_profile")
public class HazmatProfile extends CodedEntity {

    public enum PackingGroup { I, II, III }

    @Column(name = "un_number", columnDefinition = "char(4)")
    private String unNumber;

    @Column(name = "hazard_class", nullable = false)
    private String hazardClass;

    @Enumerated(EnumType.STRING)
    @Column(name = "packing_group")
    private PackingGroup packingGroup;

    @Column(name = "safety_document_ref")
    private String safetyDocumentRef;

    protected HazmatProfile() {
    }

    public HazmatProfile(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(String unNumber, String hazardClass, PackingGroup packingGroup, String safetyDocumentRef) {
        this.unNumber = unNumber;
        this.hazardClass = hazardClass;
        this.packingGroup = packingGroup;
        this.safetyDocumentRef = safetyDocumentRef;
    }

    public String getUnNumber() { return unNumber; }
    public String getHazardClass() { return hazardClass; }
    public PackingGroup getPackingGroup() { return packingGroup; }
    public String getSafetyDocumentRef() { return safetyDocumentRef; }

    public interface Repository extends CodedRepository<HazmatProfile> {
    }
}
