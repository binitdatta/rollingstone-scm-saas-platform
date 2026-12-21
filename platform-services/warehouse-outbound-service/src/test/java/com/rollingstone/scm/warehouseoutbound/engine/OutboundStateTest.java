package com.rollingstone.scm.warehouseoutbound.engine;

import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.d;
import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.line;
import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.pick;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;

class OutboundStateTest {

    private static OutboundLine with(OutboundLine l, String picked, String shorted, String cancelled, String shipped) {
        l.setPickedQty(d(picked));
        l.setShortQty(d(shorted));
        l.setCancelledQty(d(cancelled));
        l.setShippedQty(d(shipped));
        l.setStatus(OutboundState.lineStatus(l, true));
        return l;
    }

    @Test
    void openIsRequestedLessEverythingDone() {
        OutboundLine l = with(line(1, 1, "K1", "48", "24"), "20", "4", "0", "0");
        assertThat(OutboundState.open(l)).isEqualByComparingTo("24");
    }

    @Test
    void lineStatusFollowsTheQuantities() {
        assertThat(OutboundState.lineStatus(line(1, 1, "K", "24", "1"), false)).isEqualTo(OutboundLine.Status.OPEN);
        assertThat(OutboundState.lineStatus(line(1, 1, "K", "24", "1"), true)).isEqualTo(OutboundLine.Status.RELEASED);
        assertThat(with(line(1, 1, "K", "24", "1"), "10", "0", "0", "0").getStatus()).isEqualTo(OutboundLine.Status.PICKING);
        assertThat(with(line(1, 1, "K", "24", "1"), "20", "4", "0", "0").getStatus()).isEqualTo(OutboundLine.Status.PICKED);
        assertThat(with(line(1, 1, "K", "24", "1"), "0", "24", "0", "0").getStatus()).isEqualTo(OutboundLine.Status.SHORT);
        assertThat(with(line(1, 1, "K", "24", "1"), "0", "0", "24", "0").getStatus()).isEqualTo(OutboundLine.Status.CANCELLED);
        assertThat(with(line(1, 1, "K", "24", "1"), "20", "4", "0", "20").getStatus()).isEqualTo(OutboundLine.Status.SHIPPED);
    }

    @Test
    void orderStatusRollsUpTheLines() {
        OutboundLine open = line(1, 1, "K1", "24", "1");
        assertThat(OutboundState.orderStatus(List.of(open), false, 0, 0)).isEqualTo(OutboundOrder.Status.RECEIVED);
        open.setStatus(OutboundLine.Status.RELEASED);
        assertThat(OutboundState.orderStatus(List.of(open), true, 0, 0)).isEqualTo(OutboundOrder.Status.RELEASED);

        OutboundLine part = with(line(2, 2, "K2", "24", "1"), "5", "0", "0", "0");
        assertThat(OutboundState.orderStatus(List.of(open, part), true, 1, 0)).isEqualTo(OutboundOrder.Status.PICKING);

        OutboundLine done = with(line(3, 1, "K3", "24", "1"), "20", "4", "0", "0");
        assertThat(OutboundState.orderStatus(List.of(done), true, 1, 0)).isEqualTo(OutboundOrder.Status.PICKED);
        assertThat(OutboundState.orderStatus(List.of(done), true, 2, 1)).isEqualTo(OutboundOrder.Status.PICKED);
        assertThat(OutboundState.orderStatus(List.of(done), true, 2, 2)).isEqualTo(OutboundOrder.Status.STAGED);

        OutboundLine allShort = with(line(4, 1, "K4", "24", "1"), "0", "24", "0", "0");
        OutboundLine cancelled = with(line(5, 2, "K5", "24", "1"), "0", "0", "24", "0");
        assertThat(OutboundState.orderStatus(List.of(allShort, cancelled), true, 0, 0)).isEqualTo(OutboundOrder.Status.SHORTED);
        assertThat(OutboundState.orderStatus(List.of(cancelled), false, 0, 0)).isEqualTo(OutboundOrder.Status.CANCELLED);

        OutboundLine shipped = with(line(6, 1, "K6", "24", "1"), "24", "0", "0", "24");
        assertThat(OutboundState.orderStatus(List.of(shipped, cancelled), true, 1, 1)).isEqualTo(OutboundOrder.Status.SHIPPED);
    }

    @Test
    void aPartlyCancelledReceivedOrderStaysReceived() {
        OutboundLine l = with(line(1, 1, "K", "24", "1"), "0", "0", "4", "0");
        l.setStatus(OutboundState.lineStatus(l, false));
        assertThat(l.getStatus()).isEqualTo(OutboundLine.Status.OPEN);
        assertThat(OutboundState.orderStatus(List.of(l), false, 0, 0)).isEqualTo(OutboundOrder.Status.RECEIVED);
    }

    @Test
    void pickLineAndWorkStatus() {
        assertThat(OutboundState.pickLineStatus(pick(1, "12", "0", "0"))).isEqualTo(PickLine.Status.OPEN);
        assertThat(OutboundState.pickLineStatus(pick(1, "12", "5", "0"))).isEqualTo(PickLine.Status.PARTIALLY_PICKED);
        assertThat(OutboundState.pickLineStatus(pick(1, "12", "8", "4"))).isEqualTo(PickLine.Status.PICKED);
        assertThat(OutboundState.pickLineStatus(pick(1, "12", "0", "12"))).isEqualTo(PickLine.Status.SHORT);

        PickWork w = new PickWork(Fixtures.T, 1L, "PR-1-01", "DC-CHI", 10, "LOC");
        w.setStatus(PickWork.Status.OPEN);
        assertThat(OutboundState.workStatus(w, List.of(pick(1, "12", "0", "0")))).isEqualTo(PickWork.Status.OPEN);
        w.setWorkerSubject("acme.associate");
        assertThat(OutboundState.workStatus(w, List.of(pick(1, "12", "0", "0")))).isEqualTo(PickWork.Status.ASSIGNED);
        assertThat(OutboundState.workStatus(w, List.of(pick(1, "12", "3", "0"), pick(2, "5", "0", "0")))).isEqualTo(PickWork.Status.IN_PROGRESS);
        assertThat(OutboundState.workStatus(w, List.of(pick(1, "12", "12", "0"), pick(2, "5", "0", "5")))).isEqualTo(PickWork.Status.COMPLETED);
    }

    @Test
    void orderUnitsAreTheBaseQuantityDividedByTheFactor() {
        OutboundLine l = line(1, 1, "K", "48", "24");
        assertThat(OutboundState.toOrderUnits(l, d("48"))).isEqualByComparingTo("2");
        assertThat(OutboundState.toOrderUnits(l, d("12")).toPlainString()).isEqualTo("0.5");
        assertThat(OutboundState.norm(d("100.000000")).toPlainString()).isEqualTo("100");
    }
}
