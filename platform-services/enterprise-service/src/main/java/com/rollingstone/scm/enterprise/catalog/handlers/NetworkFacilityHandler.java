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

/** Membership of a facility in a distribution network; the facility must belong to the network's enterprise. */
@Component
public class NetworkFacilityHandler extends DetailHandler<NetworkFacility, Requests.NetworkFacilityRequest> {

    public static final List<String> ROLES = List.of("HUB", "REGIONAL_DC", "CROSS_DOCK", "STORE", "PLANT", "RETURNS_CENTER", "SUPPLIER_NODE");

    private final NetworkFacility.Repository repository;
    private final DistributionNetwork.Repository networks;
    private final Facility.Repository facilities;
    private final Organization.Repository organizations;

    public NetworkFacilityHandler(Lookups lookups, NetworkFacility.Repository repository, DistributionNetwork.Repository networks,
                                  Facility.Repository facilities, Organization.Repository organizations) {
        super(lookups);
        this.repository = repository;
        this.networks = networks;
        this.facilities = facilities;
        this.organizations = organizations;
    }

    @Override public MasterType type() { return MasterType.NETWORK_FACILITY; }
    @Override public Class<Requests.NetworkFacilityRequest> requestType() { return Requests.NetworkFacilityRequest.class; }
    @Override public NetworkFacility.Repository repository() { return repository; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("networkCode", "Network", MasterType.DISTRIBUTION_NETWORK, null).fixed(),
                FieldSpec.ref("facilityCode", "Facility", MasterType.FACILITY, null).fixed(),
                FieldSpec.options("networkRole", "Role in the network", ROLES, null));
    }

    @Override
    public NetworkFacility create(String tenantId, Requests.NetworkFacilityRequest r) {
        DistributionNetwork n = lookups.require(networks, tenantId, r.networkCode(), MasterType.DISTRIBUTION_NETWORK, "networkCode");
        Facility f = lookups.require(facilities, tenantId, r.facilityCode(), MasterType.FACILITY, "facilityCode");
        if (repository.findByTenantIdAndNetworkIdAndFacilityId(tenantId, n.getId(), f.getId()).isPresent()) {
            throw new ApiException.Conflict("ALREADY_A_MEMBER", f.getCode() + " is already a member of " + n.getCode());
        }
        Organization operator = organizations.findById(f.getOrganizationId()).orElseThrow();
        if (!operator.getEnterpriseId().equals(n.getEnterpriseId())) {
            throw new ApiException.BusinessRule("FACILITY_OUTSIDE_ENTERPRISE", f.getCode() + " is run by another enterprise than network " + n.getCode());
        }
        NetworkFacility m = new NetworkFacility(tenantId);
        m.update(n.getId(), f.getId(), role(r.networkRole()));
        return m;
    }

    @Override
    public void apply(NetworkFacility m, Requests.NetworkFacilityRequest r) {
        String t = m.getTenantId();
        m.update(lookups.require(networks, t, r.networkCode(), MasterType.DISTRIBUTION_NETWORK, "networkCode").getId(),
                lookups.require(facilities, t, r.facilityCode(), MasterType.FACILITY, "facilityCode").getId(), role(r.networkRole()));
    }

    private static String role(String role) {
        if (!ROLES.contains(role)) {
            throw new ApiException.BusinessRule("UNKNOWN_NETWORK_ROLE", "networkRole must be one of " + ROLES);
        }
        return role;
    }

    @Override
    protected void describe(NetworkFacility m, Map<String, Object> v) {
        v.put("networkCode", lookups.code(networks, m.getNetworkId()));
        v.put("facilityCode", lookups.code(facilities, m.getFacilityId()));
        v.put("networkRole", m.getNetworkRole());
    }

    @Override
    public List<GovernedEntity> parents(NetworkFacility m) {
        return List.of(networks.findById(m.getNetworkId()).orElseThrow(), facilities.findById(m.getFacilityId()).orElseThrow());
    }

    @Override
    public String summary(NetworkFacility m) {
        return lookups.code(networks, m.getNetworkId()) + ": " + lookups.code(facilities, m.getFacilityId()) + " as " + m.getNetworkRole();
    }
}
