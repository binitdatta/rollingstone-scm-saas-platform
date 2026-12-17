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

/** A store in a cluster for a period; a store is in at most one cluster of each type on any day. */
@Component
public class ClusterMemberHandler extends DetailHandler<StoreClusterMember, Requests.ClusterMemberRequest> {

    private final StoreClusterMember.Repository repository;
    private final StoreRefs refs;

    public ClusterMemberHandler(Lookups lookups, StoreClusterMember.Repository repository, StoreRefs refs) {
        super(lookups);
        this.repository = repository;
        this.refs = refs;
    }

    @Override public MasterType type() { return MasterType.CLUSTER_MEMBER; }
    @Override public Class<Requests.ClusterMemberRequest> requestType() { return Requests.ClusterMemberRequest.class; }
    @Override public StoreClusterMember.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("clusterCode", "Cluster", MasterType.STORE_CLUSTER, null).fixed(),
                FieldSpec.ref("storeCode", "Store", MasterType.STORE, null).fixed(),
                FieldSpec.of("validFrom", "Valid from", "DATE", true, null),
                FieldSpec.of("validTo", "Valid to", "DATE", false, "Last day; empty = open"));
    }

    @Override
    public StoreClusterMember create(String tenantId, Requests.ClusterMemberRequest r) {
        StoreCluster cluster = refs.cluster(tenantId, r.clusterCode());
        RetailStore store = refs.store(tenantId, r.storeCode());
        StoreClusterMember m = new StoreClusterMember(tenantId);
        m.setClusterId(cluster.getId());
        m.setStoreId(store.getId());
        fill(m, r);
        return m;
    }

    @Override
    public void apply(StoreClusterMember m, Requests.ClusterMemberRequest r) {
        fill(m, r);
    }

    private void fill(StoreClusterMember m, Requests.ClusterMemberRequest r) {
        Rules.period(r.validFrom(), r.validTo());
        StoreCluster cluster = refs.clusterById(m.getClusterId());
        for (StoreClusterMember o : repository.findByTenantIdAndStoreId(m.getTenantId(), m.getStoreId())) {
            if (Objects.equals(o.getId(), m.getId())) {
                continue;
            }
            boolean clash = o.getValidFrom().equals(r.validFrom()) && o.getClusterId().equals(m.getClusterId())
                    || Rules.live(o) && Rules.overlaps(o.getValidFrom(), o.getValidTo(), r.validFrom(), r.validTo());
            if (!clash) {
                continue;
            }
            if (o.getClusterId().equals(m.getClusterId())) {
                throw new ApiException.Conflict("MEMBERSHIP_OVERLAP", "Store " + refs.storeCode(m.getStoreId()) + " is already in " + cluster.getCode()
                        + " from " + o.getValidFrom() + " (#" + o.getId() + ")");
            }
            StoreCluster other = refs.clusterById(o.getClusterId());
            if (other.getClusterType().equals(cluster.getClusterType())) {
                throw new ApiException.Conflict("CLUSTER_TYPE_TAKEN", "Store " + refs.storeCode(m.getStoreId()) + " is in " + cluster.getClusterType()
                        + " cluster " + other.getCode() + " then (#" + o.getId() + "); a store is in one cluster of each type at a time");
            }
        }
        m.setValidFrom(r.validFrom());
        m.setValidTo(r.validTo());
    }

    @Override
    protected void describe(StoreClusterMember m, Map<String, Object> v) {
        v.put("clusterCode", refs.clusterCode(m.getClusterId()));
        v.put("storeCode", refs.storeCode(m.getStoreId()));
        v.put("validFrom", m.getValidFrom());
        v.put("validTo", m.getValidTo());
    }

    @Override
    public List<GovernedEntity> parents(StoreClusterMember m) {
        return List.of(refs.clusterById(m.getClusterId()), refs.storeById(m.getStoreId()));
    }

    @Override
    public String summary(StoreClusterMember m) {
        return refs.storeCode(m.getStoreId()) + " in " + refs.clusterCode(m.getClusterId());
    }
}
