package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A department of a store (grocery, fresh, household) in its walking order. */
@Entity
@Table(name = "store_department")
public class StoreDepartment extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "code", nullable = false)
    private String code;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "sequence_no", nullable = false, columnDefinition = "int unsigned")
    private Integer sequenceNo;

    protected StoreDepartment() {
    }

    public StoreDepartment(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Integer getSequenceNo() { return sequenceNo; }
    public void setSequenceNo(Integer sequenceNo) { this.sequenceNo = sequenceNo; }

    public interface Repository extends GovernedRepository<StoreDepartment> {
        java.util.List<StoreDepartment> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.Optional<StoreDepartment> findByTenantIdAndStoreIdAndCode(String tenantId, Long storeId, String code);
    }
}
