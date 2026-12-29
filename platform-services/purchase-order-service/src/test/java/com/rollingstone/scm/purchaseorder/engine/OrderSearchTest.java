package com.rollingstone.scm.purchaseorder.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.purchaseorder.common.web.PageResponse;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule.ItemSum;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder.Status;

class OrderSearchTest {

    private static final PageResponse<Map<String, Object>> ROWS = new PageResponse<>(List.of(Map.of("poNumber", "PO-1")), 0, 1, 12, 12);

    private static ItemSum sum(Status status, String facility, String uom, long n, String ordered, String base, String open, String openBase) {
        return new ItemSum(status, facility, uom, n, new BigDecimal(ordered), new BigDecimal(base), new BigDecimal(open), new BigDecimal(openBase));
    }

    @Test
    void addsUnitsPerStatusAndFacilityAndKeepsThoseApart() {
        OrderSearch r = OrderSearch.of(ROWS, "COLA", List.of(
                sum(Status.DRAFT, "DC-CHI", "CS24", 12, "750.000000", "18000.000000", "750.000000", "18000.000000"),
                sum(Status.DRAFT, "DC-CHI", "EA", 1, "10.500000", "10.500000", "10.500000", "10.500000"),
                sum(Status.DRAFT, "DC-DAL", "CS24", 1, "5.000000", "120.000000", "5.000000", "120.000000"),
                sum(Status.CLOSED, "DC-CHI", "CS24", 2, "100.000000", "2400.000000", "0", "0")));

        assertThat(r.totalElements()).isEqualTo(12);
        assertThat(r.itemTotals()).extracting(OrderSearch.ItemTotal::status).containsExactly("DRAFT", "DRAFT", "CLOSED");
        OrderSearch.ItemTotal chi = r.itemTotals().get(0);
        assertThat(chi.itemCode()).isEqualTo("COLA");
        assertThat(chi.deliveries()).isEqualTo(13);
        assertThat(chi.openBaseQty()).isEqualTo(new BigDecimal("18010.5"));
        assertThat(chi.openQtyByUom()).containsExactly(Map.entry("CS24", new BigDecimal("750")), Map.entry("EA", new BigDecimal("10.5")));
        assertThat(r.itemTotals().get(1).facilityCode()).isEqualTo("DC-DAL");
        assertThat(r.itemTotals().get(2).orderedBaseQty()).isEqualTo(new BigDecimal("2400"));
        assertThat(r.itemTotals().get(2).openBaseQty()).isEqualByComparingTo("0");
    }

    @Test
    void withoutAnItemThereAreNoTotals() {
        assertThat(OrderSearch.of(ROWS, null, List.of()).itemTotals()).isEmpty();
    }
}
