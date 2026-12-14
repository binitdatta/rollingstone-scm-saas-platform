package com.rollingstone.scm.enterprise.catalog.handlers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.enterprise.catalog.CodedHandler;
import com.rollingstone.scm.enterprise.catalog.DetailHandler;
import com.rollingstone.scm.enterprise.catalog.FieldSpec;
import com.rollingstone.scm.enterprise.catalog.Lookups;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.Requests;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.*;
import com.rollingstone.scm.enterprise.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient;
import com.rollingstone.scm.enterprise.reference.ReferenceDataClient.Ref;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/**
 * A directed link between two facilities. SUPPLIES links may not form a loop (A supplies B supplies A): replenishment
 * would chase its own tail. A link has nothing to edit: deactivate it and create another.
 */
@Component
public class FacilityRelationshipHandler extends DetailHandler<FacilityRelationship, Requests.FacilityRelationshipRequest> {

    private final FacilityRelationship.Repository repository;
    private final Facility.Repository facilities;

    public FacilityRelationshipHandler(Lookups lookups, FacilityRelationship.Repository repository, Facility.Repository facilities) {
        super(lookups);
        this.repository = repository;
        this.facilities = facilities;
    }

    @Override public MasterType type() { return MasterType.FACILITY_RELATIONSHIP; }
    @Override public Class<Requests.FacilityRelationshipRequest> requestType() { return Requests.FacilityRelationshipRequest.class; }
    @Override public FacilityRelationship.Repository repository() { return repository; }
    @Override public boolean updatable() { return false; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("sourceFacilityCode", "From facility", MasterType.FACILITY, null).fixed(),
                FieldSpec.options("relationshipType", "Relationship", List.of("SUPPLIES", "RETURNS_TO", "BACKUP"),
                        "SUPPLIES: ships to. RETURNS_TO: sends returns to. BACKUP: the target takes over if the source is down").fixed(),
                FieldSpec.ref("targetFacilityCode", "To facility", MasterType.FACILITY, null).fixed());
    }

    @Override
    public FacilityRelationship create(String tenantId, Requests.FacilityRelationshipRequest r) {
        Facility source = lookups.require(facilities, tenantId, r.sourceFacilityCode(), MasterType.FACILITY, "sourceFacilityCode");
        Facility target = lookups.require(facilities, tenantId, r.targetFacilityCode(), MasterType.FACILITY, "targetFacilityCode");
        if (source.getId().equals(target.getId())) {
            throw new ApiException.BusinessRule("SAME_FACILITY", "A facility cannot have a relationship with itself");
        }
        if (repository.findByTenantIdAndSourceFacilityIdAndTargetFacilityIdAndRelationshipType(tenantId, source.getId(), target.getId(),
                r.relationshipType()).isPresent()) {
            throw new ApiException.Conflict("RELATIONSHIP_EXISTS", source.getCode() + " " + r.relationshipType() + " " + target.getCode() + " already exists");
        }
        if (r.relationshipType() == FacilityRelationship.Type.SUPPLIES) {
            Map<Long, Set<Long>> edges = new HashMap<>();
            for (FacilityRelationship x : repository.findByTenantIdAndRelationshipType(tenantId, FacilityRelationship.Type.SUPPLIES)) {
                if (x.getLifecycleStatus() == Lifecycle.ACTIVE || x.getLifecycleStatus() == Lifecycle.DRAFT) {
                    edges.computeIfAbsent(x.getSourceFacilityId(), k -> new HashSet<>()).add(x.getTargetFacilityId());
                }
            }
            if (reaches(edges, target.getId(), source.getId())) {
                throw new ApiException.BusinessRule("SUPPLY_CYCLE", target.getCode() + " already supplies " + source.getCode()
                        + " (directly or through other facilities); " + source.getCode() + " SUPPLIES " + target.getCode() + " would close a loop");
            }
        }
        FacilityRelationship rel = new FacilityRelationship(tenantId);
        rel.update(source.getId(), target.getId(), r.relationshipType());
        return rel;
    }

    /** Is {@code to} reachable from {@code from} along the edges? */
    public static boolean reaches(Map<Long, Set<Long>> edges, Long from, Long to) {
        Deque<Long> todo = new ArrayDeque<>(List.of(from));
        Set<Long> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            Long n = todo.pop();
            if (n.equals(to)) {
                return true;
            }
            if (seen.add(n)) {
                todo.addAll(edges.getOrDefault(n, Set.of()));
            }
        }
        return false;
    }

    @Override
    public void apply(FacilityRelationship rel, Requests.FacilityRelationshipRequest r) {
        throw new ApiException.BusinessRule("NOT_UPDATABLE", "A facility relationship has nothing to edit; deactivate it and create another");
    }

    @Override
    protected void describe(FacilityRelationship rel, Map<String, Object> v) {
        v.put("sourceFacilityCode", lookups.code(facilities, rel.getSourceFacilityId()));
        v.put("relationshipType", rel.getRelationshipType() == null ? null : rel.getRelationshipType().name());
        v.put("targetFacilityCode", lookups.code(facilities, rel.getTargetFacilityId()));
    }

    @Override
    public List<GovernedEntity> parents(FacilityRelationship rel) {
        return List.of(facilities.findById(rel.getSourceFacilityId()).orElseThrow(), facilities.findById(rel.getTargetFacilityId()).orElseThrow());
    }

    @Override
    public String summary(FacilityRelationship rel) {
        return lookups.code(facilities, rel.getSourceFacilityId()) + " " + rel.getRelationshipType() + " " + lookups.code(facilities, rel.getTargetFacilityId());
    }
}
