package com.rollingstone.scm.item.catalog.handlers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.item.catalog.CodedHandler;
import com.rollingstone.scm.item.catalog.DetailHandler;
import com.rollingstone.scm.item.catalog.FieldSpec;
import com.rollingstone.scm.item.catalog.Lookups;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.Requests;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.*;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.remote.OwnerServices.Ref;

/**
 * Dangerous-goods classification (UN model regulations): UN number, hazard class or division, packing group. Classes
 * 3, 4.x, 5.1, 6.1 and 8 need a packing group; classes 1, 2, 5.2, 6.2 and 7 never have one. UN number and class are
 * locked while ACTIVE: a different substance is a new profile.
 */
@Component
public class HazmatProfileHandler extends CodedHandler<HazmatProfile, Requests.HazmatProfileRequest> {

    private final HazmatProfile.Repository repository;
    private final Item.Repository items;

    public HazmatProfileHandler(Lookups lookups, HazmatProfile.Repository repository, Item.Repository items) {
        super(lookups);
        this.repository = repository;
        this.items = items;
    }

    @Override public MasterType type() { return MasterType.HAZMAT_PROFILE; }
    @Override public Class<Requests.HazmatProfileRequest> requestType() { return Requests.HazmatProfileRequest.class; }
    @Override public HazmatProfile.Repository repository() { return repository; }
    @Override protected HazmatProfile newEntity(String tenantId, String code) { return new HazmatProfile(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(
                FieldSpec.text("unNumber", "UN number", false, "4 digits, e.g. 1263 (paint)").locked(),
                FieldSpec.options("hazardClass", "Hazard class", Rules.HAZARD_CLASSES, "UN class or division").locked(),
                FieldSpec.options("packingGroup", "Packing group", List.of("I", "II", "III"), "Required for classes 3, 4, 5.1, 6.1 and 8").optional(),
                FieldSpec.text("safetyDocumentRef", "Safety data sheet reference", false, "Where the SDS of this substance is kept"));
    }

    @Override
    protected void applyFields(HazmatProfile p, Requests.HazmatProfileRequest r) {
        String hazardClass = Rules.oneOf(r.hazardClass(), Rules.HAZARD_CLASSES, "hazardClass");
        String group = r.packingGroup() == null || r.packingGroup().isBlank() ? null : r.packingGroup();
        Rules.packingGroup(hazardClass, group);
        p.update(blankToNull(r.unNumber()), hazardClass, group == null ? null : HazmatProfile.PackingGroup.valueOf(group), blankToNull(r.safetyDocumentRef()));
    }

    @Override
    protected void describe(HazmatProfile p, Map<String, Object> v) {
        v.put("unNumber", p.getUnNumber());
        v.put("hazardClass", p.getHazardClass());
        v.put("packingGroup", p.getPackingGroup() == null ? null : p.getPackingGroup().name());
        v.put("safetyDocumentRef", p.getSafetyDocumentRef());
    }

    @Override
    public long activeDependents(HazmatProfile p) {
        return items.countByTenantIdAndHazmatProfileIdAndLifecycleStatus(p.getTenantId(), p.getId(), Lifecycle.ACTIVE);
    }

    @Override
    public String summary(HazmatProfile p) {
        return p.getCode() + " - " + (p.getUnNumber() == null ? "" : "UN" + p.getUnNumber() + " ") + "class " + p.getHazardClass()
                + (p.getPackingGroup() == null ? "" : " PG " + p.getPackingGroup());
    }
}
