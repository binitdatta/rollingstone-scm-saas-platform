package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * How stock looks to clients and in events: ids resolved to the codes people and other services use (owner code,
 * status code, lot code, LPN), quantities without trailing zeros. Also the placement rules that need the stock at a
 * location (single-item / single-lot locations).
 */
@Component
public class StockViews {

    private final InventoryRefs refs;
    private final StockBalance.Repository balances;
    private final InventoryTransaction.Repository transactions;
    private final InventoryLedger.Repository ledger;
    private final InventoryCommand.Repository commands;

    public StockViews(InventoryRefs refs, StockBalance.Repository balances, InventoryTransaction.Repository transactions,
                      InventoryLedger.Repository ledger, InventoryCommand.Repository commands) {
        this.refs = refs;
        this.balances = balances;
        this.transactions = transactions;
        this.ledger = ledger;
        this.commands = commands;
    }

    public InventoryRefs.Names names() {
        return refs.names();
    }

    /** 24.000000 -> 24, 0.500000 -> 0.5 (never 2.4E+1). */
    public static BigDecimal q(BigDecimal d) {
        if (d == null) {
            return null;
        }
        BigDecimal s = d.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    public Map<String, Object> balance(StockBalance b, InventoryRefs.Names n) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", b.getId());
        v.put("facilityCode", b.getFacilityRef());
        v.put("ownerCode", n.owner(b.getOwnerId()));
        v.put("itemCode", b.getItemRef());
        v.put("locationCode", b.getLocationRef());
        v.put("lpn", n.lpn(b.getHuId()));
        InventoryLot lot = n.lot(b.getLotId());
        v.put("lotCode", lot == null ? null : lot.getLotCode());
        v.put("expiresOn", lot == null ? null : lot.getExpiresOn());
        v.put("statusCode", n.status(b.getStatusId()));
        v.put("uom", b.getBaseUom());
        v.put("onHand", q(b.getOnHand()));
        v.put("allocated", q(b.getAllocated()));
        v.put("held", q(b.getHeld()));
        v.put("available", q(b.available()));
        v.put("version", b.version());
        v.put("updatedAt", b.getUpdatedAt());
        return v;
    }

    public Map<String, Object> balance(StockBalance b) {
        return balance(b, names());
    }

    /** A posted transaction with its lines (each with the balance identity, deltas and the values after). */
    public Map<String, Object> transaction(InventoryTransaction t) {
        InventoryRefs.Names n = names();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", t.getId());
        v.put("transactionNumber", t.getTransactionNumber());
        v.put("type", t.getTransactionType());
        v.put("reasonCode", t.getReasonCode());
        v.put("occurredAt", t.getOccurredAt());
        v.put("actor", t.getActorSubject());
        v.put("reversalOf", t.getReversalOf() == null ? null : transactions.findById(t.getReversalOf()).map(InventoryTransaction::getTransactionNumber).orElse(null));
        v.put("reversedBy", transactions.findFirstByTenantIdAndReversalOf(t.getTenantId(), t.getId()).map(InventoryTransaction::getTransactionNumber).orElse(null));
        commands.findById(t.getCommandId()).ifPresent(c -> {
            Map<String, Object> cmd = new LinkedHashMap<>();
            cmd.put("type", c.getCommandType());
            cmd.put("sourceSystem", c.getSourceSystem());
            cmd.put("sourceReference", c.getSourceReference());
            v.put("command", cmd);
        });
        List<Map<String, Object>> lines = new ArrayList<>();
        for (InventoryLedger l : ledger.findByTenantIdAndTransactionIdOrderByLineNumber(t.getTenantId(), t.getId())) {
            lines.add(line(l, balances.findById(l.getBalanceId()).orElseThrow(), n));
        }
        v.put("lines", lines);
        return v;
    }

    public Map<String, Object> line(InventoryLedger l, StockBalance b, InventoryRefs.Names n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("line", l.getLineNumber());
        m.put("balanceId", b.getId());
        m.put("facilityCode", b.getFacilityRef());
        m.put("ownerCode", n.owner(b.getOwnerId()));
        m.put("itemCode", b.getItemRef());
        m.put("locationCode", b.getLocationRef());
        m.put("lpn", n.lpn(b.getHuId()));
        m.put("lotCode", n.lotCode(b.getLotId()));
        m.put("statusCode", n.status(b.getStatusId()));
        m.put("uom", b.getBaseUom());
        m.put("delta", Map.of("onHand", q(l.getDeltaOnHand()), "allocated", q(l.getDeltaAllocated()), "held", q(l.getDeltaHeld())));
        m.put("before", Map.of("onHand", q(l.getBeforeOnHand()), "allocated", q(l.getBeforeAllocated()), "held", q(l.getBeforeHeld())));
        m.put("after", Map.of("onHand", q(l.getAfterOnHand()), "allocated", q(l.getAfterAllocated()), "held", q(l.getAfterHeld())));
        return m;
    }

    /** Event body of a posting: transaction header and lines, plus what the command adds (allocation key, hold number ...). */
    public Map<String, Object> posting(StockLedger.Posting p, Map<String, Object> context) {
        InventoryRefs.Names n = names();
        Map<String, Object> v = new LinkedHashMap<>();
        InventoryTransaction t = p.transaction();
        v.put("transactionNumber", t.getTransactionNumber());
        v.put("type", t.getTransactionType());
        v.put("reasonCode", t.getReasonCode());
        v.put("occurredAt", t.getOccurredAt());
        List<Map<String, Object>> lines = new ArrayList<>();
        for (InventoryLedger l : p.lines()) {
            lines.add(line(l, balances.findById(l.getBalanceId()).orElseThrow(), n));
        }
        v.put("lines", lines);
        if (context != null && !context.isEmpty()) {
            v.put("context", context);
        }
        return v;
    }

    // ------------------------------------------------------------------ placement rules

    /**
     * Single-item and single-lot locations (location type in warehouse-config-service): refuses to put an item where
     * another item (or another lot of the same item) already has stock.
     */
    public void checkMixing(String tenantId, RemoteServices.LocationInfo loc, String facility, String item, Long lotId, String field) {
        if (loc.mixedItemAllowed() && loc.mixedLotAllowed()) {
            return;
        }
        for (StockBalance b : balances.findByTenantIdAndFacilityRefAndLocationRef(tenantId, facility, loc.barcode())) {
            if (b.getOnHand().signum() <= 0) {
                continue;
            }
            if (!loc.mixedItemAllowed() && !b.getItemRef().equals(item)) {
                throw new ApiException.BusinessRule("LOCATION_SINGLE_ITEM", field + ": location " + loc.barcode() + " takes one item only and holds "
                        + b.getItemRef());
            }
            if (!loc.mixedLotAllowed() && b.getItemRef().equals(item) && !java.util.Objects.equals(b.getLotId(), lotId)) {
                throw new ApiException.BusinessRule("LOCATION_SINGLE_LOT", field + ": location " + loc.barcode() + " takes one lot only and holds lot "
                        + names().lotCode(b.getLotId()) + " of " + item);
            }
        }
    }
}
