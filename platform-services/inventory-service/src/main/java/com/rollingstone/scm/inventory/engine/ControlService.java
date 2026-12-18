package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.BusinessAudit;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.engine.StockRequests.ReconciliationLine;
import com.rollingstone.scm.inventory.engine.StockRequests.ReconciliationRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ReverseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.SnapshotRequest;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.remote.RemoteServices.Ref;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.InventoryReconciliation;
import com.rollingstone.scm.inventory.stock.InventoryReconciliationLine;
import com.rollingstone.scm.inventory.stock.InventorySnapshot;
import com.rollingstone.scm.inventory.stock.InventorySnapshotLine;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * The inventory controller's tools: a snapshot freezes every balance of a facility at one moment (period end,
 * audit); a reconciliation compares our on hand per owner and item with another system's (an ERP, a 3PL) and lists
 * the differences; a reversal undoes a posting made in error by posting its exact opposite - nothing is ever deleted
 * from the ledger.
 */
@Service
public class ControlService {

    private final CommandRunner runner;
    private final StockLedger ledger;
    private final StockViews views;
    private final InventoryRefs refs;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final SerialRules serials;
    private final UnitTracker unitTracker;
    private final StockBalance.Repository balances;
    private final InventorySnapshot.Repository snapshots;
    private final InventorySnapshotLine.Repository snapshotLines;
    private final InventoryReconciliation.Repository runs;
    private final InventoryReconciliationLine.Repository runLines;
    private final InventoryTransaction.Repository transactions;
    private final InventoryLedger.Repository ledgerLines;
    private final InventoryOwner.Repository owners;
    private final ChangeRecorder recorder;

    public ControlService(CommandRunner runner, StockLedger ledger, StockViews views, InventoryRefs refs, RemoteServices remote, Numbers numbers,
                          SerialRules serials, UnitTracker unitTracker, StockBalance.Repository balances, InventorySnapshot.Repository snapshots,
                          InventorySnapshotLine.Repository snapshotLines, InventoryReconciliation.Repository runs,
                          InventoryReconciliationLine.Repository runLines, InventoryTransaction.Repository transactions,
                          InventoryLedger.Repository ledgerLines, InventoryOwner.Repository owners, ChangeRecorder recorder) {
        this.runner = runner;
        this.ledger = ledger;
        this.views = views;
        this.refs = refs;
        this.remote = remote;
        this.numbers = numbers;
        this.serials = serials;
        this.unitTracker = unitTracker;
        this.balances = balances;
        this.snapshots = snapshots;
        this.snapshotLines = snapshotLines;
        this.runs = runs;
        this.runLines = runLines;
        this.transactions = transactions;
        this.ledgerLines = ledgerLines;
        this.owners = owners;
        this.recorder = recorder;
    }

    public CommandRunner.Result snapshot(String tenant, SnapshotRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.CONTROL, "snapshot", idempotencyKey, source, null, r, ctx -> {
            String t = ctx.tenantId();
            String facility = InventoryRefs.norm(r.facilityCode());
            remote.requireActive(t, List.of(Ref.facility(facility, "facilityCode")));
            InventorySnapshot s = new InventorySnapshot(t, facility, ctx.now());
            s.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            snapshots.saveAndFlush(s);
            BigDecimal total = BigDecimal.ZERO;
            int count = 0;
            for (StockBalance b : balances.onHandAt(t, facility)) {
                InventorySnapshotLine line = new InventorySnapshotLine(t, s.getId(), b);
                line.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                snapshotLines.save(line);
                total = total.add(b.getOnHand());
                count++;
            }
            recorder.recordStock(t, "SNAPSHOT", s.getId(), String.valueOf(s.getId()), "InventorySnapshot", s.version(), "InventorySnapshotTaken",
                    BusinessAudit.Operation.CREATE, "snapshots.taken", s.getStatus().name(), Map.of("balances", count, "onHand", StockViews.q(total)),
                    null, Map.of("facilityCode", facility, "snapshotAt", s.getSnapshotAt().toString(), "balances", count, "onHand", StockViews.q(total)));
            return s.getId();
        });
    }

    public CommandRunner.Result reconcile(String tenant, ReconciliationRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.CONTROL, "reconcile", idempotencyKey, source, null, r, ctx -> {
            String t = ctx.tenantId();
            String facility = InventoryRefs.norm(r.facilityCode());
            remote.requireActive(t, List.of(Ref.facility(facility, "facilityCode")));
            // key "ownerId|item" -> [local, external]
            Map<String, BigDecimal[]> rows = new TreeMap<>();
            for (StockBalance b : balances.onHandAt(t, facility)) {
                BigDecimal[] row = rows.computeIfAbsent(b.getOwnerId() + "|" + b.getItemRef(), k -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                row[0] = row[0].add(b.getOnHand());
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (ReconciliationLine l : r.lines()) {
                InventoryOwner o = refs.owner(t, l.ownerCode(), "lines.ownerCode");
                String k = o.getId() + "|" + InventoryRefs.norm(l.itemCode());
                if (!seen.add(k)) {
                    throw new ApiException.BusinessRule("DUPLICATE_LINE", "lines: " + o.getOwnerCode() + " / " + l.itemCode() + " is listed twice");
                }
                rows.computeIfAbsent(k, x -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO})[1] = l.quantity();
            }
            InventoryReconciliation run = new InventoryReconciliation(t, facility, InventoryRefs.norm(r.sourceSystem()), numbers.next("REC"), ctx.now());
            run.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            runs.saveAndFlush(run);
            int mismatched = 0;
            List<Map<String, Object>> diffs = new ArrayList<>();
            InventoryRefs.Names n = views.names();
            for (Map.Entry<String, BigDecimal[]> e : rows.entrySet()) {
                String[] parts = e.getKey().split("\\|", 2);
                Long ownerId = Long.valueOf(parts[0]);
                InventoryReconciliationLine line = new InventoryReconciliationLine(t, run.getId(), ownerId, parts[1], e.getValue()[0], e.getValue()[1]);
                line.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                runLines.save(line);
                if (InventoryReconciliationLine.MISMATCHED.equals(line.getStatus())) {
                    mismatched++;
                    if (diffs.size() < 100) {
                        diffs.add(Map.of("ownerCode", n.owner(ownerId), "itemCode", parts[1], "local", StockViews.q(e.getValue()[0]),
                                "external", StockViews.q(e.getValue()[1])));
                    }
                }
            }
            run.finish(mismatched == 0 ? InventoryReconciliation.Status.COMPLETED : InventoryReconciliation.Status.MISMATCHED, ctx.now());
            runs.saveAndFlush(run);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("runNumber", run.getRunNumber());
            data.put("facilityCode", facility);
            data.put("sourceSystem", run.getSourceSystem());
            data.put("lines", rows.size());
            data.put("mismatched", mismatched);
            data.put("differences", diffs);
            recorder.recordStock(t, "RECONCILIATION", run.getId(), run.getRunNumber(), "InventoryReconciliation", run.version(),
                    "InventoryReconciled", BusinessAudit.Operation.CREATE, "reconciliations.run", run.getStatus().name(),
                    Map.of("lines", rows.size(), "mismatched", mismatched), null, data);
            return run.getId();
        });
    }

    /** Posts the exact opposite of a transaction. Returns the REVERSAL transaction's id. */
    public CommandRunner.Result reverse(String tenant, String number, ReverseRequest r, String idempotencyKey, String source) {
        return runner.run(tenant, Permission.CONTROL, "reverse:" + number, idempotencyKey, source, number, r, ctx -> {
            String t = ctx.tenantId();
            InventoryTransaction original = transactions.findByTenantIdAndTransactionNumber(t, number.trim().toUpperCase(Locale.ROOT))
                    .orElseThrow(() -> new ApiException.NotFound("Transaction", number));
            if (!original.type().reversible()) {
                throw new ApiException.BusinessRule("NOT_REVERSIBLE", original.getTransactionType() + " transactions are not reversed: "
                        + switch (original.type()) {
                            case ALLOCATE, RELEASE_ALLOCATION -> "release or re-allocate the reservation instead";
                            case HOLD, RELEASE_HOLD -> "release or place the hold instead";
                            case ISSUE -> "receive the returned goods instead";
                            case HU_MOVE -> "move the unit back instead";
                            default -> "a reversal is final";
                        });
            }
            transactions.findFirstByTenantIdAndReversalOf(t, original.getId()).ifPresent(x -> {
                throw new ApiException.Conflict("ALREADY_REVERSED", "Transaction " + original.getTransactionNumber() + " was reversed by "
                        + x.getTransactionNumber());
            });
            List<InventoryLedger> lines = ledgerLines.findByTenantIdAndTransactionIdOrderByLineNumber(t, original.getId());
            java.util.Map<Long, StockBalance> locked = new java.util.HashMap<>();
            ledger.lock(t, lines.stream().map(InventoryLedger::getBalanceId).toList()).forEach(b -> locked.put(b.getId(), b));
            for (StockBalance b : locked.values()) {
                if (serials.serialized(b)) {
                    throw new ApiException.BusinessRule("SERIALIZED_REVERSAL", "Transaction " + original.getTransactionNumber()
                            + " moved serial-numbered units; correct it with commands that name the units");
                }
            }
            List<StockLedger.Line> opposite = new ArrayList<>();
            for (InventoryLedger l : lines) {
                opposite.add(new StockLedger.Line(locked.get(l.getBalanceId()), l.getDeltaOnHand().negate(), l.getDeltaAllocated().negate(),
                        l.getDeltaHeld().negate()));
            }
            InventoryCommand command = ctx.command("REVERSAL");
            StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.REVERSAL, InventoryRefs.norm(r.reasonCode()), original.getId(), opposite);
            for (StockBalance b : locked.values()) {
                unitTracker.refresh(t, b.getHuId(), ctx.who(), ctx.now());
            }
            InventoryTransaction tx = p.transaction();
            recorder.recordStock(t, "INVENTORY_TRANSACTION", tx.getId(), tx.getTransactionNumber(), "InventoryTransaction", 0, tx.type().event(),
                    BusinessAudit.Operation.CREATE, "reverse", "POSTED", Map.of("reverses", original.getTransactionNumber()), null,
                    views.posting(p, Map.of("reverses", original.getTransactionNumber(), "reversedType", original.getTransactionType())));
            return tx.getId();
        });
    }
}
