package com.rollingstone.scm.supplier.model;

import java.time.LocalDate;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/** A commercial agreement with a supplier: number and revision, the buying legal entity, currency and validity. */
@Entity
@Table(name = "supplier_contract")
public class SupplierContract extends GovernedEntity {

    public enum ContractStatus { DRAFT, APPROVED, TERMINATED }

    @Column(name = "supplier_id", nullable = false)
    private Long supplierId;

    @Column(name = "contract_number", nullable = false)
    private String contractNumber;

    @Column(name = "revision", nullable = false, columnDefinition = "int unsigned")
    private Integer revision;

    @Column(name = "legal_entity_ref", nullable = false)
    private String legalEntityRef;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_from", nullable = false, columnDefinition = "date")
    private LocalDate validFrom;

    @Convert(converter = CalendarDateConverter.class)
    @Column(name = "valid_to", columnDefinition = "date")
    private LocalDate validTo;

    @Column(name = "document_ref")
    private String documentRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "contract_status", nullable = false)
    private ContractStatus contractStatus;

    protected SupplierContract() {
    }

    public SupplierContract(String tenantId) {
        super(tenantId);
    }

    public void update(Long supplierId, String contractNumber, Integer revision, String legalEntityRef, String currencyCode, LocalDate validFrom, LocalDate validTo, String documentRef) {
        this.supplierId = supplierId;
        this.contractNumber = contractNumber;
        this.revision = revision;
        this.legalEntityRef = legalEntityRef;
        this.currencyCode = currencyCode;
        this.validFrom = validFrom;
        this.validTo = validTo;
        this.documentRef = documentRef;
    }

    public void contractStatus(ContractStatus status) {
        this.contractStatus = status;
    }

    public Long getSupplierId() { return supplierId; }
    public String getContractNumber() { return contractNumber; }
    public Integer getRevision() { return revision; }
    public String getLegalEntityRef() { return legalEntityRef; }
    public String getCurrencyCode() { return currencyCode; }
    public LocalDate getValidFrom() { return validFrom; }
    public LocalDate getValidTo() { return validTo; }
    public String getDocumentRef() { return documentRef; }
    public ContractStatus getContractStatus() { return contractStatus; }

    public interface Repository extends GovernedRepository<SupplierContract> {
        java.util.List<SupplierContract> findByTenantIdAndSupplierIdAndContractNumber(String tenantId, Long supplierId, String contractNumber);
        java.util.List<SupplierContract> findByTenantIdAndSupplierId(String tenantId, Long supplierId);
        long countByTenantIdAndSupplierIdAndLifecycleStatus(String tenantId, Long supplierId, GovernedEntity.Lifecycle status);
        long countByTenantIdAndSupplierIdAndLifecycleStatusIn(String tenantId, Long supplierId, java.util.Collection<GovernedEntity.Lifecycle> statuses);
    }
}
