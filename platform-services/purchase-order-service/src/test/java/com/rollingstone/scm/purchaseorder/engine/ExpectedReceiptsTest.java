package com.rollingstone.scm.purchaseorder.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.purchaseorder.common.web.PageResponse;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule.OpenTotal;

class ExpectedReceiptsTest {

    private static final LocalDate JAN_7 = LocalDate.of(2027, 1, 7);

    private static OpenTotal sum(String item, String uom, long deliveries, String qty, String base, LocalDate first, LocalDate last) {
        return new OpenTotal(item, uom, deliveries, new BigDecimal(qty), new BigDecimal(base), first, last);
    }

    @Test
    void addsTheUnitsOfOneItemInBaseUnitsAndKeepsItemsApart() {
        ExpectedReceipts r = ExpectedReceipts.of(new PageResponse<>(List.of(Map.of("poNumber", "PO-1")), 0, 1, 18, 18), List.of(
                sum("COLA", "CS24", 16, "2500.000000", "60000.000000000000", JAN_7, JAN_7.plusDays(3)),
                sum("COLA", "EA", 1, "10.500000", "10.500000", JAN_7.minusDays(2), JAN_7),
                sum("MILK", "CS12", 1, "300.000000", "3600.000000", JAN_7, JAN_7)));

        assertThat(r.totalElements()).isEqualTo(18);
        assertThat(r.totals()).hasSize(2);
        ExpectedReceipts.ItemTotal cola = r.totals().get(0);
        assertThat(cola.deliveries()).isEqualTo(17);
        assertThat(cola.openBaseQty()).isEqualTo(new BigDecimal("60010.5"));
        assertThat(cola.openQtyByUom()).containsExactly(Map.entry("CS24", new BigDecimal("2500")), Map.entry("EA", new BigDecimal("10.5")));
        assertThat(cola.firstDueDate()).isEqualTo(JAN_7.minusDays(2));
        assertThat(cola.lastDueDate()).isEqualTo(JAN_7.plusDays(3));
        assertThat(r.totals().get(1).openBaseQty()).isEqualTo(new BigDecimal("3600"));
    }

    @Test
    void noRowsNoTotals() {
        assertThat(ExpectedReceipts.of(new PageResponse<>(List.of(), 0, 25, 0, 0), List.of()).totals()).isEmpty();
    }
}
