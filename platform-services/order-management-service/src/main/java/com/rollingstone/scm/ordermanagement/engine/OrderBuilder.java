package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.AddressBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.GroupBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.LineBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.order.OrderAddress;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;
import com.rollingstone.scm.ordermanagement.order.OrderLineDelivery;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices.ItemUnit;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices.Ref;

/**
 * Turns an order body into a draft: checks everything that needs another service BEFORE the transaction (channel,
 * customer account, legal entity, currency, facilities, countries, items and their units), then writes the order's
 * addresses, delivery groups, lines and totals inside it. Amounts are rounded to 2 decimals; grand total = subtotal +
 * tax + freight - discount and may not be negative.
 */
@Component
public class OrderBuilder {

    static final Set<String> TO_STORE = Set.of("PICKUP_IN_STORE", "SHIP_TO_STORE");

    /** A delivery group as it will be stored. */
    record Group(int number, String shipFrom, String method, String serviceLevel, String destination, GroupBody body) {
    }

    /** A line as it will be stored. */
    record Line(int number, LineBody body, ItemUnit unit, int group) {
    }

    /** Everything checked: what the transaction writes. */
    record Plan(SalesChannel channel, String orderType, String customer, String legalEntity, String currency, List<Group> groups,
                List<Line> lines, BigDecimal subtotal, BigDecimal tax, BigDecimal freight, BigDecimal discount, BigDecimal grand) {
    }

    private final SalesChannel.Repository channels;
    private final RemoteServices remote;
    private final OrderAddress.Repository addresses;
    private final OrderDeliveryGroup.Repository groups;
    private final OrderLine.Repository lines;
    private final OrderLineDelivery.Repository deliveries;

    public OrderBuilder(SalesChannel.Repository channels, RemoteServices remote, OrderAddress.Repository addresses,
                        OrderDeliveryGroup.Repository groups, OrderLine.Repository lines, OrderLineDelivery.Repository deliveries) {
        this.channels = channels;
        this.remote = remote;
        this.addresses = addresses;
        this.groups = groups;
        this.lines = lines;
        this.deliveries = deliveries;
    }

    /** Every check that needs another service or the setup; throws 422 naming the field. */
    Plan plan(String tenantId, OrderBody b) {
        SalesChannel channel = channels.findByTenantIdAndCode(tenantId, up(b.channelCode()))
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_CHANNEL", "channelCode: there is no sales channel " + b.channelCode()));
        if (!channel.isActive()) {
            throw new ApiException.BusinessRule("CHANNEL_NOT_ACTIVE", "channelCode: sales channel " + channel.getCode() + " is " + channel.getLifecycleStatus());
        }
        String type = b.orderType() == null ? "STANDARD" : up(b.orderType());
        if (!OrderRequests.ORDER_TYPES.contains(type)) {
            throw new ApiException.BusinessRule("UNKNOWN_ORDER_TYPE", "orderType must be one of " + OrderRequests.ORDER_TYPES);
        }

        List<Group> gs = new ArrayList<>();
        List<GroupBody> given = b.deliveryGroups() == null || b.deliveryGroups().isEmpty()
                ? List.of(new GroupBody(1, null, null, null, null, null, null)) : b.deliveryGroups();
        Set<Integer> numbers = new HashSet<>();
        for (GroupBody g : given) {
            String f = "deliveryGroups[" + g.groupNumber() + "]";
            if (!numbers.add(g.groupNumber())) {
                throw new ApiException.BusinessRule("DUPLICATE_GROUP", f + ": group " + g.groupNumber() + " is given twice");
            }
            String shipFrom = g.shipFromFacilityCode() != null ? up(g.shipFromFacilityCode()) : channel.getDefaultFacilityRef();
            if (shipFrom == null) {
                throw new ApiException.BusinessRule("SHIP_FROM_REQUIRED", f + ".shipFromFacilityCode: channel " + channel.getCode()
                        + " has no default facility, so every delivery group must name the facility it ships from");
            }
            String method = g.fulfillmentMethod() == null ? "SHIP" : up(g.fulfillmentMethod());
            if (!OrderRequests.FULFILLMENT_METHODS.contains(method)) {
                throw new ApiException.BusinessRule("UNKNOWN_FULFILLMENT_METHOD", f + ".fulfillmentMethod must be one of " + OrderRequests.FULFILLMENT_METHODS);
            }
            String level = g.serviceLevel() == null ? "STANDARD" : up(g.serviceLevel());
            if (!OrderRequests.SERVICE_LEVELS.contains(level)) {
                throw new ApiException.BusinessRule("UNKNOWN_SERVICE_LEVEL", f + ".serviceLevel must be one of " + OrderRequests.SERVICE_LEVELS);
            }
            String dest = g.destinationFacilityCode() == null ? null : up(g.destinationFacilityCode());
            if (TO_STORE.contains(method) && dest == null) {
                throw new ApiException.BusinessRule("DESTINATION_REQUIRED", f + ".destinationFacilityCode: " + method + " needs the store it goes to");
            }
            if (g.requestedStart() != null && g.requestedEnd() != null && g.requestedEnd().isBefore(g.requestedStart())) {
                throw new ApiException.BusinessRule("INVALID_WINDOW", f + ": requestedEnd is before requestedStart");
            }
            gs.add(new Group(g.groupNumber(), shipFrom, method, level, dest, g));
        }

        List<Line> ls = new ArrayList<>();
        Set<Integer> lineNumbers = new HashSet<>();
        int next = 1;
        for (LineBody l : b.lines()) {
            int n = l.lineNumber() != null ? l.lineNumber() : next;
            next = Math.max(next, n) + 1;
            String f = "lines[" + n + "]";
            if (!lineNumbers.add(n)) {
                throw new ApiException.BusinessRule("DUPLICATE_LINE", f + ": line number " + n + " is given twice");
            }
            int g = l.groupNumber() == null ? gs.getFirst().number() : l.groupNumber();
            if (gs.stream().noneMatch(x -> x.number() == g)) {
                throw new ApiException.BusinessRule("UNKNOWN_GROUP", f + ".groupNumber: there is no delivery group " + g);
            }
            if ("SAMPLE".equals(type) && l.unitPrice().signum() != 0) {
                throw new ApiException.BusinessRule("SAMPLE_HAS_NO_PRICE", f + ".unitPrice: a SAMPLE order is free (price 0)");
            }
            ItemUnit u = remote.itemUnit(tenantId, up(l.itemCode()), up(l.uomCode()), f + ".itemCode");
            ls.add(new Line(n, l, u, g));
        }

        List<Ref> refs = new ArrayList<>();
        refs.add(Ref.currency(b.currencyCode(), "currencyCode"));
        refs.add(Ref.legalEntity(up(b.legalEntityCode()), "legalEntityCode"));
        refs.add(Ref.country(b.shipTo().countryCode(), "shipTo.countryCode"));
        if (b.billTo() != null) {
            refs.add(Ref.country(b.billTo().countryCode(), "billTo.countryCode"));
        }
        for (Group g : gs) {
            refs.add(Ref.facility(g.shipFrom(), "deliveryGroups[" + g.number() + "].shipFromFacilityCode"));
            if (g.destination() != null) {
                refs.add(Ref.facility(g.destination(), "deliveryGroups[" + g.number() + "].destinationFacilityCode"));
            }
        }
        remote.requireActive(tenantId, refs);
        RemoteServices.Readiness account = remote.readiness(tenantId, b.customerAccountNumber().trim(), "customerAccountNumber");

        BigDecimal sub = BigDecimal.ZERO;
        for (Line l : ls) {
            sub = sub.add(l.body().quantity().multiply(l.body().unitPrice()));
        }
        sub = money(sub);
        BigDecimal tax = money(b.taxTotal());
        BigDecimal freight = money(b.freightTotal());
        BigDecimal discount = money(b.discountTotal());
        BigDecimal grand = sub.add(tax).add(freight).subtract(discount);
        if (grand.signum() < 0) {
            throw new ApiException.BusinessRule("NEGATIVE_TOTAL", "discountTotal: the discount " + discount.toPlainString()
                    + " is more than subtotal + tax + freight (" + sub.add(tax).add(freight).toPlainString() + ")");
        }
        return new Plan(channel, type, account.accountNumber(), up(b.legalEntityCode()), b.currencyCode(), gs, ls, sub, tax, freight, discount, grand);
    }

    /** Header fields from the plan (create and replace). */
    void header(OrderHeader o, Plan p, OrderBody b) {
        o.setChannelId(p.channel().getId());
        o.setCustomerRef(p.customer());
        o.setOrganizationRef(p.legalEntity());
        o.setOrderType(p.orderType());
        o.setCurrencyCode(p.currency());
        o.setSubtotal(p.subtotal());
        o.setTaxTotal(p.tax());
        o.setFreightTotal(p.freight());
        o.setDiscountTotal(p.discount());
        o.setGrandTotal(p.grand());
        o.setComment(b.comment() == null || b.comment().isBlank() ? null : b.comment().trim());
    }

    /** Writes addresses, groups, lines and the line-to-group rows of a saved order header. */
    void children(CommandRunner.Ctx ctx, OrderHeader o, Plan p, OrderBody b) {
        address(ctx, o, "SHIP_TO", b.shipTo());
        if (b.billTo() != null) {
            address(ctx, o, "BILL_TO", b.billTo());
        }
        Map<Integer, OrderDeliveryGroup> byNumber = new LinkedHashMap<>();
        for (Group g : p.groups()) {
            OrderDeliveryGroup d = new OrderDeliveryGroup(ctx.tenantId(), o.getId(), g.number());
            d.setShipFromFacilityRef(g.shipFrom());
            d.setFulfillmentMethod(g.method());
            d.setServiceLevel(g.serviceLevel());
            d.setDestinationFacilityRef(g.destination());
            d.setRequestedStart(g.body().requestedStart());
            d.setRequestedEnd(g.body().requestedEnd());
            d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            byNumber.put(g.number(), groups.save(d));
        }
        groups.flush();
        for (Line l : p.lines()) {
            OrderLine ol = new OrderLine(ctx.tenantId(), o.getId(), l.number());
            ol.setItemRef(l.unit().itemCode());
            ol.setOrderedQty(l.body().quantity());
            ol.setCancelledQty(BigDecimal.ZERO);
            ol.setFulfilledQty(BigDecimal.ZERO);
            ol.setUomCode(l.unit().uom());
            ol.setBaseUomCode(l.unit().baseUom());
            ol.setBaseUnitsPerUom(l.unit().baseUnitsPerUom());
            ol.setUnitPrice(l.body().unitPrice());
            ol.setStatus(OrderLine.Status.OPEN);
            ol.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            lines.saveAndFlush(ol);
            OrderLineDelivery d = new OrderLineDelivery(ctx.tenantId(), o.getId(), ol.getId(), byNumber.get(l.group()).getId(), l.body().quantity());
            d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            deliveries.save(d);
        }
        deliveries.flush();
    }

    /** Removes a draft's addresses, groups and lines (before they are written again). */
    void clear(OrderHeader o) {
        String t = o.getTenantId();
        deliveries.deleteAllInBatch(deliveries.findByTenantIdAndOrderIdOrderById(t, o.getId()));
        lines.deleteAllInBatch(lines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId()));
        groups.deleteAllInBatch(groups.findByTenantIdAndOrderIdOrderByGroupNumber(t, o.getId()));
        addresses.deleteAllInBatch(addresses.findByTenantIdAndOrderIdOrderById(t, o.getId()));
    }

    private void address(CommandRunner.Ctx ctx, OrderHeader o, String role, AddressBody a) {
        OrderAddress x = new OrderAddress(ctx.tenantId(), o.getId(), role);
        x.setName(a.name().trim());
        x.setLine1(a.line1().trim());
        x.setLine2(a.line2() == null || a.line2().isBlank() ? null : a.line2().trim());
        x.setCity(a.city().trim());
        x.setSubdivision(a.subdivision() == null || a.subdivision().isBlank() ? null : a.subdivision().trim());
        x.setPostalCode(a.postalCode() == null || a.postalCode().isBlank() ? null : a.postalCode().trim());
        x.setCountryCode(a.countryCode());
        x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        addresses.save(x);
    }

    static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    static String up(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
