package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.picking.PickConfirmation;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickSerial;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;

/**
 * Serial numbers of what is picked. Whether a pick line needs them was decided by inventory at release. What is on the
 * location is asked from inventory before the transaction ({@link #look}) and judged inside it ({@link #check}), so a
 * repeated request is answered from the first one and is not judged again. Goods without serial numbers never wait for
 * inventory here.
 */
@Component
public class PickSerials {

    /** What inventory has on the balance, or why it could not say. */
    public record Shelf(Collection<String> serials, ApiException unavailable) {
        static final Shelf NOT_ASKED = new Shelf(List.of(), null);
    }

    private final RemoteServices remote;
    private final PickSerial.Repository serials;

    public PickSerials(RemoteServices remote, PickSerial.Repository serials) {
        this.remote = remote;
        this.serials = serials;
    }

    public Shelf look(String tenantId, long balanceId) {
        try {
            return new Shelf(remote.serialsOn(tenantId, balanceId), null);
        } catch (ApiException e) {
            return new Shelf(List.of(), e);
        }
    }

    /** The serial numbers as inventory writes them; 422 names what is wrong, 503 when inventory cannot say what is there. */
    static List<String> check(PickLine p, BigDecimal quantity, List<String> given, Shelf shelf) {
        List<String> scanned = given == null ? List.of() : given.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (!p.isSerialRequired()) {
            if (!scanned.isEmpty()) {
                throw new ApiException.BusinessRule("NOT_SERIALIZED", p.getItemRef() + " at " + p.getLocationRef() + " has no serial numbers: leave them empty");
            }
            return List.of();
        }
        if (quantity.stripTrailingZeros().scale() > 0) {
            throw new ApiException.BusinessRule("SERIALIZED_QUANTITY_NOT_WHOLE", p.getItemRef() + " has serial numbers, so it is picked in whole units");
        }
        if (scanned.isEmpty()) {
            throw new ApiException.BusinessRule("SERIALS_REQUIRED", p.getItemRef() + " has serial numbers: scan one for each unit you take, "
                    + OutboundJournal.plain(quantity) + " in all");
        }
        if (quantity.compareTo(BigDecimal.valueOf(scanned.size())) != 0) {
            throw new ApiException.BusinessRule("SERIAL_COUNT_MISMATCH", scanned.size() + " serial number(s) for a quantity of "
                    + OutboundJournal.plain(quantity) + ": one per unit");
        }
        if (shelf.unavailable() != null) {
            throw shelf.unavailable();
        }
        Map<String, String> there = new HashMap<>();
        shelf.serials().forEach(s -> there.put(s.toUpperCase(Locale.ROOT), s));
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (String s : scanned) {
            String known = there.get(s.toUpperCase(Locale.ROOT));
            if (known == null) {
                throw new ApiException.BusinessRule("SERIAL_NOT_HERE", s + " is not in stock at " + p.getLocationRef() + " as " + p.getItemRef()
                        + ": scan the label again, or put that unit aside and tell a supervisor");
            }
            if (!seen.add(known)) {
                throw new ApiException.BusinessRule("DUPLICATE_SERIAL", known + " is given twice");
            }
            out.add(known);
        }
        out.sort(null); // everybody in the same order: two pickers with the same units wait for each other, they do not deadlock
        return out;
    }

    /** Keeps them with the pick. The database lets a unit be in one unbooked pick only: 409 for the second picker. */
    void keep(CommandRunner.Ctx ctx, PickLine p, PickConfirmation pc, List<String> list) {
        if (list.isEmpty()) {
            return;
        }
        List<PickSerial> taken = serials.findByTenantIdAndOwnerRefAndItemRefAndStatusAndSerialNumberIn(ctx.tenantId(), p.getOwnerRef(), p.getItemRef(),
                PickSerial.Status.PICKED, list);
        if (!taken.isEmpty()) {
            throw alreadyPicked(taken.get(0).getSerialNumber());
        }
        try {
            for (String s : list) {
                PickSerial x = new PickSerial(ctx.tenantId(), pc.getId(), p.getItemRef(), p.getOwnerRef(), s);
                x.setStatus(PickSerial.Status.PICKED);
                x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                serials.saveAndFlush(x);
            }
        } catch (DataIntegrityViolationException e) {
            throw alreadyPicked(String.join(", ", list));
        }
    }

    private static ApiException alreadyPicked(String which) {
        return new ApiException.Conflict("SERIAL_ALREADY_PICKED", which + " is in another pick already");
    }

    /** Other units than first scanned. */
    void replace(CommandRunner.Ctx ctx, PickLine p, PickConfirmation pc, List<String> list) {
        serials.deleteAll(serials.findByTenantIdAndConfirmationIdOrderById(ctx.tenantId(), pc.getId()));
        serials.flush();
        keep(ctx, p, pc, list);
    }

    /** Inventory refused this pick because of its serial numbers; for any other reason other numbers would not help. */
    static boolean refused(PickInventoryCommand c) {
        return c.getStatus() == PickInventoryCommand.Status.FAILED && c.getLastError() != null && c.getLastError().toLowerCase(Locale.ROOT).contains("serial");
    }

    List<String> of(String tenantId, Long confirmationId) {
        return confirmationId == null ? List.of() : serials.findByTenantIdAndConfirmationIdOrderById(tenantId, confirmationId).stream()
                .map(PickSerial::getSerialNumber).toList();
    }

    /** Inventory booked them out. */
    List<String> issued(CommandRunner.Ctx ctx, Long confirmationId) {
        List<PickSerial> list = serials.findByTenantIdAndConfirmationIdOrderById(ctx.tenantId(), confirmationId);
        for (PickSerial s : list) {
            s.setStatus(PickSerial.Status.ISSUED);
            s.touch(ctx.who(), ctx.now());
        }
        serials.saveAllAndFlush(list);
        return list.stream().map(PickSerial::getSerialNumber).toList();
    }

    /** {confirmation id: serial numbers} for a list of picks. */
    Map<Long, List<String>> byConfirmation(String tenantId, Collection<Long> confirmationIds) {
        Map<Long, List<String>> out = new HashMap<>();
        if (!confirmationIds.isEmpty()) {
            serials.findByTenantIdAndConfirmationIdInOrderById(tenantId, confirmationIds)
                    .forEach(s -> out.computeIfAbsent(s.getConfirmationId(), k -> new ArrayList<>()).add(s.getSerialNumber()));
        }
        return out;
    }
}
