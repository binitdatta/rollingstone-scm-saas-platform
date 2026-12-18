package com.rollingstone.scm.inventory.catalog.handlers;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.catalog.DetailHandler;
import com.rollingstone.scm.inventory.catalog.FieldSpec;
import com.rollingstone.scm.inventory.catalog.Lookups;
import com.rollingstone.scm.inventory.catalog.MasterType;
import com.rollingstone.scm.inventory.catalog.Requests.HandlingUnitRequest;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;
import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.remote.RemoteServices.Ref;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Handling units (licence plates). Facility, owner and LPN never change. The location is set when the unit is
 * registered and afterwards only by moving it (POST /handling-units/{id}/move), which moves its stock in the ledger;
 * an edit cannot teleport a pallet. A unit may sit on another (cases on a pallet), same facility and owner, no cycles.
 */
@Component
public class HandlingUnitHandler extends DetailHandler<HandlingUnit, HandlingUnitRequest> {

    public static final List<String> TYPES = List.of("PALLET", "CASE", "TOTE", "CARTON", "CAGE");
    static final List<String> STATUSES = List.of(HandlingUnit.OPEN, HandlingUnit.CLOSED, HandlingUnit.EMPTY);

    private final HandlingUnit.Repository repository;
    private final StockBalance.Repository balances;
    private final InventoryRefs refs;
    private final RemoteServices remote;

    public HandlingUnitHandler(Lookups lookups, HandlingUnit.Repository repository, StockBalance.Repository balances, InventoryRefs refs,
                               RemoteServices remote) {
        super(lookups);
        this.repository = repository;
        this.balances = balances;
        this.refs = refs;
        this.remote = remote;
    }

    @Override public MasterType type() { return MasterType.HANDLING_UNIT; }
    @Override public Class<HandlingUnitRequest> requestType() { return HandlingUnitRequest.class; }
    @Override public GovernedRepository<HandlingUnit> repository() { return repository; }
    @Override public Permission editPermission() { return Permission.HANDLE_STOCK; }
    @Override public GovernedEntity.Lifecycle initialStatus() { return GovernedEntity.Lifecycle.ACTIVE; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.text("facilityCode", "Facility", true, "From enterprise data, e.g. DC-CHI").fixed(),
                FieldSpec.ref("ownerCode", "Owner", MasterType.INVENTORY_OWNER, null).fixed(),
                FieldSpec.text("lpn", "LPN", true, "Licence plate number on the label, unique in the facility").fixed(),
                FieldSpec.options("huType", "Type", TYPES, null),
                FieldSpec.text("parentLpn", "On unit (LPN)", false, "The pallet this case stands on, if any"),
                FieldSpec.text("locationCode", "Location (barcode)", false, "Where it stands now; later changed only by moving it").fixed(),
                FieldSpec.options("huStatus", "Status", List.of(HandlingUnit.OPEN, HandlingUnit.CLOSED), "OPEN takes stock; CLOSED is sealed").optional(),
                FieldSpec.text("sscc", "SSCC", false, "GS1 serial shipping container code (18 digits), if labelled"));
    }

    @Override
    public HandlingUnit create(String tenantId, HandlingUnitRequest r) {
        String facility = InventoryRefs.norm(r.facilityCode());
        InventoryOwner owner = refs.owner(tenantId, r.ownerCode(), "ownerCode");
        String lpn = r.lpn().trim();
        repository.findByTenantIdAndFacilityRefAndLpn(tenantId, facility, lpn).ifPresent(x -> {
            throw new ApiException.Conflict("LPN_ALREADY_EXISTS", "LPN " + lpn + " is already in use in " + facility + " (id " + x.getId() + ")");
        });
        remote.requireActive(tenantId, List.of(Ref.facility(facility, "facilityCode")));
        HandlingUnit u = new HandlingUnit(tenantId, facility, owner.getId(), lpn);
        String location = InventoryRefs.trim(r.locationCode());
        if (location != null) {
            u.setLocationRef(remote.location(tenantId, facility, location, true, "locationCode").barcode());
        }
        u.setStatus(HandlingUnit.OPEN);
        apply(u, r);
        return u;
    }

    @Override
    public void apply(HandlingUnit u, HandlingUnitRequest r) {
        if (r.lpn() != null && !r.lpn().trim().equals(u.getLpn())
                || r.facilityCode() != null && !InventoryRefs.norm(r.facilityCode()).equals(u.getFacilityRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "Facility, owner and LPN identify a handling unit and can never change");
        }
        String location = InventoryRefs.trim(r.locationCode());
        if (u.getId() != null && location != null && !location.equals(u.getLocationRef())) {
            throw new ApiException.BusinessRule("USE_MOVE", "A handling unit changes location only by moving it (POST /api/v1/handling-units/"
                    + u.getId() + "/move), so its stock moves in the ledger too");
        }
        String type = InventoryRefs.norm(r.huType());
        if (!TYPES.contains(type)) {
            throw new ApiException.BusinessRule("INVALID_HU_TYPE", "huType must be one of " + TYPES);
        }
        u.setHuType(type);
        String status = InventoryRefs.norm(r.huStatus());
        if (status != null) {
            if (!HandlingUnit.OPEN.equals(status) && !HandlingUnit.CLOSED.equals(status)) {
                throw new ApiException.BusinessRule("INVALID_HU_STATUS", "huStatus can be set to OPEN or CLOSED (EMPTY is set when its last stock leaves)");
            }
            u.setStatus(status);
        }
        String sscc = InventoryRefs.trim(r.sscc());
        if (sscc != null && !sscc.equals(u.getSscc())) {
            repository.findByTenantIdAndSscc(u.getTenantId(), sscc).ifPresent(x -> {
                throw new ApiException.Conflict("SSCC_ALREADY_EXISTS", "SSCC " + sscc + " is already on unit " + x.getLpn());
            });
        }
        u.setSscc(sscc);
        String parentLpn = InventoryRefs.trim(r.parentLpn());
        if (parentLpn == null) {
            u.setParentId(null);
        } else {
            HandlingUnit parent = refs.activeUnit(u.getTenantId(), u.getFacilityRef(), parentLpn, "parentLpn");
            if (!parent.getOwnerId().equals(u.getOwnerId())) {
                throw new ApiException.BusinessRule("PARENT_OTHER_OWNER", "parentLpn: unit " + parentLpn + " belongs to another owner");
            }
            Set<Long> seen = new HashSet<>();
            for (HandlingUnit p = parent; p != null; p = p.getParentId() == null ? null : repository.findById(p.getParentId()).orElse(null)) {
                if (p.getId().equals(u.getId()) || !seen.add(p.getId())) {
                    throw new ApiException.BusinessRule("HU_CYCLE", "parentLpn: " + parentLpn + " is (inside) this unit itself");
                }
            }
            u.setParentId(parent.getId());
        }
    }

    @Override
    protected void describe(HandlingUnit u, Map<String, Object> v) {
        InventoryRefs.Names n = refs.names();
        v.put("facilityCode", u.getFacilityRef());
        v.put("ownerCode", n.owner(u.getOwnerId()));
        v.put("lpn", u.getLpn());
        v.put("huType", u.getHuType());
        v.put("parentLpn", n.lpn(u.getParentId()));
        v.put("locationCode", u.getLocationRef());
        v.put("huStatus", u.getStatus());
        v.put("sscc", u.getSscc());
    }

    @Override
    public org.springframework.data.domain.Page<HandlingUnit> search(String tenantId, GovernedEntity.Lifecycle status, String q,
                                                                    org.springframework.data.domain.Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(java.util.Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(),
                pageable.getPageSize(), org.springframework.data.domain.Sort.by("id").descending()));
    }

    @Override
    public String summary(HandlingUnit u) {
        return u.getHuType() + " " + u.getLpn() + " in " + u.getFacilityRef() + (u.getLocationRef() == null ? "" : " at " + u.getLocationRef());
    }

    @Override
    public long activeDependents(HandlingUnit u) {
        return balances.countByTenantIdAndHuIdAndOnHandGreaterThan(u.getTenantId(), u.getId(), BigDecimal.ZERO)
                + repository.findByTenantIdAndParentId(u.getTenantId(), u.getId()).stream().filter(GovernedEntity::isActive).count();
    }
}
