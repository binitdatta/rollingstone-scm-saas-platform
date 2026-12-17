package com.rollingstone.scm.carrier.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A transport company the tenant ships with, addressed by its code. Qualified (APPROVED) only while insured and authorized. */
@Entity
@Table(name = "carrier")
public class Carrier extends GovernedEntity {

    public enum CarrierType { PARCEL, LTL, FTL, OCEAN, AIR, RAIL, MULTIMODAL, COURIER }

    public enum QualificationStatus { PENDING, APPROVED, SUSPENDED, REJECTED }

    @Column(name = "carrier_code", nullable = false, updatable = false)
    private String carrierCode;

    @Column(name = "legal_name", nullable = false)
    private String legalName;

    @Column(name = "scac")
    private String scac;

    @Enumerated(EnumType.STRING)
    @Column(name = "carrier_type", nullable = false)
    private CarrierType carrierType;

    @Column(name = "registration_country", nullable = false, columnDefinition = "char(2)")
    private String registrationCountry;

    @Enumerated(EnumType.STRING)
    @Column(name = "qualification_status", nullable = false)
    private QualificationStatus qualificationStatus;

    protected Carrier() {
    }

    public Carrier(String tenantId, String code) {
        super(tenantId);
        this.carrierCode = code;
    }

    public String getCarrierCode() { return carrierCode; }
    public String getLegalName() { return legalName; }
    public void setLegalName(String legalName) { this.legalName = legalName; }
    public String getScac() { return scac; }
    public void setScac(String scac) { this.scac = scac; }
    public CarrierType getCarrierType() { return carrierType; }
    public void setCarrierType(CarrierType carrierType) { this.carrierType = carrierType; }
    public String getRegistrationCountry() { return registrationCountry; }
    public void setRegistrationCountry(String registrationCountry) { this.registrationCountry = registrationCountry; }
    public QualificationStatus getQualificationStatus() { return qualificationStatus; }
    public void setQualificationStatus(QualificationStatus qualificationStatus) { this.qualificationStatus = qualificationStatus; }

    public interface Repository extends GovernedRepository<Carrier> {
        java.util.Optional<Carrier> findByTenantIdAndCarrierCode(String tenantId, String carrierCode);
        boolean existsByTenantIdAndCarrierCode(String tenantId, String carrierCode);
        java.util.Optional<Carrier> findByTenantIdAndScac(String tenantId, String scac);
        java.util.List<Carrier> findByTenantIdOrderByCarrierCode(String tenantId);
        @org.springframework.data.jpa.repository.Query("select e from Carrier e where e.tenantId = :tenantId"
                + " and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.carrierCode) like :q or lower(e.legalName) like :q)")
        org.springframework.data.domain.Page<Carrier> search(@org.springframework.data.repository.query.Param("tenantId") String tenantId,
                @org.springframework.data.repository.query.Param("status") GovernedEntity.Lifecycle status,
                @org.springframework.data.repository.query.Param("q") String q, org.springframework.data.domain.Pageable pageable);
    }
}
