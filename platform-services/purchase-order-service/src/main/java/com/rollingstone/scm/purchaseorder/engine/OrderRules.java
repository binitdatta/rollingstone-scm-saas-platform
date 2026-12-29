package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;

import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;

/**
 * Rules shared by every order command: money is rounded to cents (half up) per line, quantities are compared
 * exactly, and the status of a schedule, a line and an order follows from their quantities.
 */
public final class OrderRules {

    /** Orders the supplier has: receipts may arrive, changes need a new revision. */
    public static final EnumSet<PurchaseOrder.Status> WITH_SUPPLIER = EnumSet.of(PurchaseOrder.Status.ISSUED, PurchaseOrder.Status.ACKNOWLEDGED,
            PurchaseOrder.Status.PARTIALLY_RECEIVED);

    /** Orders of which goods may still arrive, sent to the supplier or not yet. */
    public static final EnumSet<PurchaseOrder.Status> UNDELIVERED = EnumSet.of(PurchaseOrder.Status.DRAFT, PurchaseOrder.Status.PENDING_APPROVAL,
            PurchaseOrder.Status.APPROVED, PurchaseOrder.Status.ISSUED, PurchaseOrder.Status.ACKNOWLEDGED, PurchaseOrder.Status.PARTIALLY_RECEIVED);

    /** Orders that are finished: nothing changes any more. */
    public static final EnumSet<PurchaseOrder.Status> FINAL = EnumSet.of(PurchaseOrder.Status.CLOSED, PurchaseOrder.Status.CANCELLED);

    private OrderRules() {
    }

    public static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** 12.500000 -> 12.5, 1E+2 -> 100: how quantities and amounts are shown. */
    public static BigDecimal plain(BigDecimal v) {
        if (v == null) {
            return null;
        }
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    public static String text(BigDecimal v) {
        return v == null ? null : plain(v).toPlainString();
    }

    /** An enum value from a request field, upper-cased; 400 INVALID_VALUE naming the allowed values otherwise. */
    public static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ApiException.BadRequest("INVALID_VALUE", field + " must be one of " + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }

    public static DeliverySchedule.Status scheduleStatus(DeliverySchedule s) {
        BigDecimal net = s.getScheduledQty().subtract(s.getCancelledQty());
        if (net.signum() <= 0) {
            return DeliverySchedule.Status.CANCELLED;
        }
        if (s.getReceivedQty().compareTo(net) >= 0) {
            return DeliverySchedule.Status.COMPLETE;
        }
        return s.getReceivedQty().signum() > 0 ? DeliverySchedule.Status.PARTIAL : DeliverySchedule.Status.OPEN;
    }

    public static PurchaseOrderLine.Status lineStatus(PurchaseOrderLine l) {
        if (l.getStatus() == PurchaseOrderLine.Status.CLOSED) {
            return PurchaseOrderLine.Status.CLOSED;
        }
        if (l.netOrdered().signum() <= 0) {
            return PurchaseOrderLine.Status.CANCELLED;
        }
        if (l.getReceivedQty().compareTo(l.netOrdered()) >= 0) {
            return PurchaseOrderLine.Status.RECEIVED;
        }
        return l.getReceivedQty().signum() > 0 ? PurchaseOrderLine.Status.PARTIAL : PurchaseOrderLine.Status.OPEN;
    }

    /**
     * The status of an order the supplier has, from its lines: CANCELLED when every line is cancelled, RECEIVED when
     * every other line is received, PARTIALLY_RECEIVED once anything arrived, else ISSUED or ACKNOWLEDGED.
     */
    public static PurchaseOrder.Status receivingStatus(Collection<PurchaseOrderLine> lines, boolean acknowledged) {
        boolean anyLive = false;
        boolean allDone = true;
        boolean anyReceived = false;
        for (PurchaseOrderLine l : lines) {
            anyReceived |= l.getReceivedQty().signum() > 0;
            if (l.getStatus() == PurchaseOrderLine.Status.CANCELLED) {
                continue;
            }
            anyLive = true;
            allDone &= l.getStatus() == PurchaseOrderLine.Status.RECEIVED || l.getStatus() == PurchaseOrderLine.Status.CLOSED;
        }
        if (!anyLive) {
            return anyReceived ? PurchaseOrder.Status.RECEIVED : PurchaseOrder.Status.CANCELLED;
        }
        if (allDone) {
            return PurchaseOrder.Status.RECEIVED;
        }
        if (anyReceived) {
            return PurchaseOrder.Status.PARTIALLY_RECEIVED;
        }
        return acknowledged ? PurchaseOrder.Status.ACKNOWLEDGED : PurchaseOrder.Status.ISSUED;
    }
}
