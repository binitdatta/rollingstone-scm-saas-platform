package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rollingstone.scm.purchaseorder.common.web.PageResponse;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule.ItemSum;

/**
 * One page of orders. When the search names an item, {@code itemTotals} gives that item's quantities per order status and
 * facility over every order that matches, on this page or not; otherwise it is empty. The paging fields are those of
 * {@link PageResponse}.
 */
public record OrderSearch(List<Map<String, Object>> content, int page, int size, long totalElements, int totalPages, List<ItemTotal> itemTotals) {

    /** Base quantities are in the item's base unit; {@code ...ByUom} is the same quantity in the units it was ordered in. */
    public record ItemTotal(String itemCode, String status, String facilityCode, long deliveries, Map<String, BigDecimal> orderedQtyByUom,
                            BigDecimal orderedBaseQty, Map<String, BigDecimal> openQtyByUom, BigDecimal openBaseQty) {

        static ItemTotal of(String item, ItemSum s) {
            Map<String, BigDecimal> ordered = new LinkedHashMap<>();
            ordered.put(s.uomCode(), OrderRules.plain(s.orderedQty()));
            Map<String, BigDecimal> open = new LinkedHashMap<>();
            open.put(s.uomCode(), OrderRules.plain(s.openQty()));
            return new ItemTotal(item, s.status().name(), s.facilityCode(), s.deliveries(), ordered, OrderRules.plain(s.orderedBaseQty()),
                    open, OrderRules.plain(s.openBaseQty()));
        }

        /** Two units of the item in the same status and facility: base quantities add up, the quantities per unit stay apart. */
        ItemTotal plus(ItemTotal o) {
            Map<String, BigDecimal> ordered = new LinkedHashMap<>(orderedQtyByUom);
            o.orderedQtyByUom.forEach((uom, qty) -> ordered.merge(uom, qty, BigDecimal::add));
            Map<String, BigDecimal> open = new LinkedHashMap<>(openQtyByUom);
            o.openQtyByUom.forEach((uom, qty) -> open.merge(uom, qty, BigDecimal::add));
            return new ItemTotal(itemCode, status, facilityCode, deliveries + o.deliveries, ordered,
                    OrderRules.plain(orderedBaseQty.add(o.orderedBaseQty)), open, OrderRules.plain(openBaseQty.add(o.openBaseQty)));
        }
    }

    static OrderSearch of(PageResponse<Map<String, Object>> rows, String item, List<ItemSum> sums) {
        Map<String, ItemTotal> byKey = new LinkedHashMap<>();
        sums.forEach(s -> byKey.merge(s.status() + "|" + s.facilityCode(), ItemTotal.of(item, s), ItemTotal::plus));
        return new OrderSearch(rows.content(), rows.page(), rows.size(), rows.totalElements(), rows.totalPages(), List.copyOf(byKey.values()));
    }
}
