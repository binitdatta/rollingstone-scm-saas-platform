package com.rollingstone.scm.warehouse.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * A revision of a label layout (carton, pallet, shipping, compliance ...). The layout file lives in object storage
 * (templateObjectKey); revisions of one code are numbered 1, 2, 3 and only one is ACTIVE at a time.
 */
@Entity
@Table(name = "label_template")
public class LabelTemplate extends GovernedEntity {

    public enum Format { ZPL, PDF, OTHER }

    @Column(name = "warehouse_id", nullable = false, updatable = false)
    private Long warehouseId;

    @Column(name = "code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "label_type", nullable = false, length = 64)
    private String labelType;

    @Enumerated(EnumType.STRING)
    @Column(name = "template_format", nullable = false)
    private Format templateFormat;

    @Column(name = "template_object_key", nullable = false, length = 512)
    private String templateObjectKey;

    @Column(name = "revision", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer revision;

    protected LabelTemplate() {
    }

    public LabelTemplate(String tenantId, Long warehouseId, String code, Integer revision) {
        super(tenantId);
        this.warehouseId = warehouseId;
        this.code = code;
        this.revision = revision;
    }

    public void update(String labelType, Format templateFormat, String templateObjectKey) {
        this.labelType = labelType;
        this.templateFormat = templateFormat;
        this.templateObjectKey = templateObjectKey;
    }

    public Long getWarehouseId() { return warehouseId; }
    public String getCode() { return code; }
    public String getLabelType() { return labelType; }
    public Format getTemplateFormat() { return templateFormat; }
    public String getTemplateObjectKey() { return templateObjectKey; }
    public Integer getRevision() { return revision; }

    public interface Repository extends GovernedRepository<LabelTemplate> {
        java.util.List<LabelTemplate> findByTenantIdAndWarehouseIdAndCodeOrderByRevision(String tenantId, Long warehouseId, String code);
        java.util.List<LabelTemplate> findByTenantIdAndWarehouseIdOrderByCodeAscRevisionAsc(String tenantId, Long warehouseId);
        long countByTenantIdAndWarehouseIdAndLifecycleStatus(String tenantId, Long warehouseId, GovernedEntity.Lifecycle status);
    }
}
