package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.AllocationRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.IssueRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ReleaseRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.stock.Allocation;
import com.rollingstone.scm.inventory.stock.AllocationDetail;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.SerialStock;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Reservations for demand (an order line, a transfer, a work order). Allocation picks free stock of the owner and
 * item in the facility, in an allocatable status, at locations that may be reserved, not expired - earliest expiry
 * first for FEFO items, oldest stock first otherwise - and moves it from free to allocated (ALLOCATE). Issue takes
 * reserved stock off hand (ISSUE); release gives it back (RELEASE_ALLOCATION); allocations with expiresAt are
 * released by the expiry job. The allocation key is the demand's own key: sending the same allocation twice returns
 * the first one, and sending a different one under the same key is a conflict.
 */
@Service
public class AllocationService {

    public static final List<String> DEMAND_TYPES = List.of("SALES_ORDER", "TRANSFER_ORDER", "WORK_ORDER", "RETURN_TO_VENDOR", "STORE_REPLENISHMENT");

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final InventoryRefs refs;
    private final RemoteServices remote;
    private final SerialRules serials;
    private final UnitTracker unitTracker;
    private final Allocation.Repository allocations;
    private final AllocationDetail.Repository details;
    private final StockBalance.Repository balances;
    private final InventoryLot.Repository lots;
    private final SerialStock.Repository serialRows;
    private final ChangeRecorder recorder;

    public AllocationService(CommandRunner runner, StockLedger ledger, StockViews views, InventoryRefs refs, RemoteServices remote,
                             SerialRules serials, UnitTracker unitTracker, Allocation.Repository allocations, AllocationDetail.Repository details,
                             StockBalance.Repository balances, InventoryLot.Repository lots, SerialStock.Repository serialRows,
                             ChangeRecorder recorder) {
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.refs = refs;
        this.remote = remote;
        this.serials = serials;
        this.unitTracker = unitTracker;
        this.allocations = allocations;
        this.details = details;
        this.balances = balances;
        this.lots = lots;
        this.serialRows = serialRows;
        this.recorder = recorder;
    }

    public CommandRunner.Result allocate(String tenant, AllocationRequest r, String idempotencyKey, String source) {
        return runner.runKeyed(tenant, Permission.ALLOCATE, "allocate", idempotencyKey, source, r.allocationKey(), r, ctx -> {
            String t = ctx.tenantId();
            String facility = InventoryRefs.norm(r.facilityCode());
            String item = InventoryRefs.norm(r.itemCode());
            String demandType = InventoryRefs.norm(r.demandType());
            String key = r.allocationKey().trim();
            InventoryOwner owner = refs.activeOwner(t, r.ownerCode(), "ownerCode", false);
            Allocation existing = allocations.findByTenantIdAndAllocationKey(t, key).orElse(null);
            if (existing != null) {
                if (existing.getFacilityRef().equals(facility) && existing.getItemRef().equals(item) && existing.getOwnerId().equals(owner.getId())
                        && existing.getRequestedQty().compareTo(r.quantity()) == 0 && existing.getDemandLineRef().equals(r.demandLineRef().trim())) {
                    return new CommandRunner.Result(existing.getId(), true);
                }
                throw new ApiException.Conflict("ALLOCATION_KEY_IN_USE", "allocationKey " + key + " is already allocation #" + existing.getId()
                        + " for a different request (" + existing.getItemRef() + " x " + StockLedger.plain(existing.getRequestedQty()) + ")");
            }
            if (!DEMAND_TYPES.contains(demandType)) {
                throw new ApiException.BusinessRule("INVALID_DEMAND_TYPE", "demandType must be one of " + DEMAND_TYPES);
            }
            if (r.expiresAt() != null && !r.expiresAt().isAfter(ctx.now())) {
                throw new ApiException.BusinessRule("EXPIRES_IN_PAST", "expiresAt must be in the future");
            }
            RemoteServices.ItemInfo info = remote.item(t, item);
            Long onlyLot = null;
            if (r.lotCode() != null && !r.lotCode().isBlank()) {
                onlyLot = lots.findByTenantIdAndOwnerIdAndItemRefAndLotCode(t, owner.getId(), item, r.lotCode().trim())
                        .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_LOT", "lotCode: no lot " + r.lotCode() + " of " + item)).getId();
            }

            List<StockBalance> candidates = candidates(t, facility, owner.getId(), item, info, onlyLot);
            List<StockBalance> locked = ledger.lock(t, candidates.stream().map(StockBalance::getId).toList());
            Map<Long, StockBalance> byId = new HashMap<>();
            locked.forEach(b -> byId.put(b.getId(), b));
            BigDecimal want = r.quantity();
            List<StockLedger.Line> lines = new ArrayList<>();
            Map<StockBalance, BigDecimal> take = new LinkedHashMap<>();
            for (StockBalance c : candidates) {
                if (want.signum() == 0) {
                    break;
                }
                StockBalance b = byId.get(c.getId());
                BigDecimal q = b.available().min(want);
                if (q.signum() > 0) {
                    take.put(b, q);
                    lines.add(StockLedger.Line.allocated(b, q));
                    want = want.subtract(q);
                }
            }
            BigDecimal reserved = r.quantity().subtract(want);
            boolean partialOk = r.allowPartial() == null || r.allowPartial();
            if (reserved.signum() == 0 || want.signum() > 0 && !partialOk) {
                throw new ApiException.BusinessRule("INSUFFICIENT_AVAILABLE", "quantity: " + StockLedger.plain(reserved) + " of "
                        + StockLedger.plain(r.quantity()) + " " + item + " can be reserved for " + owner.getOwnerCode() + " in " + facility
                        + (partialOk ? "" : " and allowPartial is false"));
            }
            Allocation a = new Allocation(t, facility, owner.getId(), item, demandType, r.demandRef().trim(), r.demandLineRef().trim(), key,
                    r.quantity(), r.expiresAt());
            a.setStatus(want.signum() == 0 ? Allocation.Status.ALLOCATED : Allocation.Status.PARTIALLY_ALLOCATED);
            a.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            allocations.saveAndFlush(a);
            for (Map.Entry<StockBalance, BigDecimal> e : take.entrySet()) {
                AllocationDetail d = new AllocationDetail(a, e.getKey(), e.getValue());
                d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                details.save(d);
            }
            InventoryCommand command = ctx.command("ALLOCATE");
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.ALLOCATE, demandType, null, lines);
            Map<String, Object> context = context(a, reserved, want);
            recorder.recordStock(t, "ALLOCATION", a.getId(), key, "Allocation", a.version(), InventoryTransaction.Type.ALLOCATE.event(),
                    BusinessAudit.Operation.CREATE, "allocations.created", a.getStatus().name(),
                    Map.of("reserved", StockViews.q(reserved), "short", StockViews.q(want), "transaction", p.transaction().getTransactionNumber()),
                    null, views.posting(p, context));
            return new CommandRunner.Result(a.getId(), false);
        });
    }

    /** Picked and shipped. Returns the allocation id. */
    public CommandRunner.Result issue(String tenant, String key, IssueRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HANDLE_STOCK, "issue:" + key, idempotencyKey, source, key, r, ctx -> {
            String t = ctx.tenantId();
            Allocation a = allocation(t, key);
            requireOpen(a);
            List<AllocationDetail> open = details.findByTenantIdAndAllocationIdOrderById(t, a.getId()).stream()
                    .filter(d -> d.open().signum() > 0 && (r == null || r.balanceId() == null || d.getBalanceId().equals(r.balanceId()))).toList();
            BigDecimal openQty = open.stream().map(AllocationDetail::open).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal qty = r == null || r.quantity() == null ? openQty : r.quantity();
            if (openQty.signum() == 0) {
                throw new ApiException.BusinessRule("NOTHING_RESERVED", "Allocation " + key + " has nothing reserved"
                        + (r != null && r.balanceId() != null ? " on balance #" + r.balanceId() : ""));
            }
            if (qty.compareTo(openQty) > 0) {
                throw new ApiException.BusinessRule("OVER_ISSUE", "quantity: only " + StockLedger.plain(openQty) + " is reserved and not yet issued");
            }
            Map<Long, StockBalance> locked = new HashMap<>();
            ledger.lock(t, open.stream().map(AllocationDetail::getBalanceId).toList()).forEach(b -> locked.put(b.getId(), b));
            List<String> given = r == null || r.serialNumbers() == null ? List.of() : r.serialNumbers();
            List<StockLedger.Line> lines = new ArrayList<>();
            List<Runnable> afterPost = new ArrayList<>();
            BigDecimal left = qty;
            for (AllocationDetail d : open) {
                if (left.signum() == 0) {
                    break;
                }
                BigDecimal q = d.open().min(left);
                StockBalance b = locked.get(d.getBalanceId());
                lines.add(new StockLedger.Line(b, q.negate(), q.negate(), BigDecimal.ZERO));
                d.consume(q);
                d.touch(ctx.who(), ctx.now());
                List<String> mine = serialsOn(t, b, given);
                afterPost.add(() -> serials.transfer(b, null, q, mine, SerialStock.ISSUED, ctx.who(), ctx.now()));
                left = left.subtract(q);
            }
            InventoryCommand command = ctx.command("ISSUE");
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.ISSUE, a.getDemandType(), null, lines);
            afterPost.forEach(Runnable::run);
            for (StockBalance b : locked.values()) {
                unitTracker.refresh(t, b.getHuId(), ctx.who(), ctx.now());
            }
            BigDecimal stillOpen = details.findByTenantIdAndAllocationIdOrderById(t, a.getId()).stream().map(AllocationDetail::open)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            a.setStatus(stillOpen.signum() == 0 ? Allocation.Status.CONSUMED : Allocation.Status.PARTIALLY_CONSUMED);
            a.touch(ctx.who(), ctx.now());
            allocations.saveAndFlush(a);
            InventoryTransaction tx = p.transaction();
            recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0, tx.type().event(),
                    BusinessAudit.Operation.CREATE, "issue", "POSTED", Map.of("issued", StockViews.q(qty), "allocation", key), null,
                    views.posting(p, Map.of("allocationKey", key, "demandRef", a.getDemandRef(), "demandLineRef", a.getDemandLineRef(),
                            "allocationStatus", a.getStatus().name())));
            return a.getId();
        });
    }

    /** Gives reserved stock back. Returns the allocation id. */
    public CommandRunner.Result release(String tenant, String key, ReleaseRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.ALLOCATE, "release:" + key, idempotencyKey, source, key, r, ctx -> {
            Allocation a = allocation(ctx.tenantId(), key);
            requireOpen(a);
            release(ctx, a, r == null ? null : r.quantity(), r == null || r.reasonCode() == null ? "CANCELLED" : InventoryRefs.norm(r.reasonCode()),
                    r == null ? null : r.balanceId(), Allocation.Status.RELEASED);
            return a.getId();
        });
    }

    /** Releases what an allocation still reserves; the allocation becomes {@code finalStatus} once nothing is open. */
    void release(CommandRunner.Ctx ctx, Allocation a, BigDecimal quantity, String reason, Allocation.Status finalStatus) {
        release(ctx, a, quantity, reason, null, finalStatus);
    }

    /**
     * Releases what an allocation still reserves, on one balance only when {@code balanceId} is given; the allocation
     * becomes {@code finalStatus} once nothing is open on any balance.
     */
    void release(CommandRunner.Ctx ctx, Allocation a, BigDecimal quantity, String reason, Long balanceId, Allocation.Status finalStatus) {
        String t = ctx.tenantId();
        List<AllocationDetail> all = details.findByTenantIdAndAllocationIdOrderById(t, a.getId());
        List<AllocationDetail> open = all.stream().filter(d -> d.open().signum() > 0 && (balanceId == null || d.getBalanceId().equals(balanceId))).toList();
        BigDecimal openQty = open.stream().map(AllocationDetail::open).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal qty = quantity == null ? openQty : quantity;
        if (openQty.signum() == 0) {
            throw new ApiException.BusinessRule("NOTHING_RESERVED", "Allocation " + a.getAllocationKey() + " has nothing reserved"
                    + (balanceId != null ? " on balance #" + balanceId : ""));
        }
        if (qty.compareTo(openQty) > 0) {
            throw new ApiException.BusinessRule("OVER_RELEASE", "quantity: only " + StockLedger.plain(openQty) + " is still reserved");
        }
        Map<Long, StockBalance> locked = new HashMap<>();
        ledger.lock(t, open.stream().map(AllocationDetail::getBalanceId).toList()).forEach(b -> locked.put(b.getId(), b));
        List<StockLedger.Line> lines = new ArrayList<>();
        BigDecimal left = qty;
        for (int i = open.size() - 1; i >= 0 && left.signum() > 0; i--) {
            AllocationDetail d = open.get(i);
            BigDecimal q = d.open().min(left);
            lines.add(StockLedger.Line.allocated(locked.get(d.getBalanceId()), q.negate()));
            d.release(q);
            d.touch(ctx.who(), ctx.now());
            left = left.subtract(q);
        }
        InventoryCommand command = ctx.command("RELEASE_ALLOCATION");
        StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.RELEASE_ALLOCATION, reason, null, lines);
        boolean nothingLeft = all.stream().allMatch(d -> d.open().signum() == 0);
        if (nothingLeft) {
            a.setStatus(finalStatus);
        }
        a.touch(ctx.who(), ctx.now());
        allocations.saveAndFlush(a);
        recorder.recordStock(t, "ALLOCATION", a.getId(), a.getAllocationKey(), "Allocation", a.version(),
                InventoryTransaction.Type.RELEASE_ALLOCATION.event(), BusinessAudit.Operation.UPDATE,
                finalStatus == Allocation.Status.EXPIRED ? "allocations.expired" : "allocations.released", a.getStatus().name(),
                Map.of("released", StockViews.q(qty), "reason", reason, "transaction", p.transaction().getTransactionNumber()), null,
                views.posting(p, Map.of("allocationKey", a.getAllocationKey(), "demandRef", a.getDemandRef(), "demandLineRef", a.getDemandLineRef(),
                        "allocationStatus", a.getStatus().name())));
    }

    // ------------------------------------------------------------------ candidates

    /**
     * Free, allocatable stock in rotation order. Locations that are blocked or not reservable in warehouse-config
     * are skipped, so are expired lots; FEFO takes the earliest expiry first, everything else the oldest balance.
     */
    private List<StockBalance> candidates(String t, String facility, Long ownerId, String item, RemoteServices.ItemInfo info, Long onlyLot) {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Map<String, Boolean> reservable = new HashMap<>();
        InventoryRefs.Names n = views.names();
        List<StockBalance> list = new ArrayList<>();
        for (StockBalance b : balances.allocatable(t, facility, ownerId, item)) {
            if (onlyLot != null && !onlyLot.equals(b.getLotId())) {
                continue;
            }
            InventoryLot lot = n.lot(b.getLotId());
            if (lot != null && (!lot.isActive() || lot.getExpiresOn() != null && lot.getExpiresOn().isBefore(today))) {
                continue;
            }
            boolean ok = reservable.computeIfAbsent(b.getLocationRef(), loc -> {
                RemoteServices.LocationInfo li = remote.location(t, facility, loc, false, "location");
                return li.usable() && li.reservable();
            });
            if (ok) {
                list.add(b);
            }
        }
        boolean fefo = "FEFO".equalsIgnoreCase(info.rotationMethod());
        Comparator<StockBalance> order = fefo
                ? Comparator.comparing((StockBalance b) -> expiry(n.lot(b.getLotId()))).thenComparing(StockBalance::getId)
                : Comparator.comparing(StockBalance::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(StockBalance::getId);
        list.sort(order);
        return list;
    }

    private static LocalDate expiry(InventoryLot lot) {
        return lot == null || lot.getExpiresOn() == null ? LocalDate.MAX : lot.getExpiresOn();
    }

    private List<String> serialsOn(String t, StockBalance b, List<String> given) {
        if (given.isEmpty()) {
            return given;
        }
        return given.stream().filter(sn -> serialRows.findByTenantIdAndOwnerIdAndItemRefAndSerialNumber(t, b.getOwnerId(), b.getItemRef(), sn.trim())
                .map(s -> Objects.equals(s.getBalanceId(), b.getId())).orElse(false)).toList();
    }

    private Allocation allocation(String tenantId, String key) {
        return allocations.findByTenantIdAndAllocationKey(tenantId, key).orElseThrow(() -> new ApiException.NotFound("Allocation", key));
    }

    private static void requireOpen(Allocation a) {
        if (!a.getStatus().open()) {
            throw new ApiException.Conflict("ALLOCATION_CLOSED", "Allocation " + a.getAllocationKey() + " is " + a.getStatus());
        }
    }

    private static Map<String, Object> context(Allocation a, BigDecimal reserved, BigDecimal shortQty) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("allocationKey", a.getAllocationKey());
        m.put("demandType", a.getDemandType());
        m.put("demandRef", a.getDemandRef());
        m.put("demandLineRef", a.getDemandLineRef());
        m.put("requested", StockViews.q(a.getRequestedQty()));
        m.put("reserved", StockViews.q(reserved));
        m.put("short", StockViews.q(shortQty));
        m.put("allocationStatus", a.getStatus().name());
        m.put("expiresAt", a.getExpiresAt());
        return m;
    }
}
