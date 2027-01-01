package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.web.PageResponse;
import com.rollingstone.scm.ordermanagement.common.web.Paging;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.order.Backorder;
import com.rollingstone.scm.ordermanagement.order.FulfillmentDispatch;
import com.rollingstone.scm.ordermanagement.order.FulfillmentLine;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.InventoryCommand;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderAddress;
import com.rollingstone.scm.ordermanagement.order.OrderCancellation;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderHold;
import com.rollingstone.scm.ordermanagement.order.OrderLine;
import com.rollingstone.scm.ordermanagement.order.OrderLineDelivery;
import com.rollingstone.scm.ordermanagement.order.OrderLineSerial;
import com.rollingstone.scm.ordermanagement.order.OrderRevision;
import com.rollingstone.scm.ordermanagement.order.OrderStatusHistory;
import com.rollingstone.scm.ordermanagement.tenant.TenantContext;

/** Every read of the order API and UI: lists, details, the follow-up lists and the dashboard counts. */
@Service
@Transactional(readOnly = true)
public class OrderQueries {

    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "id");

    private final TenantContext tenants;
    private final OrderState state;
    private final SalesChannel.Repository channels;
    private final OrderHeader.Repository orders;
    private final OrderLine.Repository lines;
    private final OrderLineSerial.Repository lineSerials;
    private final OrderAddress.Repository addresses;
    private final OrderDeliveryGroup.Repository groups;
    private final OrderLineDelivery.Repository deliveries;
    private final OrderStatusHistory.Repository history;
    private final OrderRevision.Repository revisions;
    private final OrderHold.Repository holds;
    private final OrderCancellation.Repository cancellations;
    private final NetworkReservation.Repository reservations;
    private final Backorder.Repository backorders;
    private final InventoryCommand.Repository commands;
    private final FulfillmentOrder.Repository fulfillments;
    private final FulfillmentLine.Repository fulfillmentLines;
    private final FulfillmentDispatch.Repository dispatches;

    public OrderQueries(TenantContext tenants, OrderState state, SalesChannel.Repository channels, OrderHeader.Repository orders, OrderLine.Repository lines, OrderLineSerial.Repository lineSerials,
                        OrderAddress.Repository addresses, OrderDeliveryGroup.Repository groups, OrderLineDelivery.Repository deliveries,
                        OrderStatusHistory.Repository history, OrderRevision.Repository revisions, OrderHold.Repository holds,
                        OrderCancellation.Repository cancellations, NetworkReservation.Repository reservations,
                        Backorder.Repository backorders, InventoryCommand.Repository commands, FulfillmentOrder.Repository fulfillments,
                        FulfillmentLine.Repository fulfillmentLines, FulfillmentDispatch.Repository dispatches) {
        this.tenants = tenants;
        this.state = state;
        this.channels = channels;
        this.orders = orders;
        this.lines = lines;
        this.lineSerials = lineSerials;
        this.addresses = addresses;
        this.groups = groups;
        this.deliveries = deliveries;
        this.history = history;
        this.revisions = revisions;
        this.holds = holds;
        this.cancellations = cancellations;
        this.reservations = reservations;
        this.backorders = backorders;
        this.commands = commands;
        this.fulfillments = fulfillments;
        this.fulfillmentLines = fulfillmentLines;
        this.dispatches = dispatches;
    }

    // ------------------------------------------------------------------ orders

    public PageResponse<Map<String, Object>> orders(String tenant, String status, String channel, String customer, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        Long channelId = null;
        if (channel != null && !channel.isBlank()) {
            channelId = channels.findByTenantIdAndCode(t, channel.trim().toUpperCase(Locale.ROOT)).map(SalesChannel::getId).orElse(-1L);
        }
        Map<Long, String> codes = channelCodes(t);
        return PageResponse.of(orders.search(t, parse(OrderHeader.Status.class, status, "status"), channelId, blank(customer), like(q),
                Paging.of(page, size, NEWEST)), o -> summary(o, codes));
    }

    public Map<String, Object> order(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return detail(orders.findByTenantIdAndOrderNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Order", number)));
    }

    public Map<String, Object> orderById(long id) {
        return detail(orders.findById(id).orElseThrow());
    }

    Map<String, Object> summary(OrderHeader o, Map<Long, String> channelCodes) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", o.getId());
        v.put("orderNumber", o.getOrderNumber());
        v.put("status", o.getStatus().name());
        v.put("channelCode", channelCodes.get(o.getChannelId()));
        v.put("customerAccountNumber", o.getCustomerRef());
        v.put("legalEntityCode", o.getOrganizationRef());
        v.put("orderType", o.getOrderType());
        v.put("currencyCode", o.getCurrencyCode());
        v.put("grandTotal", o.getGrandTotal());
        v.put("revision", o.getRevision());
        v.put("placedAt", o.getStatus() == OrderHeader.Status.DRAFT ? null : o.getPlacedAt());
        v.put("createdAt", o.getCreatedAt());
        v.put("createdBy", o.getCreatedBy());
        v.put("updatedAt", o.getUpdatedAt());
        v.put("version", o.version());
        return v;
    }

    Map<String, Object> detail(OrderHeader o) {
        String t = o.getTenantId();
        Map<String, Object> v = summary(o, channelCodes(t));
        v.put("subtotal", o.getSubtotal());
        v.put("taxTotal", o.getTaxTotal());
        v.put("freightTotal", o.getFreightTotal());
        v.put("discountTotal", o.getDiscountTotal());
        v.put("comment", o.getComment());

        for (OrderAddress a : addresses.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", a.getName());
            m.put("line1", a.getLine1());
            m.put("line2", a.getLine2());
            m.put("city", a.getCity());
            m.put("subdivision", a.getSubdivision());
            m.put("postalCode", a.getPostalCode());
            m.put("countryCode", a.getCountryCode());
            v.put("SHIP_TO".equals(a.getAddressRole()) ? "shipTo" : "billTo", m);
        }

        List<OrderDeliveryGroup> gs = groups.findByTenantIdAndOrderIdOrderByGroupNumber(t, o.getId());
        Map<Long, Integer> groupNumber = new HashMap<>();
        List<Map<String, Object>> gv = new ArrayList<>();
        for (OrderDeliveryGroup g : gs) {
            groupNumber.put(g.getId(), g.getGroupNumber());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("groupNumber", g.getGroupNumber());
            m.put("shipFromFacilityCode", g.getShipFromFacilityRef());
            m.put("fulfillmentMethod", g.getFulfillmentMethod());
            m.put("serviceLevel", g.getServiceLevel());
            m.put("destinationFacilityCode", g.getDestinationFacilityRef());
            m.put("requestedStart", g.getRequestedStart());
            m.put("requestedEnd", g.getRequestedEnd());
            gv.add(m);
        }
        v.put("deliveryGroups", gv);

        List<OrderLine> ls = lines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId());
        Map<Long, Integer> lineNumber = new HashMap<>();
        ls.forEach(l -> lineNumber.put(l.getId(), l.getLineNumber()));
        Map<Long, Integer> lineGroup = new HashMap<>();
        deliveries.findByTenantIdAndOrderIdOrderById(t, o.getId()).forEach(d -> lineGroup.put(d.getLineId(), groupNumber.get(d.getGroupId())));
        List<Long> lineIds = ls.stream().map(OrderLine::getId).toList();

        Map<Long, List<Map<String, Object>>> resByLine = new HashMap<>();
        Map<Long, NetworkReservation> resById = new HashMap<>();
        if (!lineIds.isEmpty()) {
            for (NetworkReservation r : reservations.findByTenantIdAndOrderLineIdInOrderById(t, lineIds)) {
                resById.put(r.getId(), r);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("allocationKey", r.getReservationKey());
                m.put("groupNumber", groupNumber.get(r.getGroupId()));
                m.put("facilityCode", r.getFacilityRef());
                m.put("ownerCode", r.getOwnerRef());
                m.put("baseUomCode", r.getBaseUomCode());
                m.put("requested", r.getRequestedQty());
                m.put("reserved", r.getReservedQty());
                m.put("issued", r.getIssuedQty());
                m.put("released", r.getReleasedQty());
                m.put("held", OrderState.held(r));
                m.put("status", r.getStatus().name());
                m.put("inventoryAllocationId", r.getInventoryAllocationRef());
                resByLine.computeIfAbsent(r.getOrderLineId(), k -> new ArrayList<>()).add(m);
            }
        }
        Map<Long, List<Map<String, Object>>> boByLine = new HashMap<>();
        if (!lineIds.isEmpty()) {
            for (Backorder b : backorders.findByTenantIdAndOrderLineIdInOrderById(t, lineIds)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", b.getId());
                m.put("groupNumber", groupNumber.get(b.getGroupId()));
                m.put("quantity", b.getQuantity());
                m.put("status", b.getStatus().name());
                m.put("createdAt", b.getCreatedAt());
                m.put("expectedSupplyAt", b.getExpectedSupplyAt());
                boByLine.computeIfAbsent(b.getOrderLineId(), k -> new ArrayList<>()).add(m);
            }
        }
        Map<Long, List<String>> units = new HashMap<>();
        if (!lineIds.isEmpty()) {
            lineSerials.findByTenantIdAndOrderLineIdInOrderById(t, lineIds)
                    .forEach(x -> units.computeIfAbsent(x.getOrderLineId(), k -> new ArrayList<>()).add(x.getSerialNumber()));
        }
        Map<Long, OrderState.LineFigures> fig = o.getStatus() == OrderHeader.Status.DRAFT ? Map.of() : figures(o, ls);
        List<Map<String, Object>> lv = new ArrayList<>();
        for (OrderLine l : ls) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", l.getLineNumber());
            m.put("itemCode", l.getItemRef());
            m.put("quantity", l.getOrderedQty());
            m.put("uomCode", l.getUomCode());
            m.put("baseUomCode", l.getBaseUomCode());
            m.put("baseUnitsPerUom", l.getBaseUnitsPerUom());
            m.put("unitPrice", l.getUnitPrice());
            m.put("lineTotal", l.getOrderedQty().multiply(l.getUnitPrice()).setScale(2, java.math.RoundingMode.HALF_UP));
            m.put("groupNumber", lineGroup.get(l.getId()));
            m.put("status", l.getStatus().name());
            m.put("cancelledQty", l.getCancelledQty());
            m.put("shippedQty", l.getFulfilledQty());
            m.put("openQty", OrderState.open(l));
            m.put("serialNumbers", units.getOrDefault(l.getId(), List.of()));
            OrderState.LineFigures f = fig.get(l.getId());
            if (f != null) {
                m.put("allocatedQty", f.held());
                m.put("releasedQty", f.releasedOpen());
                m.put("backorderedQty", f.backordered());
            }
            m.put("reservations", resByLine.getOrDefault(l.getId(), List.of()));
            m.put("backorders", boByLine.getOrDefault(l.getId(), List.of()));
            lv.add(m);
        }
        v.put("lines", lv);

        List<Map<String, Object>> hv = new ArrayList<>();
        for (OrderHold h : holds.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.getId());
            m.put("holdType", h.getHoldType());
            m.put("status", h.getStatus().name());
            m.put("reasonCode", h.getReasonCode());
            m.put("comment", h.getComment());
            m.put("placedAt", h.getCreatedAt());
            m.put("placedBy", h.getCreatedBy());
            m.put("releasedAt", h.getReleasedAt());
            m.put("releasedBy", h.getStatus() == OrderHold.Status.RELEASED ? h.getUpdatedBy() : null);
            hv.add(m);
        }
        v.put("holds", hv);
        v.put("onHold", hv.stream().anyMatch(h -> "ACTIVE".equals(h.get("status"))));

        List<Map<String, Object>> fv = new ArrayList<>();
        for (FulfillmentOrder f : fulfillments.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            fv.add(fulfillment(f, lineNumber, groupNumber, resById));
        }
        v.put("fulfillments", fv);

        List<Map<String, Object>> cv = new ArrayList<>();
        for (InventoryCommand c : commands.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            Map<String, Object> m = command(c);
            NetworkReservation r = resById.get(c.getReservationId());
            if (r != null) {
                m.put("lineNumber", lineNumber.get(r.getOrderLineId()));
                m.put("allocationKey", r.getReservationKey());
            }
            cv.add(m);
        }
        v.put("inventoryCommands", cv);
        Map<String, Long> summary = new LinkedHashMap<>();
        for (InventoryCommand.Status st : InventoryCommand.Status.values()) {
            summary.put(st.name(), cv.stream().filter(m -> st.name().equals(m.get("status"))).count());
        }
        v.put("commandSummary", summary);
        v.put("openBackorders", lv.stream().map(m -> (BigDecimal) m.getOrDefault("backorderedQty", BigDecimal.ZERO))
                .anyMatch(q -> q.signum() > 0));

        List<Map<String, Object>> xv = new ArrayList<>();
        if (!lineIds.isEmpty()) {
            for (OrderCancellation c : cancellations.findByTenantIdAndOrderLineIdInOrderById(t, lineIds)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("lineNumber", lineNumber.get(c.getOrderLineId()));
                m.put("quantity", c.getQuantity());
                m.put("reasonCode", c.getReasonCode());
                m.put("comment", c.getComment());
                m.put("requestKey", c.getRequestKey());
                m.put("status", c.getStatus());
                m.put("at", c.getRequestedAt());
                m.put("by", c.getCreatedBy());
                xv.add(m);
            }
        }
        v.put("cancellations", xv);

        List<Map<String, Object>> rv = new ArrayList<>();
        for (OrderRevision r : revisions.findByTenantIdAndOrderIdOrderByRevision(t, o.getId())) {
            rv.add(Map.of("revision", r.getRevision(), "at", r.getChangedAt(), "by", r.getCreatedBy()));
        }
        v.put("revisions", rv);
        List<Map<String, Object>> sv = new ArrayList<>();
        for (OrderStatusHistory h : history.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            sv.add(history(h.getOldStatus(), h.getNewStatus(), h.getReasonCode(), h.getComment(), h.getChangedAt(), h.getCreatedBy()));
        }
        v.put("history", sv);
        return v;
    }

    /** The snapshot of one revision, as stored. */
    public String revision(String tenant, String number, int revision) {
        String t = tenants.read(tenant).tenantId();
        OrderHeader o = orders.findByTenantIdAndOrderNumber(t, number).orElseThrow(() -> new ApiException.NotFound("Order", number));
        return revisions.findByTenantIdAndOrderIdAndRevision(t, o.getId(), revision)
                .orElseThrow(() -> new ApiException.NotFound("Revision", number + "/" + revision)).getSnapshot();
    }

    private Map<Long, OrderState.LineFigures> figures(OrderHeader o, List<OrderLine> ls) {
        return state.figures(o, ls);
    }

    // ------------------------------------------------------------------ fulfillment orders

    public PageResponse<Map<String, Object>> fulfillments(String tenant, String status, String facility, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(fulfillments.search(t, parse(FulfillmentOrder.Status.class, status, "status"), blank(facility), like(q),
                Paging.of(page, size, NEWEST)), f -> fulfillmentFull(t, f));
    }

    public Map<String, Object> fulfillment(String tenant, String number) {
        String t = tenants.read(tenant).tenantId();
        return fulfillmentFull(t, fulfillments.findByTenantIdAndFulfillmentNumber(t, number)
                .orElseThrow(() -> new ApiException.NotFound("Fulfillment order", number)));
    }

    public Map<String, Object> fulfillmentById(long id) {
        FulfillmentOrder f = fulfillments.findById(id).orElseThrow();
        return fulfillmentFull(f.getTenantId(), f);
    }

    private Map<String, Object> fulfillmentFull(String t, FulfillmentOrder f) {
        OrderHeader o = orders.findByTenantIdAndId(t, f.getOrderId()).orElseThrow();
        Map<Long, Integer> lineNumber = new HashMap<>();
        lines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId()).forEach(l -> lineNumber.put(l.getId(), l.getLineNumber()));
        Map<Long, Integer> groupNumber = new HashMap<>();
        groups.findByTenantIdAndOrderIdOrderByGroupNumber(t, o.getId()).forEach(g -> groupNumber.put(g.getId(), g.getGroupNumber()));
        Map<Long, NetworkReservation> resById = new HashMap<>();
        if (!lineNumber.isEmpty()) {
            reservations.findByTenantIdAndOrderLineIdInOrderById(t, lineNumber.keySet()).forEach(r -> resById.put(r.getId(), r));
        }
        Map<String, Object> v = fulfillment(f, lineNumber, groupNumber, resById);
        v.put("orderNumber", o.getOrderNumber());
        v.put("orderStatus", o.getStatus().name());
        return v;
    }

    private Map<String, Object> fulfillment(FulfillmentOrder f, Map<Long, Integer> lineNumber, Map<Long, Integer> groupNumber,
                                            Map<Long, NetworkReservation> resById) {
        String t = f.getTenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", f.getId());
        v.put("fulfillmentNumber", f.getFulfillmentNumber());
        v.put("status", f.getStatus().name());
        v.put("facilityCode", f.getFacilityRef());
        v.put("fulfillmentMethod", f.getFulfillmentMethod());
        v.put("groupNumber", groupNumber.get(f.getGroupId()));
        v.put("releasedAt", f.getReleaseAt());
        v.put("promiseAt", f.getPromiseAt());
        v.put("deliveredOn", f.getDeliveredOn());
        v.put("receivedBy", f.getReceivedBy());
        v.put("deliveryNote", f.getDeliveryNote());
        Map<Long, OrderLine> ol = new HashMap<>();
        List<Map<String, Object>> lv = new ArrayList<>();
        for (FulfillmentLine l : fulfillmentLines.findByTenantIdAndFulfillmentIdOrderById(t, f.getId())) {
            OrderLine line = ol.computeIfAbsent(l.getOrderLineId(), id -> lines.findByTenantIdAndId(t, id).orElseThrow());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("lineNumber", lineNumber.get(l.getOrderLineId()));
            m.put("itemCode", line.getItemRef());
            m.put("quantity", l.getQuantity());
            m.put("shippedQty", l.getShippedQty());
            m.put("openQty", l.getQuantity().subtract(l.getShippedQty()));
            m.put("uomCode", line.getUomCode());
            NetworkReservation r = resById.get(l.getReservationId());
            m.put("allocationKey", r == null ? null : r.getReservationKey());
            m.put("status", l.getStatus().name());
            lv.add(m);
        }
        v.put("lines", lv);
        List<Map<String, Object>> dv = new ArrayList<>();
        for (FulfillmentDispatch d : dispatches.findByTenantIdAndFulfillmentIdOrderById(t, f.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("commandId", OrderJournal.uuid(d.getCommandId()).toString());
            m.put("targetSystem", d.getTargetSystem());
            m.put("status", d.getStatus());
            m.put("sentAt", d.getSentAt());
            m.put("acceptedAt", d.getAcceptedAt());
            m.put("externalReference", d.getExternalFulfillmentRef());
            dv.add(m);
        }
        v.put("handoff", dv);
        v.put("createdBy", f.getCreatedBy());
        v.put("updatedAt", f.getUpdatedAt());
        v.put("version", f.version());
        return v;
    }

    // ------------------------------------------------------------------ follow-up lists

    /** Open backorders of the tenant, newest first, with the order and line they belong to. */
    public PageResponse<Map<String, Object>> backorders(String tenant, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(backorders.findByTenantIdAndStatus(t, Backorder.Status.OPEN, Paging.of(page, size, NEWEST)), b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.getId());
            m.put("quantity", b.getQuantity());
            m.put("status", b.getStatus().name());
            m.put("createdAt", b.getCreatedAt());
            m.put("expectedSupplyAt", b.getExpectedSupplyAt());
            lines.findByTenantIdAndId(t, b.getOrderLineId()).ifPresent(l -> {
                m.put("lineNumber", l.getLineNumber());
                m.put("itemCode", l.getItemRef());
                m.put("uomCode", l.getUomCode());
                orders.findByTenantIdAndId(t, l.getOrderId()).ifPresent(o -> m.put("orderNumber", o.getOrderNumber()));
            });
            groups.findByTenantIdAndId(t, b.getGroupId()).ifPresent(g -> m.put("facilityCode", g.getShipFromFacilityRef()));
            return m;
        });
    }

    /** FAILED inventory commands of the tenant: what an order manager must look at. */
    public PageResponse<Map<String, Object>> failedCommands(String tenant, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        return PageResponse.of(commands.findByTenantIdAndStatus(t, InventoryCommand.Status.FAILED, Paging.of(page, size, NEWEST)), c -> {
            Map<String, Object> m = command(c);
            orders.findByTenantIdAndId(t, c.getOrderId()).ifPresent(o -> m.put("orderNumber", o.getOrderNumber()));
            reservations.findByTenantIdAndId(t, c.getReservationId()).ifPresent(r -> {
                m.put("allocationKey", r.getReservationKey());
                lines.findByTenantIdAndId(t, r.getOrderLineId()).ifPresent(l -> m.put("lineNumber", l.getLineNumber()));
            });
            return m;
        });
    }

    static Map<String, Object> command(InventoryCommand c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("commandId", OrderJournal.uuid(c.getCommandId()).toString());
        m.put("commandType", c.getCommandType().name());
        m.put("quantity", c.getQuantity());
        m.put("status", c.getStatus().name());
        m.put("result", c.getResultQty());
        m.put("attempts", c.getAttempts());
        m.put("lastError", c.getLastError());
        m.put("nextAttemptAt", c.getNextAttemptAt());
        m.put("submittedAt", c.getSubmittedAt());
        m.put("confirmedAt", c.getConfirmedAt());
        m.put("onBehalfOf", c.getOnBehalfOf());
        return m;
    }

    // ------------------------------------------------------------------ dashboard

    public Map<String, Object> dashboard(String tenant) {
        String t = tenants.read(tenant).tenantId();
        Map<String, Object> v = new LinkedHashMap<>();
        Map<String, Object> o = new LinkedHashMap<>();
        for (OrderHeader.Status s : OrderHeader.Status.values()) {
            o.put(s.name(), orders.countByTenantIdAndStatus(t, s));
        }
        v.put("orders", o);
        v.put("activeHolds", holds.countByTenantIdAndStatus(t, OrderHold.Status.ACTIVE));
        v.put("openBackorders", backorders.countByTenantIdAndStatus(t, Backorder.Status.OPEN));
        Map<String, Object> c = new LinkedHashMap<>();
        for (InventoryCommand.Status s : InventoryCommand.Status.values()) {
            c.put(s.name(), commands.countByTenantIdAndStatus(t, s));
        }
        v.put("inventoryCommands", c);
        Map<String, Object> f = new LinkedHashMap<>();
        for (FulfillmentOrder.Status s : FulfillmentOrder.Status.values()) {
            f.put(s.name(), fulfillments.countByTenantIdAndStatus(t, s));
        }
        v.put("fulfillmentOrders", f);
        return v;
    }

    // ------------------------------------------------------------------ helpers

    private Map<Long, String> channelCodes(String tenantId) {
        Map<Long, String> m = new HashMap<>();
        channels.findByTenantIdOrderByCode(tenantId).forEach(c -> m.put(c.getId(), c.getCode()));
        return m;
    }

    private static Map<String, Object> history(String from, String to, String reason, String comment, Instant at, String by) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("from", from);
        m.put("to", to);
        m.put("reason", reason);
        m.put("comment", comment);
        m.put("at", at);
        m.put("by", by);
        return m;
    }

    static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException.BadRequest("INVALID_FILTER", field + " must be one of " + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private static String like(String s) {
        return s == null || s.isBlank() ? null : "%" + s.trim().toLowerCase(Locale.ROOT) + "%";
    }
}
