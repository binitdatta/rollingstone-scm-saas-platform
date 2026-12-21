package com.rollingstone.scm.ordermanagement.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;

/** The status rules users see: what a line and an order are called from their quantities. */
class OrderStateTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static OrderLine line(String ordered, String cancelled, String shipped, String factor) {
        OrderLine l = new OrderLine("t", 1L, 1);
        l.setOrderedQty(d(ordered));
        l.setCancelledQty(d(cancelled));
        l.setFulfilledQty(d(shipped));
        l.setBaseUnitsPerUom(d(factor));
        return l;
    }

    static OrderState.LineFigures fig(OrderLine l, String held, String released, String backordered, boolean waiting) {
        return new OrderState.LineFigures(OrderState.open(l), d(held), d(released), d(backordered), waiting, false);
    }

    static OrderLine withStatus(OrderLine.Status s) {
        OrderLine l = line("1", "0", "0", "1");
        l.setStatus(s);
        return l;
    }

    @Test
    void lineStatusFollowsWhatInventoryHolds() {
        OrderLine l = line("10", "0", "0", "1");
        assertThat(OrderState.lineStatus(l, fig(l, "0", "0", "0", true))).isEqualTo(OrderLine.Status.ALLOCATING);
        assertThat(OrderState.lineStatus(l, fig(l, "10", "0", "0", false))).isEqualTo(OrderLine.Status.ALLOCATED);
        assertThat(OrderState.lineStatus(l, fig(l, "6", "0", "4", false))).isEqualTo(OrderLine.Status.PARTIALLY_ALLOCATED);
        assertThat(OrderState.lineStatus(l, fig(l, "0", "0", "10", false))).isEqualTo(OrderLine.Status.BACKORDERED);
        assertThat(OrderState.lineStatus(l, fig(l, "10", "10", "0", false))).isEqualTo(OrderLine.Status.RELEASED);
        // part with the warehouse, the rest backordered: not RELEASED yet
        assertThat(OrderState.lineStatus(l, fig(l, "6", "6", "4", false))).isEqualTo(OrderLine.Status.PARTIALLY_ALLOCATED);
    }

    @Test
    void shippingAndCancellingWin() {
        OrderLine part = line("10", "0", "4", "1");
        assertThat(OrderState.lineStatus(part, fig(part, "6", "6", "0", false))).isEqualTo(OrderLine.Status.PARTIALLY_SHIPPED);
        OrderLine done = line("10", "2", "8", "1");
        assertThat(OrderState.lineStatus(done, fig(done, "0", "0", "0", false))).isEqualTo(OrderLine.Status.SHIPPED);
        OrderLine gone = line("10", "10", "0", "1");
        assertThat(OrderState.lineStatus(gone, fig(gone, "0", "0", "0", false))).isEqualTo(OrderLine.Status.CANCELLED);
    }

    @Test
    void orderStatusIsDerivedFromItsLiveLines() {
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.ALLOCATED), withStatus(OrderLine.Status.ALLOCATING))))
                .isEqualTo(OrderHeader.Status.PLACED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.ALLOCATED), withStatus(OrderLine.Status.BACKORDERED))))
                .isEqualTo(OrderHeader.Status.PARTIALLY_ALLOCATED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.BACKORDERED), withStatus(OrderLine.Status.CANCELLED))))
                .isEqualTo(OrderHeader.Status.BACKORDERED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.RELEASED), withStatus(OrderLine.Status.RELEASED))))
                .isEqualTo(OrderHeader.Status.RELEASED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.RELEASED), withStatus(OrderLine.Status.ALLOCATED))))
                .isEqualTo(OrderHeader.Status.ALLOCATED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.SHIPPED), withStatus(OrderLine.Status.ALLOCATED))))
                .isEqualTo(OrderHeader.Status.PARTIALLY_SHIPPED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.SHIPPED), withStatus(OrderLine.Status.CANCELLED))))
                .isEqualTo(OrderHeader.Status.SHIPPED);
        assertThat(OrderState.orderStatus(List.of(withStatus(OrderLine.Status.CANCELLED)))).isEqualTo(OrderHeader.Status.CANCELLED);
    }

    @Test
    void unitsConvertBothWays() {
        OrderLine cases = line("2", "0", "0", "24");          // 2 CS24 = 48 EA
        assertThat(OrderState.toBase(cases, d("2"))).isEqualByComparingTo("48");
        assertThat(OrderState.toLineUnits(cases, d("36"))).isEqualByComparingTo("1.5");
        assertThat(OrderState.toBase(line("1", "0", "0", "1"), d("100")).toString()).isEqualTo("100");   // not 1E+2
    }

    @Test
    void freeStockCountsShippedButNotIssuedOnlyOnce() {
        OrderLine l = line("10", "0", "4", "1");
        NetworkReservation r = new NetworkReservation("t", 1L, 1L, "DC", "OWN", "ITEM", "EA", d("10"), "OM-1");
        r.setReservedQty(d("10"));
        r.setReleasedQty(d("0"));
        r.setTransferredQty(d("0"));
        r.setIssuedQty(d("0"));                              // the ISSUE of the 4 shipped is still pending
        // 4 shipped + 3 with the warehouse are on fulfillment lines: 3 left to release or cancel
        assertThat(OrderState.free(l, r, d("7"))).isEqualByComparingTo("3");
        r.setIssuedQty(d("4"));                              // ISSUE confirmed: still 3, issued stock is on the lines too
        assertThat(OrderState.free(l, r, d("7"))).isEqualByComparingTo("3");
        assertThat(OrderState.held(r)).isEqualByComparingTo("6");
    }
}
