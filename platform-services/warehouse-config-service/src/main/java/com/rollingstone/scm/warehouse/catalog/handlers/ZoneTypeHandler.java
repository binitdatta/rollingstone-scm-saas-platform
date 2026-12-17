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

/** Kinds of zone. Part of the platform template: every tenant starts with the same zone types and may add its own. */
@Component
public class ZoneTypeHandler extends CodedHandler<ZoneType, Requests.SimpleRequest> {

    private final ZoneType.Repository repository;
    private final Zone.Repository zones;

    public ZoneTypeHandler(Lookups lookups, ZoneType.Repository repository, Zone.Repository zones) {
        super(lookups);
        this.repository = repository;
        this.zones = zones;
    }

    @Override public MasterType type() { return MasterType.ZONE_TYPE; }
    @Override public Class<Requests.SimpleRequest> requestType() { return Requests.SimpleRequest.class; }
    @Override public ZoneType.Repository repository() { return repository; }
    @Override protected ZoneType newEntity(String tenantId, String code) { return new ZoneType(tenantId, code); }
    @Override protected List<FieldSpec> typeFields() { return List.of(); }
    @Override protected void applyFields(ZoneType e, Requests.SimpleRequest r) { }
    @Override protected void describe(ZoneType e, Map<String, Object> v) { }

    @Override
    public long activeDependents(ZoneType t) {
        return zones.countByTenantIdAndZoneTypeIdAndLifecycleStatus(t.getTenantId(), t.getId(), Lifecycle.ACTIVE);
    }
}
