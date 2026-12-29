package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rollingstone.scm.purchaseorder.common.web.PageResponse;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule.OpenTotal;

/**
 * One page of expected receipts plus {@code totals}: per item on the page, what is still to arrive over every delivery
 * that matches the filters, on this page or not. The paging fields are those of {@link PageResponse}.
 */
public record ExpectedReceipts(List<Map<String, Object>> content, int page, int size, long totalElements, int totalPages,
                               List<ItemTotal> totals) {

    /** {@code openBaseQty} is in the item's base unit; {@code openQtyByUom} is the same quantity in the units it was ordered in. */
    public record ItemTotal(String itemCode, long deliveries, BigDecimal openBaseQty, Map<String, BigDecimal> openQtyByUom,
                            LocalDate firstDueDate, LocalDate lastDueDate) {

        static ItemTotal of(OpenTotal t) {
            Map<String, BigDecimal> byUom = new LinkedHashMap<>();
            byUom.put(t.uomCode(), OrderRules.plain(t.openQty()));
            return new ItemTotal(t.itemCode(), t.deliveries(), OrderRules.plain(t.openBaseQty()), byUom, t.firstDueDate(), t.lastDueDate());
        }

        /** Two units of the same item: base quantities add up, the quantities per unit stay apart. */
        ItemTotal plus(ItemTotal o) {
            Map<String, BigDecimal> byUom = new LinkedHashMap<>(openQtyByUom);
            o.openQtyByUom.forEach((uom, qty) -> byUom.merge(uom, qty, BigDecimal::add));
            return new ItemTotal(itemCode, deliveries + o.deliveries, OrderRules.plain(openBaseQty.add(o.openBaseQty)), byUom,
                    firstDueDate.isBefore(o.firstDueDate) ? firstDueDate : o.firstDueDate,
                    lastDueDate.isAfter(o.lastDueDate) ? lastDueDate : o.lastDueDate);
        }
    }

    static ExpectedReceipts of(PageResponse<Map<String, Object>> rows, List<OpenTotal> sums) {
        Map<String, ItemTotal> byItem = new LinkedHashMap<>();
        sums.forEach(s -> byItem.merge(s.itemCode(), ItemTotal.of(s), ItemTotal::plus));
        return new ExpectedReceipts(rows.content(), rows.page(), rows.size(), rows.totalElements(), rows.totalPages(),
                List.copyOf(byItem.values()));
    }
}
