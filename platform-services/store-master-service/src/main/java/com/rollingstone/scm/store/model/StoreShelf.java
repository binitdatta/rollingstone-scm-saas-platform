package com.rollingstone.scm.store.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A shelf (gondola, bay, cooler door) in an area of a store and how many units it holds. */
@Entity
@Table(name = "store_shelf")
public class StoreShelf extends GovernedEntity {

    @Column(name = "store_id", nullable = false)
    private Long storeId;

    @Column(name = "area_id", nullable = false)
    private Long areaId;

    @Column(name = "department_id")
    private Long departmentId;

    @Column(name = "shelf_code", nullable = false)
    private String shelfCode;

    @Column(name = "capacity_each", nullable = false, columnDefinition = "int unsigned")
    private Integer capacityEach;

    protected StoreShelf() {
    }

    public StoreShelf(String tenantId) {
        super(tenantId);
    }

    public Long getStoreId() { return storeId; }
    public void setStoreId(Long storeId) { this.storeId = storeId; }
    public Long getAreaId() { return areaId; }
    public void setAreaId(Long areaId) { this.areaId = areaId; }
    public Long getDepartmentId() { return departmentId; }
    public void setDepartmentId(Long departmentId) { this.departmentId = departmentId; }
    public String getShelfCode() { return shelfCode; }
    public void setShelfCode(String shelfCode) { this.shelfCode = shelfCode; }
    public Integer getCapacityEach() { return capacityEach; }
    public void setCapacityEach(Integer capacityEach) { this.capacityEach = capacityEach; }

    public interface Repository extends GovernedRepository<StoreShelf> {
        java.util.List<StoreShelf> findByTenantIdAndStoreId(String tenantId, Long storeId);
        java.util.List<StoreShelf> findByTenantIdAndAreaId(String tenantId, Long areaId);
        java.util.List<StoreShelf> findByTenantIdAndDepartmentId(String tenantId, Long departmentId);
        java.util.Optional<StoreShelf> findByTenantIdAndStoreIdAndShelfCode(String tenantId, Long storeId, String shelfCode);
    }
}
