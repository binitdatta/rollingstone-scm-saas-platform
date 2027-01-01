package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.CurrentActor;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.common.security.Roles;
import com.rollingstone.scm.inventory.common.web.PageResponse;
import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.model.StockStatus;
import com.rollingstone.scm.inventory.stock.AdjustmentApproval;
import com.rollingstone.scm.inventory.stock.AdjustmentRequest;
import com.rollingstone.scm.inventory.stock.Allocation;
import com.rollingstone.scm.inventory.stock.AllocationDetail;
import com.rollingstone.scm.inventory.stock.CountObservation;
import com.rollingstone.scm.inventory.stock.CountPlan;
import com.rollingstone.scm.inventory.stock.CountTask;
import com.rollingstone.scm.inventory.stock.CountVariance;
import com.rollingstone.scm.inventory.stock.HoldRelease;
import com.rollingstone.scm.inventory.stock.InventoryHold;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.InventoryReconciliation;
import com.rollingstone.scm.inventory.stock.InventoryReconciliationLine;
import com.rollingstone.scm.inventory.stock.InventorySnapshot;
import com.rollingstone.scm.inventory.stock.InventorySnapshotLine;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.MovementConfirmation;
import com.rollingstone.scm.inventory.stock.MovementRequest;
import com.rollingstone.scm.inventory.stock.RecallBalance;
import com.rollingstone.scm.inventory.stock.RecallCase;
import com.rollingstone.scm.inventory.stock.SerialStock;
import com.rollingstone.scm.inventory.stock.StockBalance;
import com.rollingstone.scm.inventory.tenant.TenantContext;

/**
 * Everything one can read about stock: balances, availability, what is at a location or on a unit, where a lot went,
 * the ledger, and every command record (movements, allocations, holds, adjustments, counts, recalls, snapshots,
 * reconciliations). Read-only; tenant users read their tenant, platform staff any tenant (X-Tenant-Id).
 */
@Service
@Transactional(readOnly = true)
public class StockQueries {

    private final TenantContext tenants;
    private final CurrentActor currentActor;
    private final StockViews views;
    private final InventoryRefs refs;
    private final StockBalance.Repository balances;
    private final InventoryLedger.Repository ledger;
    private final InventoryTransaction.Repository transactions;
    private final InventoryOwner.Repository owners;
    private final StockStatus.Repository statuses;
    private final InventoryLot.Repository lots;
    private final HandlingUnit.Repository units;
    private final SerialStock.Repository serials;
    private final MovementRequest.Repository movements;
    private final MovementConfirmation.Repository confirmations;
    private final Allocation.Repository allocations;
    private final AllocationDetail.Repository allocationDetails;
    private final InventoryHold.Repository holds;
    private final HoldRelease.Repository holdReleases;
    private final AdjustmentRequest.Repository adjustments;
    private final AdjustmentApproval.Repository approvals;
    private final CountPlan.Repository plans;
    private final CountTask.Repository tasks;
    private final CountObservation.Repository observations;
    private final CountVariance.Repository variances;
    private final RecallCase.Repository recalls;
    private final RecallBalance.Repository recallBalances;
    private final InventorySnapshot.Repository snapshots;
    private final InventorySnapshotLine.Repository snapshotLines;
    private final InventoryReconciliation.Repository runs;
    private final InventoryReconciliationLine.Repository runLines;

    public StockQueries(TenantContext tenants, CurrentActor currentActor, StockViews views, InventoryRefs refs, StockBalance.Repository balances,
                        InventoryLedger.Repository ledger, InventoryTransaction.Repository transactions, InventoryOwner.Repository owners,
                        StockStatus.Repository statuses, InventoryLot.Repository lots, HandlingUnit.Repository units, SerialStock.Repository serials,
                        MovementRequest.Repository movements, MovementConfirmation.Repository confirmations, Allocation.Repository allocations,
                        AllocationDetail.Repository allocationDetails, InventoryHold.Repository holds, HoldRelease.Repository holdReleases,
                        AdjustmentRequest.Repository adjustments, AdjustmentApproval.Repository approvals, CountPlan.Repository plans,
                        CountTask.Repository tasks, CountObservation.Repository observations, CountVariance.Repository variances,
                        RecallCase.Repository recalls, RecallBalance.Repository recallBalances, InventorySnapshot.Repository snapshots,
                        InventorySnapshotLine.Repository snapshotLines, InventoryReconciliation.Repository runs,
                        InventoryReconciliationLine.Repository runLines) {
        this.tenants = tenants;
        this.currentActor = currentActor;
        this.views = views;
        this.refs = refs;
        this.balances = balances;
        this.ledger = ledger;
        this.transactions = transactions;
        this.owners = owners;
        this.statuses = statuses;
        this.lots = lots;
        this.units = units;
        this.serials = serials;
        this.movements = movements;
        this.confirmations = confirmations;
        this.allocations = allocations;
        this.allocationDetails = allocationDetails;
        this.holds = holds;
        this.holdReleases = holdReleases;
        this.adjustments = adjustments;
        this.approvals = approvals;
        this.plans = plans;
        this.tasks = tasks;
        this.observations = observations;
        this.variances = variances;
        this.recalls = recalls;
        this.recallBalances = recallBalances;
        this.snapshots = snapshots;
        this.snapshotLines = snapshotLines;
        this.runs = runs;
        this.runLines = runLines;
    }

    private String tenant(String requested) {
        return tenants.read(requested).tenantId();
    }

    private static PageRequest page(int page, int size) {
        return PageRequest.of(Math.min(Math.max(page, 0), Integer.MAX_VALUE / 100), Math.min(Math.max(size, 1), 100));
    }

    private static String like(String q) {
        return q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException.BadRequest("INVALID_" + field.toUpperCase(Locale.ROOT), field + " must be one of "
                    + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }

    // ------------------------------------------------------------------ balances

    public PageResponse<Map<String, Object>> balances(String tenant, String facility, String owner, String item, String location, String lot,
                                                      String status, String lpn, boolean includeEmpty, int page, int size) {
        String t = tenant(tenant);
        Long ownerId = owner == null || owner.isBlank() ? null : owners.findByTenantIdAndOwnerCode(t, InventoryRefs.norm(owner)).map(InventoryOwner::getId).orElse(-1L);
        Long statusId = status == null || status.isBlank() ? null : statuses.findByTenantIdAndStatusCode(t, InventoryRefs.norm(status)).map(StockStatus::getId).orElse(-1L);
        Long lotId = null;
        if (lot != null && !lot.isBlank()) {
            lotId = lots.findByTenantIdAndLotCode(t, lot.trim()).stream().map(InventoryLot::getId).findFirst().orElse(-1L);
        }
        Long huId = null;
        if (lpn != null && !lpn.isBlank()) {
            huId = units.findByTenantIdAndLpn(t, lpn.trim()).stream().map(HandlingUnit::getId).findFirst().orElse(-1L);
        }
        InventoryRefs.Names n = views.names();
        return PageResponse.of(balances.search(t, InventoryRefs.norm(facility), InventoryRefs.norm(item), InventoryRefs.trim(location), ownerId,
                statusId, lotId, huId, includeEmpty, page(page, size)), b -> views.balance(b, n));
    }

    public Map<String, Object> balance(String tenant, long id) {
        String t = tenant(tenant);
        StockBalance b = balances.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Stock balance", id));
        Map<String, Object> v = views.balance(b);
        v.put("serialNumbers", serials.findByTenantIdAndBalanceIdOrderBySerialNumber(t, id).stream().map(SerialStock::getSerialNumber).toList());
        v.put("allocations", allocationDetails.findByTenantIdAndBalanceId(t, id).stream().filter(d -> d.open().signum() > 0)
                .map(d -> Map.of("allocationKey", allocations.findById(d.getAllocationId()).map(Allocation::getAllocationKey).orElse("?"),
                        "reserved", StockViews.q(d.open()))).toList());
        v.put("holds", holds.findByTenantIdAndBalanceIdAndStatusIn(t, id, List.of(InventoryHold.Status.ACTIVE, InventoryHold.Status.PARTIALLY_RELEASED))
                .stream().map(h -> Map.of("holdNumber", h.getHoldNumber(), "holdType", h.getHoldType(), "held", StockViews.q(h.remaining()))).toList());
        return v;
    }

    /** The balance's ledger, newest first: every change with the transaction that made it. */
    public PageResponse<Map<String, Object>> balanceLedger(String tenant, long id, int page, int size) {
        String t = tenant(tenant);
        StockBalance b = balances.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Stock balance", id));
        InventoryRefs.Names n = views.names();
        return PageResponse.of(ledger.findByTenantIdAndBalanceIdOrderByIdDesc(t, id, page(page, size)), l -> {
            Map<String, Object> m = views.line(l, b, n);
            InventoryTransaction tx = transactions.findById(l.getTransactionId()).orElseThrow();
            m.put("transactionNumber", tx.getTransactionNumber());
            m.put("type", tx.getTransactionType());
            m.put("reasonCode", tx.getReasonCode());
            m.put("occurredAt", tx.getOccurredAt());
            m.put("actor", tx.getActorSubject());
            return m;
        });
    }

    /**
     * How much of an item is in a facility: on hand, allocated, held, available, and how much of that is in allocatable
     * and in sellable statuses (ATP), by status and by owner. {@code owner} narrows it to one owner's stock.
     */
    public Map<String, Object> availability(String tenant, String facility, String owner, String item) {
        String t = tenant(tenant);
        String f = InventoryRefs.norm(facility);
        String i = InventoryRefs.norm(item);
        InventoryOwner o = owner == null || owner.isBlank() ? null : refs.owner(t, owner, "owner");
        List<StockBalance> rows = o == null ? balances.findByTenantIdAndFacilityRefAndItemRef(t, f, i)
                : balances.findByTenantIdAndOwnerIdAndItemRef(t, o.getId(), i);
        InventoryRefs.Names n = views.names();
        Stock total = new Stock();
        Map<String, Stock> byStatus = new TreeMap<>();
        Map<String, Stock> byOwner = new TreeMap<>();
        Map<Long, StockStatus> statusById = new LinkedHashMap<>();
        for (StockBalance b : rows) {
            if (!b.getFacilityRef().equals(f) || b.getOnHand().signum() == 0) {
                continue;
            }
            StockStatus s = statusById.computeIfAbsent(b.getStatusId(), id -> statuses.findById(id).orElseThrow());
            total.add(b, s);
            byStatus.computeIfAbsent(s.getStatusCode(), k -> new Stock()).add(b, s);
            byOwner.computeIfAbsent(n.owner(b.getOwnerId()), k -> new Stock()).add(b, s);
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("facilityCode", f);
        v.put("ownerCode", o == null ? null : o.getOwnerCode());
        v.put("itemCode", i);
        v.putAll(total.quantities());
        v.put("allocatable", StockViews.q(total.allocatable));
        v.put("sellable", StockViews.q(total.sellable));
        v.put("byStatus", byStatus.entrySet().stream().map(e -> row("statusCode", e.getKey(), e.getValue().quantities())).toList());
        v.put("byOwner", byOwner.entrySet().stream().map(e -> {
            Map<String, Object> m = row("ownerCode", e.getKey(), e.getValue().quantities());
            m.put("allocatable", StockViews.q(e.getValue().allocatable));
            m.put("sellable", StockViews.q(e.getValue().sellable));
            return m;
        }).toList());
        v.put("asOf", Instant.now());
        return v;
    }

    /** Where an item is in stock: per facility what is on hand and what an order can still reserve, the most first. */
    public Map<String, Object> availabilityByFacility(String tenant, String owner, String item) {
        String t = tenant(tenant);
        String i = InventoryRefs.norm(item);
        InventoryOwner o = owner == null || owner.isBlank() ? null : refs.owner(t, owner, "owner");
        List<StockBalance> rows = o == null ? balances.findByTenantIdAndItemRef(t, i) : balances.findByTenantIdAndOwnerIdAndItemRef(t, o.getId(), i);
        Map<String, Stock> byFacility = new TreeMap<>();
        Map<Long, StockStatus> statusById = new LinkedHashMap<>();
        for (StockBalance b : rows) {
            if (b.getOnHand().signum() != 0) {
                byFacility.computeIfAbsent(b.getFacilityRef(), k -> new Stock())
                        .add(b, statusById.computeIfAbsent(b.getStatusId(), id -> statuses.findById(id).orElseThrow()));
            }
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("itemCode", i);
        v.put("ownerCode", o == null ? null : o.getOwnerCode());
        v.put("facilities", byFacility.entrySet().stream().sorted((a, b) -> b.getValue().allocatable.compareTo(a.getValue().allocatable)).map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("facilityCode", e.getKey());
            m.put("onHand", StockViews.q(e.getValue().onHand));
            m.put("allocatable", StockViews.q(e.getValue().allocatable));
            return m;
        }).toList());
        v.put("asOf", Instant.now());
        return v;
    }

    private static Map<String, Object> row(String key, String code, Map<String, Object> quantities) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, code);
        m.putAll(quantities);
        return m;
    }

    /** A running sum of balances. */
    private static final class Stock {
        private BigDecimal onHand = BigDecimal.ZERO, allocated = BigDecimal.ZERO, held = BigDecimal.ZERO, allocatable = BigDecimal.ZERO,
                sellable = BigDecimal.ZERO;

        void add(StockBalance b, StockStatus s) {
            onHand = onHand.add(b.getOnHand());
            allocated = allocated.add(b.getAllocated());
            held = held.add(b.getHeld());
            if (s.isActive() && s.isAllocatable()) {
                allocatable = allocatable.add(b.available());
            }
            if (s.isActive() && s.isSellable()) {
                sellable = sellable.add(b.available());
            }
        }

        Map<String, Object> quantities() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("onHand", StockViews.q(onHand));
            m.put("allocated", StockViews.q(allocated));
            m.put("held", StockViews.q(held));
            m.put("available", StockViews.q(onHand.subtract(allocated).subtract(held)));
            return m;
        }
    }

    public Map<String, Object> locationContents(String tenant, String facility, String barcode) {
        String t = tenant(tenant);
        String f = InventoryRefs.norm(facility);
        InventoryRefs.Names n = views.names();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("facilityCode", f);
        v.put("locationCode", barcode);
        v.put("balances", balances.findByTenantIdAndFacilityRefAndLocationRef(t, f, barcode).stream().filter(b -> b.getOnHand().signum() > 0)
                .map(b -> views.balance(b, n)).toList());
        v.put("handlingUnits", units.findByTenantIdAndFacilityRefAndLocationRef(t, f, barcode).stream().filter(u -> u.isActive())
                .map(u -> Map.of("id", u.getId(), "lpn", u.getLpn(), "huType", u.getHuType(), "huStatus", u.getStatus())).toList());
        return v;
    }

    public Map<String, Object> unitContents(String tenant, long huId) {
        String t = tenant(tenant);
        HandlingUnit u = units.findByTenantIdAndId(t, huId).orElseThrow(() -> new ApiException.NotFound("Handling unit", huId));
        InventoryRefs.Names n = views.names();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", u.getId());
        v.put("lpn", u.getLpn());
        v.put("huType", u.getHuType());
        v.put("facilityCode", u.getFacilityRef());
        v.put("locationCode", u.getLocationRef());
        v.put("huStatus", u.getStatus());
        v.put("parentLpn", n.lpn(u.getParentId()));
        v.put("children", units.findByTenantIdAndParentId(t, u.getId()).stream().map(HandlingUnit::getLpn).toList());
        v.put("balances", balances.findByTenantIdAndHuId(t, u.getId()).stream().filter(b -> b.getOnHand().signum() > 0).map(b -> views.balance(b, n)).toList());
        return v;
    }

    /** Where a lot is now and every transaction that touched it. */
    public Map<String, Object> lotTrace(String tenant, long lotId) {
        String t = tenant(tenant);
        InventoryLot lot = lots.findByTenantIdAndId(t, lotId).orElseThrow(() -> new ApiException.NotFound("Lot", lotId));
        InventoryRefs.Names n = views.names();
        List<StockBalance> list = balances.findByTenantIdAndLotId(t, lotId);
        Set<Long> txIds = new LinkedHashSet<>();
        for (StockBalance b : list) {
            ledger.findByTenantIdAndBalanceIdOrderById(t, b.getId()).forEach(l -> txIds.add(l.getTransactionId()));
        }
        List<Map<String, Object>> txs = new ArrayList<>();
        transactions.findAllById(txIds).stream().sorted(java.util.Comparator.comparing(InventoryTransaction::getOccurredAt))
                .forEach(tx -> txs.add(Map.of("transactionNumber", tx.getTransactionNumber(), "type", tx.getTransactionType(),
                        "occurredAt", tx.getOccurredAt(), "reasonCode", String.valueOf(tx.getReasonCode()))));
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("lotId", lot.getId());
        v.put("ownerCode", n.owner(lot.getOwnerId()));
        v.put("itemCode", lot.getItemRef());
        v.put("lotCode", lot.getLotCode());
        v.put("expiresOn", lot.getExpiresOn());
        v.put("onHand", StockViews.q(list.stream().map(StockBalance::getOnHand).reduce(BigDecimal.ZERO, BigDecimal::add)));
        v.put("balances", list.stream().filter(b -> b.getOnHand().signum() > 0).map(b -> views.balance(b, n)).toList());
        v.put("recalls", recalls.search(t, null, null, page(0, 100)).stream().filter(r -> lotId == (r.getLotId() == null ? -1 : r.getLotId()))
                .map(RecallCase::getRecallNumber).toList());
        v.put("transactions", txs);
        return v;
    }

    public List<Map<String, Object>> serial(String tenant, String serialNumber) {
        String t = tenant(tenant);
        InventoryRefs.Names n = views.names();
        return serials.findByTenantIdAndSerialNumber(t, serialNumber.trim()).stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("serialNumber", s.getSerialNumber());
            m.put("ownerCode", n.owner(s.getOwnerId()));
            m.put("itemCode", s.getItemRef());
            m.put("serialStatus", s.getStatus());
            m.put("facilityCode", s.getFacilityRef());
            m.put("balance", s.getBalanceId() == null ? null : balances.findById(s.getBalanceId()).map(b -> views.balance(b, n)).orElse(null));
            m.put("updatedAt", s.getUpdatedAt());
            return m;
        }).toList();
    }

    // ------------------------------------------------------------------ transactions

    public PageResponse<Map<String, Object>> transactions(String tenant, String type, Instant from, Instant to, String q, int page, int size) {
        String t = tenant(tenant);
        String ty = type == null || type.isBlank() ? null : parse(InventoryTransaction.Type.class, type, "type").name();
        return PageResponse.of(transactions.search(t, ty, from, to, like(q), page(page, size)), tx -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", tx.getId());
            m.put("transactionNumber", tx.getTransactionNumber());
            m.put("type", tx.getTransactionType());
            m.put("reasonCode", tx.getReasonCode());
            m.put("occurredAt", tx.getOccurredAt());
            m.put("actor", tx.getActorSubject());
            m.put("lines", ledger.findByTenantIdAndTransactionIdOrderByLineNumber(t, tx.getId()).size());
            return m;
        });
    }

    public Map<String, Object> transaction(String tenant, String number) {
        String t = tenant(tenant);
        return views.transaction(transactions.findByTenantIdAndTransactionNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Transaction", number)));
    }

    public Map<String, Object> transactionById(String tenant, long id) {
        String t = tenant(tenant);
        return views.transaction(transactions.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Transaction", id)));
    }

    // ------------------------------------------------------------------ movements

    public PageResponse<Map<String, Object>> movements(String tenant, String status, String q, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(movements.search(t, parse(MovementRequest.Status.class, status, "status"), like(q), page(page, size)), this::movement);
    }

    public Map<String, Object> movement(String tenant, String number) {
        String t = tenant(tenant);
        return movement(movements.findByTenantIdAndMovementNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Movement", number)));
    }

    public Map<String, Object> movementById(String tenant, long id) {
        String t = tenant(tenant);
        return movement(movements.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Movement", id)));
    }

    private Map<String, Object> movement(MovementRequest m) {
        InventoryRefs.Names n = views.names();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", m.getId());
        v.put("movementNumber", m.getMovementNumber());
        v.put("status", m.getStatus().name());
        StockBalance src = balances.findById(m.getSourceBalanceId()).orElseThrow();
        v.put("source", views.balance(src, n));
        v.put("toLocationCode", m.getDestinationLocationRef());
        v.put("toLpn", n.lpn(m.getDestinationHuId()));
        v.put("requested", StockViews.q(m.getRequestedQty()));
        List<MovementConfirmation> cs = confirmations.findByTenantIdAndMovementIdOrderById(m.getTenantId(), m.getId());
        BigDecimal done = cs.stream().map(MovementConfirmation::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        v.put("confirmed", StockViews.q(done));
        v.put("open", StockViews.q(m.getStatus() == MovementRequest.Status.CANCELLED ? BigDecimal.ZERO : m.getRequestedQty().subtract(done)));
        v.put("confirmations", cs.stream().map(c -> Map.of("quantity", StockViews.q(c.getQuantity()), "confirmedAt", c.getConfirmedAt(),
                "transactionNumber", transactions.findById(c.getTransactionId()).map(InventoryTransaction::getTransactionNumber).orElse("?"),
                "by", String.valueOf(c.getCreatedBy()))).toList());
        v.put("taskRef", m.getTaskRef());
        v.put("createdBy", m.getCreatedBy());
        v.put("createdAt", m.getCreatedAt());
        v.put("version", m.version());
        return v;
    }

    // ------------------------------------------------------------------ allocations

    public PageResponse<Map<String, Object>> allocations(String tenant, String status, String facility, String item, String q, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(allocations.search(t, parse(Allocation.Status.class, status, "status"), InventoryRefs.norm(facility),
                InventoryRefs.norm(item), like(q), page(page, size)), a -> allocation(a, false));
    }

    public Map<String, Object> allocation(String tenant, String key) {
        String t = tenant(tenant);
        return allocation(allocations.findByTenantIdAndAllocationKey(t, key).orElseThrow(() -> new ApiException.NotFound("Allocation", key)), true);
    }

    public Map<String, Object> allocationById(String tenant, long id) {
        String t = tenant(tenant);
        return allocation(allocations.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Allocation", id)), true);
    }

    private Map<String, Object> allocation(Allocation a, boolean withLines) {
        InventoryRefs.Names n = views.names();
        List<AllocationDetail> ds = allocationDetails.findByTenantIdAndAllocationIdOrderById(a.getTenantId(), a.getId());
        BigDecimal reserved = BigDecimal.ZERO, consumed = BigDecimal.ZERO, released = BigDecimal.ZERO;
        for (AllocationDetail d : ds) {
            reserved = reserved.add(d.getReservedQty());
            consumed = consumed.add(d.getConsumedQty());
            released = released.add(d.getReleasedQty());
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", a.getId());
        v.put("allocationKey", a.getAllocationKey());
        v.put("status", a.getStatus().name());
        v.put("facilityCode", a.getFacilityRef());
        v.put("ownerCode", n.owner(a.getOwnerId()));
        v.put("itemCode", a.getItemRef());
        v.put("demandType", a.getDemandType());
        v.put("demandRef", a.getDemandRef());
        v.put("demandLineRef", a.getDemandLineRef());
        v.put("requested", StockViews.q(a.getRequestedQty()));
        v.put("reserved", StockViews.q(reserved));
        v.put("short", StockViews.q(a.getRequestedQty().subtract(reserved)));
        v.put("issued", StockViews.q(consumed));
        v.put("released", StockViews.q(released));
        v.put("open", StockViews.q(reserved.subtract(consumed).subtract(released)));
        v.put("expiresAt", a.getExpiresAt());
        v.put("createdAt", a.getCreatedAt());
        v.put("createdBy", a.getCreatedBy());
        if (withLines) {
            v.put("lines", ds.stream().map(d -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("balance", balances.findById(d.getBalanceId()).map(b -> views.balance(b, n)).orElse(null));
                m.put("reserved", StockViews.q(d.getReservedQty()));
                m.put("issued", StockViews.q(d.getConsumedQty()));
                m.put("released", StockViews.q(d.getReleasedQty()));
                m.put("open", StockViews.q(d.open()));
                m.put("serialized", serials.countByTenantIdAndBalanceId(a.getTenantId(), d.getBalanceId()) > 0);
                return m;
            }).toList());
        }
        v.put("version", a.version());
        return v;
    }

    // ------------------------------------------------------------------ holds

    public PageResponse<Map<String, Object>> holds(String tenant, String status, String type, String q, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(holds.search(t, parse(InventoryHold.Status.class, status, "status"), InventoryRefs.norm(type), like(q),
                page(page, size)), h -> hold(h, false));
    }

    public Map<String, Object> hold(String tenant, String number) {
        String t = tenant(tenant);
        return hold(holds.findByTenantIdAndHoldNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Hold", number)), true);
    }

    public Map<String, Object> holdById(String tenant, long id) {
        String t = tenant(tenant);
        return hold(holds.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Hold", id)), true);
    }

    private Map<String, Object> hold(InventoryHold h, boolean withReleases) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", h.getId());
        v.put("holdNumber", h.getHoldNumber());
        v.put("holdType", h.getHoldType());
        v.put("reasonCode", h.getReasonCode());
        v.put("status", h.getStatus().name());
        v.put("quantity", StockViews.q(h.getQuantity()));
        v.put("released", StockViews.q(h.getReleasedQty()));
        v.put("remaining", StockViews.q(h.remaining()));
        v.put("expiresAt", h.getExpiresAt());
        v.put("needsSecondPerson", h.needsSecondPerson());
        v.put("balance", balances.findById(h.getBalanceId()).map(views::balance).orElse(null));
        v.put("createdBy", h.getCreatedBy());
        v.put("createdAt", h.getCreatedAt());
        if (withReleases) {
            v.put("releases", holdReleases.findByTenantIdAndHoldIdOrderById(h.getTenantId(), h.getId()).stream().map(r -> Map.of(
                    "quantity", StockViews.q(r.getQuantity()), "reasonCode", r.getReasonCode(), "by", String.valueOf(r.getApprovedBy()),
                    "at", r.getCreatedAt(),
                    "transactionNumber", transactions.findById(r.getTransactionId()).map(InventoryTransaction::getTransactionNumber).orElse("?"))).toList());
        }
        v.put("version", h.version());
        return v;
    }

    // ------------------------------------------------------------------ adjustments

    public PageResponse<Map<String, Object>> adjustments(String tenant, String status, String q, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(adjustments.search(t, parse(AdjustmentRequest.Status.class, status, "status"), like(q), page(page, size)), this::adjustment);
    }

    public Map<String, Object> adjustment(String tenant, String number) {
        String t = tenant(tenant);
        return adjustment(adjustments.findByTenantIdAndAdjustmentNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Adjustment", number)));
    }

    public Map<String, Object> adjustmentById(String tenant, long id) {
        String t = tenant(tenant);
        return adjustment(adjustments.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Adjustment", id)));
    }

    private Map<String, Object> adjustment(AdjustmentRequest a) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", a.getId());
        v.put("adjustmentNumber", a.getAdjustmentNumber());
        v.put("status", a.getStatus().name());
        v.put("quantityDelta", StockViews.q(a.getQuantityDelta()));
        v.put("reasonCode", a.getReasonCode());
        v.put("requestedBy", a.getRequestedBy());
        v.put("requestedAt", a.getCreatedAt());
        v.put("mine", currentActor.get().wrote(a.getRequestedBy()));
        v.put("balance", balances.findById(a.getBalanceId()).map(views::balance).orElse(null));
        v.put("decisions", approvals.findByTenantIdAndAdjustmentIdOrderById(a.getTenantId(), a.getId()).stream()
                .map(d -> Map.of("decision", d.getDecision(), "by", d.getApproverSubject(), "at", d.getDecidedAt())).toList());
        v.put("version", a.version());
        return v;
    }

    // ------------------------------------------------------------------ counts

    public PageResponse<Map<String, Object>> countPlans(String tenant, String status, String q, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(plans.search(t, parse(CountPlan.Status.class, status, "status"), like(q), page(page, size)), p -> countPlan(p, false));
    }

    public Map<String, Object> countPlan(String tenant, String number) {
        String t = tenant(tenant);
        return countPlan(plans.findByTenantIdAndPlanNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Count plan", number)), true);
    }

    public Map<String, Object> countPlanById(String tenant, long id) {
        String t = tenant(tenant);
        return countPlan(plans.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Count plan", id)), true);
    }

    public Map<String, Object> countPlanForTask(String tenant, long taskId) {
        String t = tenant(tenant);
        CountTask task = tasks.findByTenantIdAndId(t, taskId).orElseThrow(() -> new ApiException.NotFound("Count task", taskId));
        return countPlan(plans.findById(task.getPlanId()).orElseThrow(), true);
    }

    public Map<String, Object> countPlanForVariance(String tenant, long varianceId) {
        String t = tenant(tenant);
        CountVariance v = variances.findByTenantIdAndId(t, varianceId).orElseThrow(() -> new ApiException.NotFound("Count variance", varianceId));
        CountObservation o = observations.findById(v.getObservationId()).orElseThrow();
        return countPlanForTask(tenant, o.getCountTaskId());
    }

    /**
     * BLIND counts hide the system quantity from people who count but do not supervise. The AI employee that reviews
     * differences, and the service that keeps its cases, see it: they never count.
     */
    private boolean hidden(CountPlan p) {
        Actor a = currentActor.get();
        return p.blind() && p.getStatus() != CountPlan.Status.CLOSED && !Permission.SUPERVISE.allows(a)
                && !a.hasRole(Roles.AI_AGENT) && !a.hasRole(Roles.AI_WORK_DISPATCHER);
    }

    public PageResponse<Map<String, Object>> countVariances(String tenant, String status, String facility, String item, Instant since, int page, int size) {
        String t = tenant(tenant);
        InventoryRefs.Names n = views.names();
        return PageResponse.of(variances.search(t, parse(CountVariance.Status.class, status, "status"), InventoryRefs.norm(facility),
                InventoryRefs.norm(item), since, page(page, size)), v -> variance(v, n));
    }

    /**
     * One difference with what a person needs to judge it: the stock now, what moved since the count, earlier rounds, the
     * other differences of the same item in the same count (goods put away in the wrong place show as + here and - there),
     * and the balance's latest movements.
     */
    public Map<String, Object> countVariance(String tenant, long id) {
        String t = tenant(tenant);
        CountVariance v = variances.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Count variance", id));
        InventoryRefs.Names n = views.names();
        Map<String, Object> m = variance(v, n);
        CountObservation o = observations.findById(v.getObservationId()).orElseThrow();
        CountTask task = tasks.findById(o.getCountTaskId()).orElseThrow();
        CountPlan p = plans.findById(task.getPlanId()).orElseThrow();
        StockBalance b = balances.findById(o.getBalanceId()).orElseThrow();
        boolean hide = hidden(p);
        boolean corrected = ledger.countAdjustedSince(t, b.getId(), o.getCountedAt()) > 0;
        boolean open = v.getStatus() == CountVariance.Status.OPEN;
        m.put("canAccept", open && !corrected);
        m.put("canRecount", open && p.getStatus() == CountPlan.Status.RELEASED);
        m.put("correctedSinceCount", corrected);
        if (hide) {
            m.put("systemQuantitiesHidden", true);
            return m;
        }
        m.put("stockNow", views.balance(b, n));
        m.put("movedSinceCount", StockViews.q(b.getOnHand().subtract(v.getSystemQty())));
        m.put("adjustmentPending", adjustments.findByTenantIdAndBalanceIdAndStatus(t, b.getId(), AdjustmentRequest.Status.PENDING_APPROVAL).stream()
                .map(AdjustmentRequest::getAdjustmentNumber).findFirst().orElse(null));
        List<Map<String, Object>> rounds = new ArrayList<>();
        List<Map<String, Object>> sameItem = new ArrayList<>();
        for (CountTask k : tasks.findByTenantIdAndPlanIdOrderById(t, p.getId())) {
            for (CountObservation x : observations.findByTenantIdAndCountTaskIdOrderById(t, k.getId())) {
                if (x.getId().equals(o.getId()) || !x.getItemRef().equals(o.getItemRef())) {
                    continue;
                }
                CountVariance vx = variances.findByTenantIdAndObservationId(t, x.getId()).orElse(null);
                if (vx == null) {
                    continue;
                }
                Map<String, Object> r = new LinkedHashMap<>();
                StockBalance bx = balances.findById(x.getBalanceId()).orElseThrow();
                r.put("locationCode", k.getLocationRef());
                r.put("lotCode", n.lotCode(bx.getLotId()));
                r.put("round", x.getCountRound());
                r.put("systemQty", StockViews.q(vx.getSystemQty()));
                r.put("counted", StockViews.q(vx.getObservedQty()));
                r.put("variance", StockViews.q(vx.getVarianceQty()));
                r.put("status", vx.getStatus().name());
                (x.getBalanceId().equals(o.getBalanceId()) ? rounds : sameItem).add(r);
            }
        }
        m.put("otherRounds", rounds);
        m.put("sameItemInThisCount", sameItem);
        m.put("lastMovements", ledger.findByTenantIdAndBalanceIdOrderByIdDesc(t, b.getId(), PageRequest.of(0, 12)).stream().map(l -> {
            InventoryTransaction x = transactions.findById(l.getTransactionId()).orElseThrow();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("transactionNumber", x.getTransactionNumber());
            r.put("type", x.getTransactionType());
            r.put("reasonCode", x.getReasonCode());
            r.put("occurredAt", x.getOccurredAt());
            r.put("afterTheCount", x.getOccurredAt().isAfter(o.getCountedAt()));
            r.put("changeOnHand", StockViews.q(l.getDeltaOnHand()));
            r.put("onHandAfter", StockViews.q(l.getAfterOnHand()));
            return r;
        }).toList());
        return m;
    }

    private Map<String, Object> variance(CountVariance v, InventoryRefs.Names n) {
        CountObservation o = observations.findById(v.getObservationId()).orElseThrow();
        CountTask task = tasks.findById(o.getCountTaskId()).orElseThrow();
        CountPlan p = plans.findById(task.getPlanId()).orElseThrow();
        StockBalance b = balances.findById(o.getBalanceId()).orElseThrow();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("varianceId", v.getId());
        m.put("status", v.getStatus().name());
        m.put("planNumber", p.getPlanNumber());
        m.put("planStatus", p.getStatus().name());
        m.put("countType", p.getCountType());
        m.put("facilityCode", p.getFacilityRef());
        m.put("locationCode", task.getLocationRef());
        m.put("ownerCode", n.owner(o.getOwnerId()));
        m.put("itemCode", o.getItemRef());
        m.put("lotCode", n.lotCode(b.getLotId()));
        m.put("lpn", n.lpn(b.getHuId()));
        m.put("statusCode", n.status(b.getStatusId()));
        m.put("uom", b.getBaseUom());
        m.put("round", o.getCountRound());
        m.put("counted", StockViews.q(o.getObservedQty()));
        if (!hidden(p)) {
            m.put("systemQty", StockViews.q(v.getSystemQty()));
            m.put("variance", StockViews.q(v.getVarianceQty()));
        }
        m.put("countedBy", o.getCountedBy());
        m.put("countedAt", o.getCountedAt());
        AdjustmentRequest a = v.getAdjustmentId() == null ? null : adjustments.findById(v.getAdjustmentId()).orElse(null);
        m.put("adjustmentNumber", a == null ? null : a.getAdjustmentNumber());
        m.put("adjustmentStatus", a == null ? null : a.getStatus().name());
        return m;
    }

    private Map<String, Object> countPlan(CountPlan p, boolean withTasks) {
        boolean hide = hidden(p);
        InventoryRefs.Names n = views.names();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", p.getId());
        v.put("planNumber", p.getPlanNumber());
        v.put("facilityCode", p.getFacilityRef());
        v.put("countType", p.getCountType());
        v.put("status", p.getStatus().name());
        v.put("scheduledAt", p.getScheduledAt());
        v.put("createdBy", p.getCreatedBy());
        List<CountTask> ts = tasks.findByTenantIdAndPlanIdOrderById(p.getTenantId(), p.getId());
        v.put("tasks", ts.size());
        v.put("counted", ts.stream().filter(x -> x.getStatus() == CountTask.Status.COUNTED).count());
        if (withTasks) {
            List<Map<String, Object>> list = new ArrayList<>();
            int openVariances = 0;
            for (CountTask task : ts) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("taskId", task.getId());
                m.put("locationCode", task.getLocationRef());
                m.put("itemCode", task.getItemRef());
                m.put("status", task.getStatus().name());
                List<Map<String, Object>> obs = new ArrayList<>();
                for (CountObservation o : observations.findByTenantIdAndCountTaskIdOrderById(p.getTenantId(), task.getId())) {
                    Map<String, Object> om = new LinkedHashMap<>();
                    StockBalance b = balances.findById(o.getBalanceId()).orElseThrow();
                    om.put("observationId", o.getId());
                    om.put("round", o.getCountRound());
                    om.put("ownerCode", n.owner(o.getOwnerId()));
                    om.put("itemCode", o.getItemRef());
                    om.put("lotCode", n.lotCode(b.getLotId()));
                    om.put("lpn", n.lpn(b.getHuId()));
                    om.put("statusCode", n.status(b.getStatusId()));
                    om.put("counted", StockViews.q(o.getObservedQty()));
                    om.put("countedBy", o.getCountedBy());
                    om.put("countedAt", o.getCountedAt());
                    variances.findByTenantIdAndObservationId(p.getTenantId(), o.getId()).ifPresent(vr -> {
                        om.put("varianceId", vr.getId());
                        om.put("varianceStatus", vr.getStatus().name());
                        if (!hide) {
                            om.put("systemQty", StockViews.q(vr.getSystemQty()));
                            om.put("variance", StockViews.q(vr.getVarianceQty()));
                        }
                        om.put("adjustmentNumber", vr.getAdjustmentId() == null ? null
                                : adjustments.findById(vr.getAdjustmentId()).map(AdjustmentRequest::getAdjustmentNumber).orElse(null));
                    });
                    if ("OPEN".equals(om.get("varianceStatus"))) {
                        openVariances++;
                    }
                    obs.add(om);
                }
                m.put("observations", obs);
                list.add(m);
            }
            v.put("openVariances", openVariances);
            v.put("taskList", list);
            v.put("systemQuantitiesHidden", hide);
        }
        v.put("version", p.version());
        return v;
    }

    // ------------------------------------------------------------------ recalls, snapshots, reconciliations

    public PageResponse<Map<String, Object>> recalls(String tenant, String status, String q, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(recalls.search(t, parse(RecallCase.Status.class, status, "status"), like(q), page(page, size)), r -> recall(r, false));
    }

    public Map<String, Object> recall(String tenant, String number) {
        String t = tenant(tenant);
        return recall(recalls.findByTenantIdAndRecallNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Recall", number)), true);
    }

    public Map<String, Object> recallById(String tenant, long id) {
        String t = tenant(tenant);
        return recall(recalls.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Recall", id)), true);
    }

    private Map<String, Object> recall(RecallCase r, boolean withLines) {
        InventoryRefs.Names n = views.names();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", r.getId());
        v.put("recallNumber", r.getRecallNumber());
        v.put("status", r.getStatus().name());
        v.put("ownerCode", n.owner(r.getOwnerId()));
        v.put("itemCode", r.getItemRef());
        v.put("lotCode", n.lotCode(r.getLotId()));
        v.put("initiatedAt", r.getInitiatedAt());
        v.put("createdBy", r.getCreatedBy());
        List<RecallBalance> rbs = recallBalances.findByTenantIdAndRecallIdOrderById(r.getTenantId(), r.getId());
        v.put("held", StockViews.q(rbs.stream().map(RecallBalance::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add)));
        if (withLines) {
            v.put("lines", rbs.stream().map(rb -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("balance", balances.findById(rb.getBalanceId()).map(b -> views.balance(b, n)).orElse(null));
                m.put("held", StockViews.q(rb.getQuantity()));
                holds.findById(rb.getHoldId()).ifPresent(h -> {
                    m.put("holdNumber", h.getHoldNumber());
                    m.put("holdStatus", h.getStatus().name());
                });
                return m;
            }).toList());
        }
        v.put("version", r.version());
        return v;
    }

    public PageResponse<Map<String, Object>> snapshots(String tenant, String facility, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(snapshots.search(t, InventoryRefs.norm(facility), page(page, size)), s -> snapshot(s, false));
    }

    public Map<String, Object> snapshot(String tenant, long id) {
        String t = tenant(tenant);
        return snapshot(snapshots.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Snapshot", id)), true);
    }

    private Map<String, Object> snapshot(InventorySnapshot s, boolean withLines) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", s.getId());
        v.put("facilityCode", s.getFacilityRef());
        v.put("snapshotAt", s.getSnapshotAt());
        v.put("status", s.getStatus().name());
        v.put("createdBy", s.getCreatedBy());
        v.put("lines", snapshotLines.countByTenantIdAndSnapshotId(s.getTenantId(), s.getId()));
        if (withLines) {
            InventoryRefs.Names n = views.names();
            v.put("balances", snapshotLines.findByTenantIdAndSnapshotIdOrderById(s.getTenantId(), s.getId()).stream().map(l -> {
                StockBalance b = balances.findById(l.getBalanceId()).orElseThrow();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("balanceId", b.getId());
                m.put("ownerCode", n.owner(b.getOwnerId()));
                m.put("itemCode", b.getItemRef());
                m.put("locationCode", b.getLocationRef());
                m.put("lotCode", n.lotCode(b.getLotId()));
                m.put("lpn", n.lpn(b.getHuId()));
                m.put("statusCode", n.status(b.getStatusId()));
                m.put("onHand", StockViews.q(l.getOnHand()));
                m.put("allocated", StockViews.q(l.getAllocated()));
                m.put("held", StockViews.q(l.getHeld()));
                return m;
            }).toList());
        }
        return v;
    }

    public PageResponse<Map<String, Object>> reconciliations(String tenant, String status, int page, int size) {
        String t = tenant(tenant);
        return PageResponse.of(runs.search(t, parse(InventoryReconciliation.Status.class, status, "status"), page(page, size)), r -> reconciliation(r, false));
    }

    public Map<String, Object> reconciliation(String tenant, String number) {
        String t = tenant(tenant);
        return reconciliation(runs.findByTenantIdAndRunNumber(t, number.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Reconciliation", number)), true);
    }

    public Map<String, Object> reconciliationById(String tenant, long id) {
        String t = tenant(tenant);
        return reconciliation(runs.findByTenantIdAndId(t, id).orElseThrow(() -> new ApiException.NotFound("Reconciliation", id)), true);
    }

    private Map<String, Object> reconciliation(InventoryReconciliation r, boolean withLines) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", r.getId());
        v.put("runNumber", r.getRunNumber());
        v.put("facilityCode", r.getFacilityRef());
        v.put("sourceSystem", r.getSourceSystem());
        v.put("status", r.getStatus().name());
        v.put("startedAt", r.getStartedAt());
        v.put("finishedAt", r.getFinishedAt());
        v.put("createdBy", r.getCreatedBy());
        List<InventoryReconciliationLine> ls = runLines.findByTenantIdAndRunIdOrderById(r.getTenantId(), r.getId());
        v.put("lineCount", ls.size());
        v.put("mismatched", ls.stream().filter(l -> InventoryReconciliationLine.MISMATCHED.equals(l.getStatus())).count());
        if (withLines) {
            InventoryRefs.Names n = views.names();
            v.put("lines", ls.stream().map(l -> Map.of("lineId", l.getId(), "ownerCode", n.owner(l.getOwnerId()), "itemCode", l.getItemRef(),
                    "local", StockViews.q(l.getLocalQty()), "external", StockViews.q(l.getExternalQty()),
                    "difference", StockViews.q(l.getExternalQty().subtract(l.getLocalQty())), "status", l.getStatus())).toList());
        }
        return v;
    }

    // ------------------------------------------------------------------ dashboard

    public Map<String, Object> dashboard(String tenant) {
        String t = tenant(tenant);
        Map<String, Object> v = new LinkedHashMap<>();
        Object[] totals = balances.totals(t).getFirst();
        v.put("balancesWithStock", balances.countWithStock(t));
        v.put("onHand", StockViews.q((BigDecimal) totals[0]));
        v.put("allocated", StockViews.q((BigDecimal) totals[1]));
        v.put("held", StockViews.q((BigDecimal) totals[2]));
        v.put("openMovements", movements.countByTenantIdAndStatusIn(t, List.of(MovementRequest.Status.OPEN, MovementRequest.Status.PARTIALLY_CONFIRMED)));
        v.put("openAllocations", allocations.countByTenantIdAndStatusIn(t, List.of(Allocation.Status.ALLOCATED, Allocation.Status.PARTIALLY_ALLOCATED,
                Allocation.Status.PARTIALLY_CONSUMED)));
        v.put("activeHolds", holds.countByTenantIdAndStatusIn(t, List.of(InventoryHold.Status.ACTIVE, InventoryHold.Status.PARTIALLY_RELEASED)));
        v.put("pendingAdjustments", adjustments.countByTenantIdAndStatus(t, AdjustmentRequest.Status.PENDING_APPROVAL));
        v.put("activeCounts", plans.countByTenantIdAndStatusIn(t, List.of(CountPlan.Status.PLANNED, CountPlan.Status.RELEASED)));
        v.put("openRecalls", recalls.countByTenantIdAndStatus(t, RecallCase.Status.OPEN));
        return v;
    }
}
