package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.ConfirmRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.MoveRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.MoveUnitRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.MovementConfirmation;
import com.rollingstone.scm.inventory.stock.MovementRequest;
import com.rollingstone.scm.inventory.stock.SerialStock;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Moving stock inside a facility. A movement is requested (from a balance to a location, optionally onto a unit) and
 * confirmed when the stock arrives - in one go, in parts, or straight away ({@code confirm: true}). Only free stock
 * moves: allocated or held quantity stays where it is reserved or blocked. A whole handling unit moves with
 * everything on it (and on the units on it) in one HU_MOVE transaction, provided none of it is reserved or held.
 */
@Service
public class MovementService {

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final RemoteServices remote;
    private final InventoryRefs refs;
    private final SerialRules serials;
    private final UnitTracker unitTracker;
    private final Numbers numbers;
    private final MovementRequest.Repository movements;
    private final MovementConfirmation.Repository confirmations;
    private final StockBalance.Repository balances;
    private final HandlingUnit.Repository units;
    private final SerialStock.Repository serialRows;
    private final ChangeRecorder recorder;

    public MovementService(CommandRunner runner, StockLedger ledger, StockViews views, RemoteServices remote, InventoryRefs refs,
                           SerialRules serials, UnitTracker unitTracker, Numbers numbers, MovementRequest.Repository movements,
                           MovementConfirmation.Repository confirmations, StockBalance.Repository balances, HandlingUnit.Repository units,
                           SerialStock.Repository serialRows, ChangeRecorder recorder) {
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.remote = remote;
        this.refs = refs;
        this.serials = serials;
        this.unitTracker = unitTracker;
        this.numbers = numbers;
        this.movements = movements;
        this.confirmations = confirmations;
        this.balances = balances;
        this.units = units;
        this.serialRows = serialRows;
        this.recorder = recorder;
    }

    /** Creates the movement (and confirms it at once with {@code confirm: true}). Returns the movement's id. */
    public CommandRunner.Result request(String tenant, MoveRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HANDLE_STOCK, "move", idempotencyKey, source, r.taskRef(), r, ctx -> {
            String t = ctx.tenantId();
            StockBalance src = ledger.lock(t, r.balanceId());
            requireFree(src, r.quantity());
            RemoteServices.LocationInfo loc = remote.location(t, src.getFacilityRef(), r.toLocationCode().trim(), true, "toLocationCode");
            HandlingUnit toUnit = destinationUnit(t, src, loc.barcode(), r.toLpn());
            Long toHu = toUnit == null ? null : toUnit.getId();
            if (loc.barcode().equals(src.getLocationRef()) && java.util.Objects.equals(toHu, src.getHuId())) {
                throw new ApiException.BusinessRule("SAME_PLACE", "toLocationCode: the stock is already at " + loc.barcode()
                        + (toHu == null ? "" : " on " + toUnit.getLpn()));
            }
            views.checkMixing(t, loc, src.getFacilityRef(), src.getItemRef(), src.getLotId(), "toLocationCode");
            MovementRequest m = new MovementRequest(t, numbers.next("MOV"), src.getId(), loc.barcode(), toHu, r.quantity(),
                    InventoryRefs.trim(r.taskRef()));
            m.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            movements.saveAndFlush(m);
            recordMovement(ctx, m, "MovementRequested", BusinessAudit.Operation.CREATE, "movements.requested", null);
            if (Boolean.TRUE.equals(r.confirm())) {
                confirmNow(ctx, m, r.quantity(), r.serialNumbers());
            }
            return m.getId();
        });
    }

    /** The stock arrived (all or part of it). Returns the movement's id. */
    public CommandRunner.Result confirm(String tenant, String number, ConfirmRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HANDLE_STOCK, "move-confirm:" + number, idempotencyKey, source, number, r, ctx -> {
            MovementRequest m = movement(ctx.tenantId(), number);
            BigDecimal open = open(m);
            confirmNow(ctx, m, r == null || r.quantity() == null ? open : r.quantity(), r == null ? null : r.serialNumbers());
            return m.getId();
        });
    }

    public long cancel(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.HANDLE_STOCK, number, comment, ctx -> {
            MovementRequest m = movement(ctx.tenantId(), number);
            if (m.getStatus() != MovementRequest.Status.OPEN && m.getStatus() != MovementRequest.Status.PARTIALLY_CONFIRMED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Movement " + number + " is " + m.getStatus() + " and cannot be cancelled");
            }
            m.setStatus(MovementRequest.Status.CANCELLED);
            m.touch(ctx.who(), ctx.now());
            movements.saveAndFlush(m);
            recordMovement(ctx, m, "MovementCancelled", BusinessAudit.Operation.UPDATE, "movements.cancelled", comment);
            return m.getId();
        });
    }

    private void confirmNow(CommandRunner.Ctx ctx, MovementRequest m, BigDecimal qty, List<String> serialNumbers) {
        if (m.getStatus() != MovementRequest.Status.OPEN && m.getStatus() != MovementRequest.Status.PARTIALLY_CONFIRMED) {
            throw new ApiException.Conflict("INVALID_TRANSITION", "Movement " + m.getMovementNumber() + " is " + m.getStatus());
        }
        BigDecimal open = open(m);
        if (qty.compareTo(open) > 0) {
            throw new ApiException.BusinessRule("OVER_CONFIRMATION", "quantity: only " + StockLedger.plain(open) + " of movement "
                    + m.getMovementNumber() + " is still open");
        }
        String t = ctx.tenantId();
        StockBalance srcPeek = balances.findById(m.getSourceBalanceId()).orElseThrow();
        StockKey dstKey = key(srcPeek).at(m.getDestinationLocationRef(), m.getDestinationHuId());
        Long dstId = ledger.balanceId(t, dstKey, srcPeek.getBaseUom());
        List<StockBalance> locked = ledger.lock(t, List.of(srcPeek.getId(), dstId));
        StockBalance src = locked.stream().filter(b -> b.getId().equals(srcPeek.getId())).findFirst().orElseThrow();
        StockBalance dst = locked.stream().filter(b -> b.getId().equals(dstId)).findFirst().orElseThrow();
        requireFree(src, qty);
        InventoryCommand command = ctx.command("MOVE");
        StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.MOVE, "MOVE", null,
                List.of(StockLedger.Line.onHand(src, qty.negate()), StockLedger.Line.onHand(dst, qty)));
        serials.transfer(src, dst, qty, serialNumbers, null, ctx.who(), ctx.now());
        MovementConfirmation c = new MovementConfirmation(t, m.getId(), p.transaction().getId(), qty, ctx.now());
        c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        confirmations.save(c);
        m.setStatus(open.compareTo(qty) == 0 ? MovementRequest.Status.COMPLETED : MovementRequest.Status.PARTIALLY_CONFIRMED);
        m.touch(ctx.who(), ctx.now());
        movements.saveAndFlush(m);
        unitTracker.refresh(t, src.getHuId(), ctx.who(), ctx.now());
        unitTracker.refresh(t, dst.getHuId(), ctx.who(), ctx.now());
        InventoryTransaction tx = p.transaction();
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("movementNumber", m.getMovementNumber());
        context.put("movementStatus", m.getStatus().name());
        context.put("taskRef", m.getTaskRef());
        recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0, tx.type().event(),
                BusinessAudit.Operation.CREATE, "move", "POSTED", Map.of("moved", StockViews.q(qty), "movement", m.getMovementNumber()), null,
                views.posting(p, context));
    }

    /** Moves a handling unit, the units on it and all their stock to another location. Returns the HU_MOVE transaction id, or the unit id if it was empty. */
    public CommandRunner.Result moveUnit(String tenant, long huId, MoveUnitRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.HANDLE_STOCK, "move-unit:" + huId, idempotencyKey, source, "HU " + huId, r, ctx -> {
            String t = ctx.tenantId();
            HandlingUnit hu = units.findByTenantIdAndId(t, huId).orElseThrow(() -> new ApiException.NotFound("Handling unit", huId));
            if (!hu.isActive()) {
                throw new ApiException.BusinessRule("HANDLING_UNIT_NOT_ACTIVE", "Handling unit " + hu.getLpn() + " is " + hu.getLifecycleStatus());
            }
            RemoteServices.LocationInfo loc = remote.location(t, hu.getFacilityRef(), r.toLocationCode().trim(), true, "toLocationCode");
            if (loc.barcode().equals(hu.getLocationRef())) {
                throw new ApiException.BusinessRule("SAME_PLACE", "toLocationCode: unit " + hu.getLpn() + " is already at " + loc.barcode());
            }
            List<HandlingUnit> tree = tree(t, hu);
            List<StockBalance> stock = new ArrayList<>();
            for (HandlingUnit u : tree) {
                balances.findByTenantIdAndHuId(t, u.getId()).stream().filter(b -> b.getOnHand().signum() > 0).forEach(stock::add);
            }
            String from = hu.getLocationRef();
            for (HandlingUnit u : tree) {
                u.setLocationRef(loc.barcode());
                u.touch(ctx.who(), ctx.now());
            }
            if (stock.isEmpty()) {
                units.saveAllAndFlush(tree);
                recorder.recordStock(t, "HANDLING_UNIT", hu.getId(), String.valueOf(hu.getId()), "HandlingUnit", hu.version(),
                        "HandlingUnitMoved", BusinessAudit.Operation.UPDATE, "handling-units.moved", hu.getStatus(),
                        Map.of("locationCode", Map.of("from", String.valueOf(from), "to", loc.barcode())), "empty unit, no stock moved",
                        Map.of("lpn", hu.getLpn(), "from", String.valueOf(from), "to", loc.barcode()));
                return hu.getId();
            }
            for (StockBalance b : stock) {
                views.checkMixing(t, loc, b.getFacilityRef(), b.getItemRef(), b.getLotId(), "toLocationCode");
            }
            List<Long> ids = new ArrayList<>();
            Map<Long, Long> target = new LinkedHashMap<>();
            for (StockBalance b : stock) {
                Long dst = ledger.balanceId(t, key(b).at(loc.barcode(), b.getHuId()), b.getBaseUom());
                target.put(b.getId(), dst);
                ids.add(b.getId());
                ids.add(dst);
            }
            Map<Long, StockBalance> locked = new LinkedHashMap<>();
            ledger.lock(t, ids).forEach(b -> locked.put(b.getId(), b));
            List<StockLedger.Line> lines = new ArrayList<>();
            for (StockBalance b0 : stock) {
                StockBalance b = locked.get(b0.getId());
                if (b.getAllocated().signum() > 0 || b.getHeld().signum() > 0) {
                    throw new ApiException.BusinessRule("HU_HAS_RESERVED_STOCK", "Unit " + hu.getLpn() + " carries reserved or held stock (balance #"
                            + b.getId() + ": allocated " + StockLedger.plain(b.getAllocated()) + ", held " + StockLedger.plain(b.getHeld())
                            + "); release it or move the free stock instead");
                }
                lines.add(StockLedger.Line.onHand(b, b.getOnHand().negate()));
                lines.add(StockLedger.Line.onHand(locked.get(target.get(b.getId())), b.getOnHand()));
            }
            InventoryCommand command = ctx.command("HU_MOVE");
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.HU_MOVE, "HU_MOVE", null, lines);
            for (StockBalance b0 : stock) {
                StockBalance dst = locked.get(target.get(b0.getId()));
                for (SerialStock s : serialRows.findByTenantIdAndBalanceIdOrderBySerialNumber(t, b0.getId())) {
                    s.place(dst);
                    s.touch(ctx.who(), ctx.now());
                }
            }
            units.saveAllAndFlush(tree);
            InventoryTransaction tx = p.transaction();
            recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0, tx.type().event(),
                    BusinessAudit.Operation.CREATE, "move-unit", "POSTED", Map.of("lpn", hu.getLpn(), "from", String.valueOf(from), "to", loc.barcode()),
                    null, views.posting(p, Map.of("lpn", hu.getLpn(), "from", String.valueOf(from), "to", loc.barcode(), "units", tree.size())));
            return tx.getId();
        });
    }

    // ------------------------------------------------------------------ helpers

    public static StockKey key(StockBalance b) {
        return new StockKey(b.getFacilityRef(), b.getOwnerId(), b.getItemRef(), b.getLocationRef(), b.getHuId(), b.getLotId(), b.getStatusId());
    }

    static void requireFree(StockBalance b, BigDecimal qty) {
        if (qty.compareTo(b.available()) > 0) {
            throw new ApiException.BusinessRule("INSUFFICIENT_AVAILABLE", "quantity: balance #" + b.getId() + " has " + StockLedger.plain(b.available())
                    + " available (on hand " + StockLedger.plain(b.getOnHand()) + ", allocated " + StockLedger.plain(b.getAllocated()) + ", held "
                    + StockLedger.plain(b.getHeld()) + "); " + StockLedger.plain(qty) + " requested");
        }
    }

    private HandlingUnit destinationUnit(String t, StockBalance src, String location, String lpn) {
        String l = InventoryRefs.trim(lpn);
        if (l == null) {
            return null;
        }
        HandlingUnit hu = refs.activeUnit(t, src.getFacilityRef(), l, "toLpn");
        if (!hu.getOwnerId().equals(src.getOwnerId())) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_OTHER_OWNER", "toLpn: unit " + l + " belongs to another owner");
        }
        if (HandlingUnit.CLOSED.equals(hu.getStatus())) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_CLOSED", "toLpn: unit " + l + " is sealed (CLOSED)");
        }
        if (hu.getLocationRef() != null && !hu.getLocationRef().equals(location)) {
            throw new ApiException.BusinessRule("HANDLING_UNIT_ELSEWHERE", "toLpn: unit " + l + " stands at " + hu.getLocationRef() + ", not at " + location);
        }
        return hu;
    }

    private List<HandlingUnit> tree(String t, HandlingUnit root) {
        List<HandlingUnit> all = new ArrayList<>();
        java.util.Deque<HandlingUnit> todo = new java.util.ArrayDeque<>(List.of(root));
        while (!todo.isEmpty()) {
            HandlingUnit u = todo.pop();
            all.add(u);
            units.findByTenantIdAndParentId(t, u.getId()).stream().filter(GovernedEntity::isActive).forEach(todo::push);
        }
        return all;
    }

    private MovementRequest movement(String tenantId, String number) {
        return movements.findByTenantIdAndMovementNumber(tenantId, number).orElseThrow(() -> new ApiException.NotFound("Movement", number));
    }

    private BigDecimal open(MovementRequest m) {
        BigDecimal done = confirmations.findByTenantIdAndMovementIdOrderById(m.getTenantId(), m.getId()).stream()
                .map(MovementConfirmation::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        return m.getRequestedQty().subtract(done);
    }

    private void recordMovement(CommandRunner.Ctx ctx, MovementRequest m, String event, BusinessAudit.Operation op, String action, String comment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("movementNumber", m.getMovementNumber());
        data.put("sourceBalanceId", m.getSourceBalanceId());
        data.put("toLocationCode", m.getDestinationLocationRef());
        data.put("toLpn", views.names().lpn(m.getDestinationHuId()));
        data.put("requested", StockViews.q(m.getRequestedQty()));
        data.put("status", m.getStatus().name());
        data.put("taskRef", m.getTaskRef());
        recorder.recordStock(ctx.tenantId(), "MOVEMENT", m.getId(), m.getMovementNumber(), "Movement", m.version(), event, op, action,
                m.getStatus().name(), Map.of("status", m.getStatus().name()), comment, data);
    }
}
