package com.rollingstone.scm.warehouseoutbound.engine;

import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.d;
import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.line;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.AllocationInfo;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.Reserved;

class ReleasePlanTest {

    private static AllocationInfo alloc(String key, Reserved... balances) {
        BigDecimal open = List.of(balances).stream().map(Reserved::open).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new AllocationInfo(key, 1, "ALLOCATED", "DC-CHI", "ACME-US", "COLA-330-CAN", open, BigDecimal.ZERO, BigDecimal.ZERO, open, List.of(balances));
    }

    @Test
    void oneStopPerLocationInLocationOrderAndOneLinePerBalance() {
        OutboundLine l = line(10, 1, "K1", "48", "24");
        AllocationInfo a = alloc("K1", new Reserved(7, "WH-CHI-PICK-A-A02-01-A", "L2", null, d("20"), false),
                new Reserved(5, "WH-CHI-PICK-A-A01-01-A", "L1", "LPN-1", d("28"), false));
        OutboundService.Plan p = OutboundService.plan(List.of(l), Map.of("K1", a));
        assertThat(p.stops().keySet()).containsExactly("WH-CHI-PICK-A-A01-01-A", "WH-CHI-PICK-A-A02-01-A");
        assertThat(p.stops().get("WH-CHI-PICK-A-A01-01-A").get(0).qty()).isEqualByComparingTo("28");
        assertThat(p.stops().get("WH-CHI-PICK-A-A01-01-A").get(0).balance().lpn()).isEqualTo("LPN-1");
        assertThat(p.stops().get("WH-CHI-PICK-A-A02-01-A").get(0).qty()).isEqualByComparingTo("20");
        assertThat(p.toPick().get(10L)).isEqualByComparingTo("48");
    }

    @Test
    void whatInventoryNoLongerHoldsIsNotPlanned() {
        OutboundLine l = line(10, 1, "K1", "48", "24");
        OutboundService.Plan p = OutboundService.plan(List.of(l), Map.of("K1", alloc("K1", new Reserved(5, "A", null, null, d("30"), false))));
        assertThat(p.toPick().get(10L)).isEqualByComparingTo("30"); // 18 become NOT_RESERVED short
        OutboundService.Plan none = OutboundService.plan(List.of(l), Map.of("K1", alloc("K1")));
        assertThat(none.stops()).isEmpty();
        assertThat(none.toPick()).doesNotContainKey(10L);
    }

    @Test
    void aLineTakesNoMoreThanItsOpenQuantityAndLinesOnOneAllocationShareIt() {
        OutboundLine first = line(10, 1, "K", "10", "1");
        OutboundLine second = line(11, 2, "K", "10", "1");
        first.setPickedQty(d("4")); // 6 still open
        OutboundService.Plan p = OutboundService.plan(List.of(second, first), Map.of("K", alloc("K", new Reserved(5, "A", null, null, d("12"), false))));
        assertThat(p.toPick().get(10L)).isEqualByComparingTo("6");
        assertThat(p.toPick().get(11L)).isEqualByComparingTo("6");
        assertThat(p.stops().get("A")).hasSize(2);
    }

    @Test
    void twoAllocationsOnOneBalanceEachKeepTheirOwnQuantity() {
        // seen in the API run: line 1 holds 24 EA on balance 3, line 2 holds 3 EA on balance 3 and 3 EA on balance 4
        OutboundLine first = line(10, 1, "K1", "24", "24");
        OutboundLine second = line(11, 2, "K2", "6", "1");
        AllocationInfo a1 = alloc("K1", new Reserved(3, "WH-CHI-RES-A-R01-01-1", "L-COLA", "LPN-1", d("24"), false));
        AllocationInfo a2 = alloc("K2", new Reserved(3, "WH-CHI-RES-A-R01-01-1", "L-COLA", "LPN-1", d("3"), false),
                new Reserved(4, "WH-CHI-PICK-A-A01-01-A", "L-COLA", null, d("3"), false));
        OutboundService.Plan p = OutboundService.plan(List.of(first, second), Map.of("K1", a1, "K2", a2));
        assertThat(p.toPick().get(10L)).isEqualByComparingTo("24");
        assertThat(p.toPick().get(11L)).isEqualByComparingTo("6"); // nothing NOT_RESERVED
        assertThat(p.stops().get("WH-CHI-RES-A-R01-01-1")).hasSize(2);
        assertThat(p.stops().get("WH-CHI-PICK-A-A01-01-A")).hasSize(1);
    }
}
