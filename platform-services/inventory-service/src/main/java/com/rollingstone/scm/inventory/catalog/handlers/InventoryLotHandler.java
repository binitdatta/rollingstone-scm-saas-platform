package com.rollingstone.scm.inventory.catalog.handlers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.catalog.DetailHandler;
import com.rollingstone.scm.inventory.catalog.FieldSpec;
import com.rollingstone.scm.inventory.catalog.Lookups;
import com.rollingstone.scm.inventory.catalog.MasterType;
import com.rollingstone.scm.inventory.catalog.Requests.LotRequest;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.GovernedRepository;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.remote.RemoteServices.Ref;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Lots. Usually created by the first receipt that names them; can also be registered ahead (from an ASN). Owner,
 * item and lot code identify the lot and never change; the dates may be corrected (FEFO follows the new expiry).
 * Only lot-controlled items have lots. Recorded on the floor: ACTIVE at once, no approval.
 */
@Component
public class InventoryLotHandler extends DetailHandler<InventoryLot, LotRequest> {

    private final InventoryLot.Repository repository;
    private final StockBalance.Repository balances;
    private final InventoryRefs refs;
    private final RemoteServices remote;

    public InventoryLotHandler(Lookups lookups, InventoryLot.Repository repository, StockBalance.Repository balances, InventoryRefs refs,
                               RemoteServices remote) {
        super(lookups);
        this.repository = repository;
        this.balances = balances;
        this.refs = refs;
        this.remote = remote;
    }

    @Override public MasterType type() { return MasterType.INVENTORY_LOT; }
    @Override public Class<LotRequest> requestType() { return LotRequest.class; }
    @Override public GovernedRepository<InventoryLot> repository() { return repository; }
    @Override public Permission editPermission() { return Permission.HANDLE_STOCK; }
    @Override public GovernedEntity.Lifecycle initialStatus() { return GovernedEntity.Lifecycle.ACTIVE; }

    @Override
    public List<FieldSpec> fields() {
        return List.of(
                FieldSpec.ref("ownerCode", "Owner", MasterType.INVENTORY_OWNER, null).fixed(),
                FieldSpec.text("itemCode", "Item", true, "From the item master; must be lot controlled, e.g. MILK-WHOLE-1L").fixed(),
                FieldSpec.text("lotCode", "Lot code", true, "As printed on the case").fixed(),
                FieldSpec.of("manufacturedOn", "Manufactured on", "DATE", false, null),
                FieldSpec.of("expiresOn", "Expires on", "DATE", false, "Best before / use by; FEFO allocation takes the earliest first"),
                FieldSpec.text("originCountry", "Country of origin", false, "ISO 3166 alpha-2, e.g. US"));
    }

    @Override
    public InventoryLot create(String tenantId, LotRequest r) {
        InventoryOwner owner = refs.owner(tenantId, r.ownerCode(), "ownerCode");
        String item = InventoryRefs.norm(r.itemCode());
        String lotCode = r.lotCode().trim();
        repository.findByTenantIdAndOwnerIdAndItemRefAndLotCode(tenantId, owner.getId(), item, lotCode).ifPresent(x -> {
            throw new ApiException.Conflict("LOT_ALREADY_EXISTS", "Lot " + lotCode + " of " + item + " already exists for owner "
                    + owner.getOwnerCode() + " (id " + x.getId() + ")");
        });
        RemoteServices.ItemInfo info = remote.item(tenantId, item);
        if (info.known() && !info.lotControlled()) {
            throw new ApiException.BusinessRule("ITEM_NOT_LOT_CONTROLLED", "itemCode: item " + item + " is not lot controlled, so it has no lots");
        }
        InventoryLot lot = new InventoryLot(tenantId, owner.getId(), item, lotCode);
        apply(lot, r);
        return lot;
    }

    @Override
    public void apply(InventoryLot lot, LotRequest r) {
        if (r.lotCode() != null && !r.lotCode().trim().equals(lot.getLotCode())
                || r.itemCode() != null && !InventoryRefs.norm(r.itemCode()).equals(lot.getItemRef())) {
            throw new ApiException.BusinessRule("FIELD_IMMUTABLE", "Owner, item and lot code identify a lot and can never change");
        }
        if (r.manufacturedOn() != null && r.expiresOn() != null && r.expiresOn().isBefore(r.manufacturedOn())) {
            throw new ApiException.BusinessRule("EXPIRES_BEFORE_MANUFACTURED", "expiresOn cannot be before manufacturedOn");
        }
        String country = InventoryRefs.norm(r.originCountry());
        if (country != null && !country.equals(lot.getOriginCountry())) {
            remote.requireActive(lot.getTenantId(), List.of(Ref.country(country, "originCountry")));
        }
        lot.dates(r.manufacturedOn(), r.expiresOn(), country);
    }

    @Override
    protected void describe(InventoryLot lot, Map<String, Object> v) {
        v.put("ownerCode", refs.names().owner(lot.getOwnerId()));
        v.put("itemCode", lot.getItemRef());
        v.put("lotCode", lot.getLotCode());
        v.put("manufacturedOn", lot.getManufacturedOn());
        v.put("expiresOn", lot.getExpiresOn());
        v.put("originCountry", lot.getOriginCountry());
    }

    @Override
    public org.springframework.data.domain.Page<InventoryLot> search(String tenantId, GovernedEntity.Lifecycle status, String q,
                                                                    org.springframework.data.domain.Pageable pageable) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(java.util.Locale.ROOT) + "%";
        return repository.search(tenantId, status, like, org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(),
                pageable.getPageSize(), org.springframework.data.domain.Sort.by("id").descending()));
    }

    @Override
    public String summary(InventoryLot lot) {
        return lot.getItemRef() + " lot " + lot.getLotCode() + (lot.getExpiresOn() == null ? "" : " (expires " + lot.getExpiresOn() + ")");
    }

    @Override
    public long activeDependents(InventoryLot lot) {
        return balances.countByTenantIdAndLotIdAndOnHandGreaterThan(lot.getTenantId(), lot.getId(), BigDecimal.ZERO);
    }

    @Override
    public List<GovernedEntity> parents(InventoryLot lot) {
        List<GovernedEntity> p = new ArrayList<>();
        return p;
    }
}
