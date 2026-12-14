package com.rollingstone.scm.enterprise.functions;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.enterprise.catalog.HandlerRegistry;
import com.rollingstone.scm.enterprise.catalog.MasterType;
import com.rollingstone.scm.enterprise.catalog.TypeHandler;
import com.rollingstone.scm.enterprise.catalog.handlers.FacilityOperatingHoursHandler;
import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.model.*;
import com.rollingstone.scm.enterprise.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.enterprise.tenant.TenantContext;

/**
 * Read models other services and the UI need beyond one record at a time: the corporate tree of an enterprise, the
 * full profile of a facility, a network with its flows, "is this site open now?" and "which sites can do X?".
 * ARCHIVED records are left out everywhere.
 */
@Service
@Transactional(readOnly = true)
public class StructureService {

    /** Is the facility open at a moment; when not, when does it open next. Times are the facility's local time. */
    public record OpenStatus(String facilityCode, String timeZone, Instant at, LocalDateTime localTime, String localDay, boolean hoursDefined,
                             boolean open, String window, LocalDateTime nextOpensAtLocal, Instant nextOpensAt) {
    }

    /** One facility that has a capability. */
    public record CapableFacility(String facilityCode, String name, String facilityTypeCode, String regionCode, String timeZone,
                                  String status, Object configuration) {
    }

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final Enterprise.Repository enterprises;
    private final LegalEntity.Repository legalEntities;
    private final Organization.Repository organizations;
    private final BusinessUnit.Repository businessUnits;
    private final CostCenter.Repository costCenters;
    private final Facility.Repository facilities;
    private final GeographicRegion.Repository regions;
    private final Capability.Repository capabilities;
    private final FacilityAddress.Repository addresses;
    private final FacilityContact.Repository contacts;
    private final FacilityOperatingHours.Repository hours;
    private final FacilityCapability.Repository facilityCapabilities;
    private final FacilityRelationship.Repository relationships;
    private final DistributionNetwork.Repository networks;
    private final NetworkFacility.Repository memberships;
    private final OrganizationFacility.Repository responsibilities;

    public StructureService(TenantContext tenants, HandlerRegistry handlers, Enterprise.Repository enterprises, LegalEntity.Repository legalEntities,
                            Organization.Repository organizations, BusinessUnit.Repository businessUnits, CostCenter.Repository costCenters,
                            Facility.Repository facilities, GeographicRegion.Repository regions, Capability.Repository capabilities,
                            FacilityAddress.Repository addresses, FacilityContact.Repository contacts, FacilityOperatingHours.Repository hours,
                            FacilityCapability.Repository facilityCapabilities, FacilityRelationship.Repository relationships,
                            DistributionNetwork.Repository networks, NetworkFacility.Repository memberships,
                            OrganizationFacility.Repository responsibilities) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.enterprises = enterprises;
        this.legalEntities = legalEntities;
        this.organizations = organizations;
        this.businessUnits = businessUnits;
        this.costCenters = costCenters;
        this.facilities = facilities;
        this.regions = regions;
        this.capabilities = capabilities;
        this.addresses = addresses;
        this.contacts = contacts;
        this.hours = hours;
        this.facilityCapabilities = facilityCapabilities;
        this.relationships = relationships;
        this.networks = networks;
        this.memberships = memberships;
        this.responsibilities = responsibilities;
    }

    // ------------------------------------------------------------------ enterprise structure

    /** Enterprise > legal entities, organization tree (> business units > cost centers, > facilities), networks. */
    public Map<String, Object> structure(String tenant, String enterpriseCode) {
        String t = tenants.read(tenant).tenantId();
        Enterprise e = enterprises.findByTenantIdAndCode(t, enterpriseCode).orElseThrow(() -> new ApiException.NotFound("Enterprise", enterpriseCode));
        Map<String, Object> out = view(MasterType.ENTERPRISE, e);
        out.put("legalEntities", legalEntities.findByTenantIdAndEnterpriseId(t, e.getId()).stream().filter(StructureService::live)
                .sorted(Comparator.comparing(CodedEntity::getCode)).map(le -> view(MasterType.LEGAL_ENTITY, le)).toList());
        List<Organization> orgs = organizations.findByTenantIdAndEnterpriseId(t, e.getId()).stream().filter(StructureService::live)
                .sorted(Comparator.comparing(CodedEntity::getCode)).toList();
        Map<Long, List<Organization>> children = new HashMap<>();
        Set<Long> ids = new HashSet<>();
        orgs.forEach(o -> ids.add(o.getId()));
        List<Organization> roots = new ArrayList<>();
        for (Organization o : orgs) {
            if (o.getParentId() == null || !ids.contains(o.getParentId())) {
                roots.add(o);
            } else {
                children.computeIfAbsent(o.getParentId(), k -> new ArrayList<>()).add(o);
            }
        }
        out.put("organizations", roots.stream().map(o -> orgNode(t, o, children)).toList());
        out.put("distributionNetworks", networks.findByTenantIdAndEnterpriseId(t, e.getId()).stream().filter(StructureService::live)
                .map(n -> view(MasterType.DISTRIBUTION_NETWORK, n)).toList());
        Map<String, Long> totals = new LinkedHashMap<>();
        totals.put("organizations", (long) orgs.size());
        totals.put("facilities", orgs.stream().mapToLong(o -> facilities.findByTenantIdAndOrganizationId(t, o.getId()).stream().filter(StructureService::live).count()).sum());
        out.put("totals", totals);
        return out;
    }

    private Map<String, Object> orgNode(String t, Organization o, Map<Long, List<Organization>> children) {
        Map<String, Object> n = view(MasterType.ORGANIZATION, o);
        n.put("businessUnits", businessUnits.findByTenantIdAndOrganizationId(t, o.getId()).stream().filter(StructureService::live)
                .sorted(Comparator.comparing(CodedEntity::getCode)).map(bu -> {
                    Map<String, Object> b = view(MasterType.BUSINESS_UNIT, bu);
                    b.put("costCenters", costCenters.findByTenantIdAndBusinessUnitId(t, bu.getId()).stream().filter(StructureService::live)
                            .sorted(Comparator.comparing(CodedEntity::getCode)).map(cc -> view(MasterType.COST_CENTER, cc)).toList());
                    return b;
                }).toList());
        n.put("facilities", facilities.findByTenantIdAndOrganizationId(t, o.getId()).stream().filter(StructureService::live)
                .sorted(Comparator.comparing(CodedEntity::getCode)).map(f -> view(MasterType.FACILITY, f)).toList());
        n.put("children", children.getOrDefault(o.getId(), List.of()).stream().map(c -> orgNode(t, c, children)).toList());
        return n;
    }

    // ------------------------------------------------------------------ facility profile

    /** The facility and everything attached to it, plus whether it is open right now. */
    public Map<String, Object> facilityProfile(String tenant, String facilityCode, Instant now) {
        String t = tenants.read(tenant).tenantId();
        Facility f = facility(t, facilityCode);
        Map<String, Object> out = view(MasterType.FACILITY, f);
        out.put("addresses", addresses.findByTenantIdAndFacilityId(t, f.getId()).stream().filter(StructureService::live)
                .sorted(Comparator.comparing(FacilityAddress::getAddressType)).map(a -> view(MasterType.FACILITY_ADDRESS, a)).toList());
        out.put("contacts", contacts.findByTenantIdAndFacilityId(t, f.getId()).stream().filter(StructureService::live)
                .map(c -> view(MasterType.FACILITY_CONTACT, c)).toList());
        out.put("operatingHours", hours.findByTenantIdAndFacilityId(t, f.getId()).stream().filter(StructureService::live)
                .sorted(Comparator.comparing(FacilityOperatingHours::getWeekday).thenComparing(FacilityOperatingHours::getOpensAt))
                .map(h -> view(MasterType.FACILITY_OPERATING_HOURS, h)).toList());
        out.put("capabilities", facilityCapabilities.findByTenantIdAndFacilityId(t, f.getId()).stream().filter(StructureService::live)
                .map(c -> view(MasterType.FACILITY_CAPABILITY, c)).toList());
        List<Map<String, Object>> outgoing = new ArrayList<>();
        List<Map<String, Object>> incoming = new ArrayList<>();
        for (FacilityRelationship r : relationships.findByTenantIdAndSourceFacilityIdOrTenantIdAndTargetFacilityId(t, f.getId(), t, f.getId())) {
            if (live(r)) {
                (r.getSourceFacilityId().equals(f.getId()) ? outgoing : incoming).add(view(MasterType.FACILITY_RELATIONSHIP, r));
            }
        }
        out.put("relationshipsOut", outgoing);
        out.put("relationshipsIn", incoming);
        out.put("networks", memberships.findByTenantIdAndFacilityId(t, f.getId()).stream().filter(StructureService::live)
                .map(m -> view(MasterType.NETWORK_FACILITY, m)).toList());
        out.put("responsibilities", responsibilities.findByTenantIdAndFacilityId(t, f.getId()).stream().filter(StructureService::live)
                .map(r -> view(MasterType.ORGANIZATION_FACILITY, r)).toList());
        out.put("openNow", openStatus(t, f, now));
        return out;
    }

    // ------------------------------------------------------------------ open / closed

    public OpenStatus isOpen(String tenant, String facilityCode, Instant at) {
        String t = tenants.read(tenant).tenantId();
        return openStatus(t, facility(t, facilityCode), at);
    }

    private OpenStatus openStatus(String t, Facility f, Instant at) {
        ZoneId zone = ZoneId.of(f.getTimeZone());
        ZonedDateTime local = at.atZone(zone);
        LocalDateTime lt = local.toLocalDateTime().withSecond(0).withNano(0);
        List<FacilityOperatingHours> active = hours.findByTenantIdAndFacilityId(t, f.getId()).stream()
                .filter(h -> h.getLifecycleStatus() == Lifecycle.ACTIVE).toList();
        String day = lt.getDayOfWeek().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH);
        if (active.isEmpty()) {
            return new OpenStatus(f.getCode(), f.getTimeZone(), at, lt, day, false, false, null, null, null);
        }
        int minute = (lt.getDayOfWeek().getValue() - 1) * 1440 + lt.getHour() * 60 + lt.getMinute();
        Integer wait = null;
        for (FacilityOperatingHours h : active) {
            OpeningWindow w = FacilityOperatingHoursHandler.window(h);
            if (w.covers(lt)) {
                return new OpenStatus(f.getCode(), f.getTimeZone(), at, lt, day, true, true,
                        handlers.get(MasterType.FACILITY_OPERATING_HOURS).summary(h), null, null);
            }
            int d = Math.floorMod(w.start() - minute, OpeningWindow.WEEK);
            wait = wait == null ? d : Math.min(wait, d);
        }
        ZonedDateTime next = local.withSecond(0).withNano(0).plusMinutes(wait);
        return new OpenStatus(f.getCode(), f.getTimeZone(), at, lt, day, true, false, null, next.toLocalDateTime(), next.toInstant());
    }

    // ------------------------------------------------------------------ capability search

    /** ACTIVE facilities with the capability ACTIVE and enabled; optionally only inside a region (sub-regions included). */
    public List<CapableFacility> withCapability(String tenant, String capabilityCode, String regionCode) {
        String t = tenants.read(tenant).tenantId();
        Capability c = capabilities.findByTenantIdAndCode(t, capabilityCode).orElseThrow(() -> new ApiException.NotFound("Capability", capabilityCode));
        Set<Long> inRegion = null;
        if (regionCode != null && !regionCode.isBlank()) {
            GeographicRegion root = regions.findByTenantIdAndCode(t, regionCode).orElseThrow(() -> new ApiException.NotFound("GeographicRegion", regionCode));
            inRegion = subtree(t, root.getId());
        }
        Map<Long, String> regionCodes = new HashMap<>();
        regions.findByTenantId(t, Pageable.unpaged()).forEach(r -> regionCodes.put(r.getId(), r.getCode()));
        TypeHandler<GovernedEntity, Object> fcView = handlers.get(MasterType.FACILITY_CAPABILITY);
        List<CapableFacility> out = new ArrayList<>();
        for (FacilityCapability fc : facilityCapabilities.findByTenantIdAndCapabilityId(t, c.getId())) {
            if (fc.getLifecycleStatus() != Lifecycle.ACTIVE || !Boolean.TRUE.equals(fc.getEnabled())) {
                continue;
            }
            Facility f = facilities.findById(fc.getFacilityId()).orElseThrow();
            if (!f.isActive() || (inRegion != null && (f.getRegionId() == null || !inRegion.contains(f.getRegionId())))) {
                continue;
            }
            out.add(new CapableFacility(f.getCode(), f.getName(), (String) view(MasterType.FACILITY, f).get("facilityTypeCode"),
                    regionCodes.get(f.getRegionId()), f.getTimeZone(), f.getLifecycleStatus().name(), fcView.view(fc).get("configuration")));
        }
        out.sort(Comparator.comparing(CapableFacility::facilityCode));
        return out;
    }

    private Set<Long> subtree(String t, Long rootId) {
        Map<Long, List<Long>> kids = new HashMap<>();
        regions.findByTenantId(t, Pageable.unpaged()).forEach(r -> {
            if (r.getParentId() != null) {
                kids.computeIfAbsent(r.getParentId(), k -> new ArrayList<>()).add(r.getId());
            }
        });
        Set<Long> out = new HashSet<>();
        List<Long> todo = new ArrayList<>(List.of(rootId));
        while (!todo.isEmpty()) {
            Long id = todo.removeLast();
            if (out.add(id)) {
                todo.addAll(kids.getOrDefault(id, List.of()));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ network graph

    /** Members of a network and the facility relationships between members (the flows planners care about). */
    public Map<String, Object> network(String tenant, String networkCode) {
        String t = tenants.read(tenant).tenantId();
        DistributionNetwork n = networks.findByTenantIdAndCode(t, networkCode).orElseThrow(() -> new ApiException.NotFound("DistributionNetwork", networkCode));
        Map<String, Object> out = view(MasterType.DISTRIBUTION_NETWORK, n);
        List<Map<String, Object>> members = new ArrayList<>();
        Set<Long> memberIds = new HashSet<>();
        for (NetworkFacility m : memberships.findByTenantIdAndNetworkId(t, n.getId())) {
            if (!live(m)) {
                continue;
            }
            Facility f = facilities.findById(m.getFacilityId()).orElseThrow();
            memberIds.add(f.getId());
            Map<String, Object> v = view(MasterType.NETWORK_FACILITY, m);
            v.put("facilityName", f.getName());
            v.put("facilityStatus", f.getLifecycleStatus().name());
            v.put("facilityTypeCode", view(MasterType.FACILITY, f).get("facilityTypeCode"));
            v.put("latitude", f.getLatitude());
            v.put("longitude", f.getLongitude());
            members.add(v);
        }
        members.sort(Comparator.comparing(v -> (String) v.get("facilityCode")));
        List<Map<String, Object>> links = new ArrayList<>();
        for (FacilityRelationship r : relationships.findByTenantId(t, Pageable.unpaged())) {
            if (live(r) && memberIds.contains(r.getSourceFacilityId()) && memberIds.contains(r.getTargetFacilityId())) {
                links.add(view(MasterType.FACILITY_RELATIONSHIP, r));
            }
        }
        out.put("members", members);
        out.put("links", links);
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private Facility facility(String t, String code) {
        return facilities.findByTenantIdAndCode(t, code).orElseThrow(() -> new ApiException.NotFound("Facility", code));
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        return handlers.get(type).view(e);
    }

    private static boolean live(GovernedEntity e) {
        return e.getLifecycleStatus() != Lifecycle.ARCHIVED;
    }
}
