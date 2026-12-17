package com.rollingstone.scm.store.catalog.handlers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.store.catalog.CodedHandler;
import com.rollingstone.scm.store.catalog.DetailHandler;
import com.rollingstone.scm.store.catalog.FieldSpec;
import com.rollingstone.scm.store.catalog.Lookups;
import com.rollingstone.scm.store.catalog.MasterType;
import com.rollingstone.scm.store.catalog.Requests;
import com.rollingstone.scm.store.catalog.TypeHandler;
import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.*;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.store.remote.OwnerServices;
import com.rollingstone.scm.store.remote.OwnerServices.Ref;

/**
 * A group of stores planned alike. Its type (region, price zone, planogram ...) never changes: a store may be in only
 * one cluster of each type at a time, and its memberships were checked against it.
 */
@Component
public class StoreClusterHandler extends CodedHandler<StoreCluster, Requests.ClusterRequest> {

    private final StoreCluster.Repository repository;
    private final StoreClusterMember.Repository members;

    public StoreClusterHandler(Lookups lookups, StoreCluster.Repository repository, StoreClusterMember.Repository members) {
        super(lookups);
        this.repository = repository;
        this.members = members;
    }

    @Override public MasterType type() { return MasterType.STORE_CLUSTER; }
    @Override public Class<Requests.ClusterRequest> requestType() { return Requests.ClusterRequest.class; }
    @Override public StoreCluster.Repository repository() { return repository; }
    @Override protected StoreCluster newEntity(String tenantId, String code) { return new StoreCluster(tenantId, code); }

    @Override
    protected List<FieldSpec> typeFields() {
        return List.of(FieldSpec.options("clusterType", "Cluster type", Rules.CLUSTER_TYPES,
                "A store is in at most one cluster of each type at a time").fixed());
    }

    @Override
    protected void applyFields(StoreCluster c, Requests.ClusterRequest r) {
        String type = Rules.oneOf(r.clusterType(), Rules.CLUSTER_TYPES, "clusterType");
        if (c.getClusterType() != null && !c.getClusterType().equals(type)) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "These fields can never change: [clusterType]. Its members were"
                    + " checked against it; create another cluster instead");
        }
        c.setClusterType(type);
    }

    @Override
    protected void describe(StoreCluster c, Map<String, Object> v) {
        v.put("clusterType", c.getClusterType());
    }

    @Override
    public long activeDependents(StoreCluster c) {
        return members.findByTenantIdAndClusterId(c.getTenantId(), c.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
