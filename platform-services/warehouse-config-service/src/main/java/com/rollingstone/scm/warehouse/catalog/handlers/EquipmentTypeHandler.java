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

/** Kinds of material handling equipment. Part of the platform template. */
@Component
public class EquipmentTypeHandler extends CodedHandler<EquipmentType, Requests.SimpleRequest> {

    private final EquipmentType.Repository repository;
    private final Equipment.Repository equipment;

    public EquipmentTypeHandler(Lookups lookups, EquipmentType.Repository repository, Equipment.Repository equipment) {
        super(lookups);
        this.repository = repository;
        this.equipment = equipment;
    }

    @Override public MasterType type() { return MasterType.EQUIPMENT_TYPE; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public EquipmentType.Repository repository() { return repository; }
    @Override protected EquipmentType newEntity(String tenantId, String code) { return new EquipmentType(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(EquipmentType e, Requests.SimpleRequest r) { }
    @Override protected void describe(EquipmentType e, Map<String, Object> v) { }

    @Override
    public long activeDependents(EquipmentType t) {
        return equipment.countByTenantIdAndEquipmentTypeIdAndLifecycleStatus(t.getTenantId(), t.getId(), Lifecycle.ACTIVE);
    }
}
