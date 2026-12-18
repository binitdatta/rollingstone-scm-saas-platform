package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.stock.SerialStock;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * Serial numbers follow their units: received onto a balance, moved with it, issued off it. A balance is serialized
 * when it carries serial rows; then every quantity that leaves it must name exactly which units (as many serials as
 * units, each on that balance). Quantities of serialized stock are whole numbers.
 */
@Component
public class SerialRules {

    private final SerialStock.Repository serials;

    public SerialRules(SerialStock.Repository serials) {
        this.serials = serials;
    }

    /** At receipt: serial-controlled items need one serial per unit; other items none. */
    public List<String> forReceipt(boolean serialControlled, BigDecimal qty, List<String> given) {
        List<String> list = clean(given);
        if (!serialControlled) {
            if (!list.isEmpty()) {
                throw new ApiException.BusinessRule("ITEM_NOT_SERIAL_CONTROLLED", "serialNumbers: the item is not serial controlled");
            }
            return list;
        }
        requireCount(qty, list);
        return list;
    }

    /** Places received serials on the balance; a serial that is IN_STOCK already is refused (it cannot arrive twice). */
    public void receive(StockBalance b, List<String> list, String who, Instant now) {
        if (list.isEmpty()) {
            return;
        }
        Map<String, SerialStock> known = serials.findByTenantIdAndOwnerIdAndItemRefAndSerialNumberIn(b.getTenantId(), b.getOwnerId(),
                b.getItemRef(), list).stream().collect(Collectors.toMap(SerialStock::getSerialNumber, Function.identity()));
        for (String sn : list) {
            SerialStock s = known.get(sn);
            if (s != null && SerialStock.IN_STOCK.equals(s.getStatus())) {
                throw new ApiException.Conflict("SERIAL_IN_STOCK", "Serial " + sn + " of " + b.getItemRef() + " is already in stock (balance #"
                        + s.getBalanceId() + ")");
            }
            if (s == null) {
                s = new SerialStock(b.getTenantId(), b.getOwnerId(), b.getItemRef(), sn);
                s.initialize(GovernedEntity.Lifecycle.ACTIVE, who, now);
            } else {
                s.touch(who, now);
            }
            s.place(b);
            serials.save(s);
        }
    }

    /** Units leaving {@code from}: to another balance ({@code to} non-null) or out of stock ({@code leaveStatus}). */
    public void transfer(StockBalance from, StockBalance to, BigDecimal qty, List<String> given, String leaveStatus, String who, Instant now) {
        List<String> list = clean(given);
        boolean serialized = serials.countByTenantIdAndBalanceId(from.getTenantId(), from.getId()) > 0;
        if (!serialized) {
            if (!list.isEmpty()) {
                throw new ApiException.BusinessRule("NOT_SERIALIZED", "serialNumbers: balance #" + from.getId() + " carries no serial numbers");
            }
            return;
        }
        if (list.isEmpty()) {
            throw new ApiException.BusinessRule("SERIALS_REQUIRED", "serialNumbers: balance #" + from.getId()
                    + " is serialized - name the " + StockLedger.plain(qty) + " unit(s) that move");
        }
        requireCount(qty, list);
        List<SerialStock> rows = serials.findByTenantIdAndOwnerIdAndItemRefAndSerialNumberIn(from.getTenantId(), from.getOwnerId(),
                from.getItemRef(), list);
        for (String sn : list) {
            SerialStock s = rows.stream().filter(r -> r.getSerialNumber().equals(sn)).findFirst().orElse(null);
            if (s == null || !from.getId().equals(s.getBalanceId())) {
                throw new ApiException.BusinessRule("SERIAL_NOT_ON_BALANCE", "serialNumbers: " + sn + " is not on balance #" + from.getId());
            }
            if (to != null) {
                s.place(to);
            } else {
                s.leave(leaveStatus);
            }
            s.touch(who, now);
        }
    }

    public boolean serialized(StockBalance b) {
        return serials.countByTenantIdAndBalanceId(b.getTenantId(), b.getId()) > 0;
    }

    private static void requireCount(BigDecimal qty, List<String> list) {
        if (qty.stripTrailingZeros().scale() > 0) {
            throw new ApiException.BusinessRule("SERIALIZED_QUANTITY_NOT_WHOLE", "quantity: serial-numbered stock moves in whole units");
        }
        if (qty.compareTo(BigDecimal.valueOf(list.size())) != 0) {
            throw new ApiException.BusinessRule("SERIAL_COUNT_MISMATCH", "serialNumbers: " + list.size() + " serial number(s) for a quantity of "
                    + StockLedger.plain(qty) + "; give one per unit");
        }
    }

    private static List<String> clean(List<String> given) {
        if (given == null) {
            return List.of();
        }
        List<String> list = given.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (new HashSet<>(list).size() != list.size()) {
            throw new ApiException.BusinessRule("DUPLICATE_SERIAL", "serialNumbers: a serial number is listed twice");
        }
        return list;
    }
}
