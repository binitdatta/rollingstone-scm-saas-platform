package com.rollingstone.scm.warehouse.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouse.catalog.CodedHandler;
import com.rollingstone.scm.warehouse.catalog.DetailHandler;
import com.rollingstone.scm.warehouse.catalog.FieldSpec;
import com.rollingstone.scm.warehouse.catalog.Lookups;
import com.rollingstone.scm.warehouse.catalog.MasterType;
import com.rollingstone.scm.warehouse.catalog.Requests;
import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.model.*;
import com.rollingstone.scm.warehouse.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.warehouse.remote.OwnerServices;
import com.rollingstone.scm.warehouse.remote.OwnerServices.Ref;

/**
 * A revision of a label layout. Revisions of one code are numbered 1, 2, 3 ... (REVISION_NOT_NEXT). The layout of an
 * ACTIVE revision never changes (format and file are locked): printers and compliance audits rely on it, so a new
 * layout is a new revision. Approving (or reactivating) a revision retires the code's other ACTIVE revision, recorded
 * as "Superseded": exactly one revision prints at a time.
 */
@Component
public class LabelTemplateHandler extends DetailHandler<LabelTemplate, Requests.LabelTemplateRequest> {

    private final LabelTemplate.Repository repository;
    private final WarehouseRefs refs;
    private final com.rollingstone.scm.warehouse.change.ChangeRecorder recorder;

    public LabelTemplateHandler(Lookups lookups, LabelTemplate.Repository repository, WarehouseRefs refs,
                                com.rollingstone.scm.warehouse.change.ChangeRecorder recorder) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
        this.recorder = recorder;
    }

    @Override public MasterType type() { return MasterType.LABEL_TEMPLATE; }
    @Override public Class<Requests.LabelTemplateRequest> requestType() { return Requests.LabelTemplateRequest.class; }
    @Override public LabelTemplate.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("warehouseCode", "Warehouse", MasterType.WAREHOUSE, null).fixed(),
                FieldSpec.text("code", "Code", true, "e.g. CARTON-STD").fixed(),
                FieldSpec.number("revision", "Revision", true, "1 for a new code, then the next number").fixed(),
                FieldSpec.options("labelType", "Label type", Rules.LABEL_TYPES, null).locked(),
                FieldSpec.options("templateFormat", "Format", List.of("ZPL", "PDF", "OTHER"), null).locked(),
                FieldSpec.text("templateObjectKey", "Layout file", true, "Object-store key, e.g. labels/acme/carton-std-r1.zpl").locked());
    }

    @Override
    public LabelTemplate create(String tenantId, Requests.LabelTemplateRequest r) {
        Warehouse w = refs.warehouse(tenantId, r.warehouseCode());
        List<LabelTemplate> revisions = repository.findByTenantIdAndWarehouseIdAndCodeOrderByRevision(tenantId, w.getId(), r.code());
        int next = revisions.isEmpty() ? 1 : revisions.get(revisions.size() - 1).getRevision() + 1;
        if (r.revision() != next) {
            throw new ApiException.BusinessRule("REVISION_NOT_NEXT", "The next revision of label " + r.code() + " in " + w.getCode() + " is " + next
                    + " (got " + r.revision() + ")");
        }
        LabelTemplate t = new LabelTemplate(tenantId, w.getId(), r.code(), next);
        fill(t, r);
        return t;
    }

    @Override
    public void apply(LabelTemplate t, Requests.LabelTemplateRequest r) {
        WarehouseRefs.unchanged(refs.warehouseCode(t.getWarehouseId()), WarehouseRefs.norm(r.warehouseCode()), "warehouseCode", "label template");
        WarehouseRefs.unchanged(t.getCode(), r.code(), "code", "label template");
        WarehouseRefs.unchanged(t.getRevision(), r.revision(), "revision", "label template");
        fill(t, r);
    }

    private void fill(LabelTemplate t, Requests.LabelTemplateRequest r) {
        LabelTemplate.Format format = Rules.oneOf(r.templateFormat(), LabelTemplate.Format.class, "templateFormat");
        String key = r.templateObjectKey().trim();
        Rules.objectKey(key, format);
        t.update(Rules.oneOf(r.labelType(), Rules.LABEL_TYPES, "labelType"), format, key);
    }

    @Override
    public void onActivated(LabelTemplate t, String who, Instant now, String comment, boolean reactivation) {
        for (LabelTemplate other : repository.findByTenantIdAndWarehouseIdAndCodeOrderByRevision(t.getTenantId(), t.getWarehouseId(), t.getCode())) {
            if (other.getId().equals(t.getId()) || !other.isActive()) {
                continue;
            }
            other.changeStatus(Lifecycle.INACTIVE, now);
            other.touch(who, now);
            repository.saveAndFlush(other);
            Map<String, Object> change = new java.util.LinkedHashMap<>();
            change.put("status", Map.of("from", "ACTIVE", "to", "INACTIVE"));
            recorder.record(MasterType.LABEL_TEMPLATE, other, key(other), com.rollingstone.scm.warehouse.change.BusinessAudit.Operation.DEACTIVATE,
                    "Superseded", change, "Superseded by revision " + t.getRevision(), view(other));
        }
    }

    @Override
    protected void describe(LabelTemplate t, Map<String, Object> v) {
        v.put("warehouseCode", refs.warehouseCode(t.getWarehouseId()));
        v.put("code", t.getCode());
        v.put("revision", t.getRevision());
        v.put("labelType", t.getLabelType());
        v.put("templateFormat", t.getTemplateFormat().name());
        v.put("templateObjectKey", t.getTemplateObjectKey());
    }

    @Override
    public List<GovernedEntity> parents(LabelTemplate t) {
        return List.of(refs.warehouseById(t.getWarehouseId()));
    }

    @Override
    public String summary(LabelTemplate t) {
        return refs.warehouseCode(t.getWarehouseId()) + " label " + t.getCode() + " r" + t.getRevision() + " (" + t.getLabelType() + ")";
    }
}
