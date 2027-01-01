package com.rollingstone.scm.inventory.engine;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.HandlingUnitHandler;
import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.ReceiptRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.model.StockStatus;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.remote.RemoteServices.Ref;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.RecallCase;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Receiving: goods that arrived become stock. Checks, in this order: the owner takes receipts; facility, item and
 * location exist and are usable (the location in that facility); the quantity is in the item's base unit; lot rules
 * (lot-controlled items need a lot, not expired, enough shelf life left for an allocatable status); serial rules; the
 * handling unit (created on first use, same owner, at this location, not sealed); single-item / single-lot locations.
 * Then one RECEIVE transaction adds the quantity to the balance for exactly this stock.
 */
@Service
public class ReceivingService {

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final InventoryRefs refs;
    private final RemoteServices remote;
    private final SerialRules serials;
    private final InventoryLot.Repository lots;
    private final HandlingUnit.Repository units;
    private final RecallCase.Repository recalls;
    private final ChangeRecorder recorder;

    public ReceivingService(CommandRunner runner, StockLedger ledger, StockViews views, InventoryRefs refs, RemoteServices remote,
                            SerialRules serials, InventoryLot.Repository lots, HandlingUnit.Repository units, RecallCase.Repository recalls,
                            ChangeRecorder recorder) {
        this.recalls = recalls;
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.refs = refs;
        this.remote = remote;
        this.serials = serials;
        this.lots = lots;
        this.units = units;
        this.recorder = recorder;
    }

    /** Returns the RECEIVE transaction's id. */
    public CommandRunner.Result receive(String tenant, ReceiptRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HANDLE_STOCK, "receive", idempotencyKey, source, r.reference(), r, ctx -> {
            String t = ctx.tenantId();
            InventoryOwner owner = refs.activeOwner(t, r.ownerCode(), "ownerCode", true);
            StockStatus status = refs.activeStatus(t, r.statusCode(), "statusCode");
            String facility = InventoryRefs.norm(r.facilityCode());
            String item = InventoryRefs.norm(r.itemCode());
            remote.requireActive(t, List.of(Ref.facility(facility, "facilityCode")));
            RemoteServices.ItemInfo info = remote.item(t, item, QualityService.RETURNED.equals(status.getStatusCode()));
            RemoteServices.LocationInfo loc = remote.location(t, facility, r.locationCode().trim(), true, "locationCode");
            String uom = baseUom(info, r.uom());

            InventoryLot lot = lot(ctx, owner, item, info, r, status);
            if (status.isAllocatable()) {
                for (RecallCase rc : recalls.findByTenantIdAndOwnerIdAndItemRefAndStatus(t, owner.getId(), item, RecallCase.Status.OPEN)) {
                    if (rc.getLotId() == null || lot != null && rc.getLotId().equals(lot.getId())) {
                        throw new ApiException.BusinessRule("RECALLED_STOCK", "Recall " + rc.getRecallNumber() + " is open for " + item
                                + (rc.getLotId() == null ? "" : " lot " + lot.getLotCode()) + "; receive it into a blocked status (e.g. QUARANTINE)");
                    }
                }
            }
            List<String> serialList = serials.forReceipt(info.serialControlled(), r.quantity(), r.serialNumbers());
            HandlingUnit hu = unit(ctx, facility, owner, loc.barcode(), r);
            views.checkMixing(t, loc, facility, item, lot == null ? null : lot.getId(), "locationCode");

            InventoryCommand command = ctx.command("RECEIVE");
            StockKey key = new StockKey(facility, owner.getId(), item, loc.barcode(), hu == null ? null : hu.getId(),
                    lot == null ? null : lot.getId(), status.getId());
            StockBalance balance = ledger.balance(t, key, uom);
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.RECEIVE,
                    r.reasonCode() == null ? "RECEIPT" : InventoryRefs.norm(r.reasonCode()), null, List.of(StockLedger.Line.onHand(balance, r.quantity())));
            serials.receive(balance, serialList, ctx.who(), ctx.now());
            if (hu != null && HandlingUnit.EMPTY.equals(hu.getStatus())) {
                hu.setStatus(HandlingUnit.OPEN);
                hu.touch(ctx.who(), ctx.now());
            }
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("reference", r.reference());
            context.put("locationAddress", loc.address());
            context.put("serialNumbers", serialList.isEmpty() ? null : serialList);
            InventoryTransaction tx = p.transaction();
            recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0,
                    tx.type().event(), BusinessAudit.Operation.CREATE, "receive", "POSTED",
                    Map.of("received", StockViews.q(r.quantity()), "item", item, "location", loc.barcode()), null, views.posting(p, context));
            return tx.getId();
        });
    }

    /** Quantities are kept in the item's base unit; a receipt in another unit is refused (convert packs first). */
    static String baseUom(RemoteServices.ItemInfo info, String requested) {
        String uom = InventoryRefs.norm(requested);
        if (info.known() && info.baseUom() != null) {
            if (uom != null && !uom.equals(info.baseUom())) {
                throw new ApiException.BusinessRule("UOM_NOT_BASE", "uom: " + info.code() + " is kept in " + info.baseUom() + "; receive "
                        + info.baseUom() + " (convert " + uom + " with item-service first)");
            }
            return info.baseUom();
        }
        if (uom == null) {
            throw new ApiException.BusinessRule("UOM_REQUIRED", "uom: the item's base unit could not be looked up; send it");
        }
        return uom;
    }

    private InventoryLot lot(CommandRunner.Ctx ctx, InventoryOwner owner, String item, RemoteServices.ItemInfo info, ReceiptRequest r,
                             StockStatus status) {
        String code = InventoryRefs.trim(r.lotCode());
        if (code == null) {
            if (info.lotControlled()) {
                throw new ApiException.BusinessRule("LOT_REQUIRED", "lotCode: " + item + " is lot controlled; say which lot arrived");
            }
            return null;
        }
        if (info.known() && !info.lotControlled()) {
            throw new ApiException.BusinessRule("ITEM_NOT_LOT_CONTROLLED", "lotCode: " + item + " is not lot controlled");
        }
        InventoryLot lot = lots.findByTenantIdAndOwnerIdAndItemRefAndLotCode(ctx.tenantId(), owner.getId(), item, code).orElse(null);
        if (lot == null) {
            if (r.manufacturedOn() != null && r.expiresOn() != null && r.expiresOn().isBefore(r.manufacturedOn())) {
                throw new ApiException.BusinessRule("EXPIRES_BEFORE_MANUFACTURED", "expiresOn cannot be before manufacturedOn");
            }
            String country = InventoryRefs.norm(r.originCountry());
            if (country != null) {
                remote.requireActive(ctx.tenantId(), List.of(Ref.country(country, "originCountry")));
            }
            lot = new InventoryLot(ctx.tenantId(), owner.getId(), item, code);
            lot.dates(r.manufacturedOn(), r.expiresOn(), country);
            lot.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            lots.saveAndFlush(lot);
            recorder.recordStock(ctx.tenantId(), "INVENTORY_LOT", lot.getId(), String.valueOf(lot.getId()), "InventoryLot", lot.version(),
                    "InventoryLotCreated", BusinessAudit.Operation.CREATE, "lots.created", "ACTIVE",
                    Map.of("lotCode", code, "itemCode", item), "created by receipt", Map.of("lotCode", code, "itemCode", item,
                            "ownerCode", owner.getOwnerCode(), "expiresOn", String.valueOf(r.expiresOn())));
        } else {
            if (!lot.isActive()) {
                throw new ApiException.BusinessRule("LOT_NOT_ACTIVE", "lotCode: lot " + code + " is " + lot.getLifecycleStatus());
            }
            if (r.expiresOn() != null && !r.expiresOn().equals(lot.getExpiresOn())) {
                throw new ApiException.BusinessRule("LOT_DATES_DIFFER", "expiresOn: lot " + code + " is recorded as expiring "
                        + lot.getExpiresOn() + "; correct the lot first if the label says otherwise");
            }
        }
        if (lot.getExpiresOn() != null && status.isAllocatable()) {
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            if (lot.getExpiresOn().isBefore(today)) {
                throw new ApiException.BusinessRule("LOT_EXPIRED", "lotCode: lot " + code + " expired on " + lot.getExpiresOn()
                        + "; receive it into a non-allocatable status (e.g. EXPIRED) or refuse the delivery");
            }
            if (info.minRemainingDays() != null && lot.getExpiresOn().isBefore(today.plusDays(info.minRemainingDays()))) {
                throw new ApiException.BusinessRule("SHELF_LIFE_TOO_SHORT", "lotCode: lot " + code + " expires " + lot.getExpiresOn() + ", but "
                        + item + " needs at least " + info.minRemainingDays() + " days of shelf life on receipt");
            }
        }
        return lot;
    }

    private HandlingUnit unit(CommandRunner.Ctx ctx, String facility, InventoryOwner owner, String location, ReceiptRequest r) {
        String lpn = InventoryRefs.trim(r.lpn());
        if (lpn == null) {
            return null;
        }
        HandlingUnit hu = units.findByTenantIdAndFacilityRefAndLpn(ctx.tenantId(), facility, lpn).orElse(null);
        if (hu == null) {
            String type = r.huType() == null || r.huType().isBlank() ? "PALLET" : InventoryRefs.norm(r.huType());
            if (!HandlingUnitHandler.TYPES.contains(type)) {
                throw new ApiException.BusinessRule("INVALID_HU_TYPE", "huType must be one of " + HandlingUnitHandler.TYPES);
            }
            hu = new HandlingUnit(ctx.tenantId(), facility, owner.getId(), lpn);
            hu.setHuType(type);
            hu.setLocationRef(location);
            hu.setStatus(HandlingUnit.OPEN);
            hu.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            units.saveAndFlush(hu);
            recorder.recordStock(ctx.tenantId(), "HANDLING_UNIT", hu.getId(), String.valueOf(hu.getId()), "HandlingUnit", hu.version(),
                    "HandlingUnitCreated", BusinessAudit.Operation.CREATE, "handling-units.created", "ACTIVE",
                    Map.of("lpn", lpn, "locationCode", location), "created by receipt",
                    Map.of("lpn", lpn, "huType", type, "facilityCode", facility, "locationCode", location, "ownerCode", owner.getOwnerCode()));
            return hu;
        }
        if (!hu.isActive()) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_NOT_ACTIVE", "lpn: unit " + lpn + " is " + hu.getLifecycleStatus());
        }
        if (!hu.getOwnerId().equals(owner.getId())) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_OTHER_OWNER", "lpn: unit " + lpn + " belongs to another owner");
        }
        if (HandlingUnit.CLOSED.equals(hu.getStatus())) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_CLOSED", "lpn: unit " + lpn + " is sealed (CLOSED); open it first");
        }
        if (hu.getLocationRef() == null) {
            hu.setLocationRef(location);
            hu.touch(ctx.who(), ctx.now());
        } else if (!hu.getLocationRef().equals(location)) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_ELSEWHERE", "lpn: unit " + lpn + " stands at " + hu.getLocationRef()
                    + ", not at " + location);
        }
        return hu;
    }
}
