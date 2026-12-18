package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.AddressBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ChargeBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.LineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ScheduleBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.TaxBody;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.PurchaseOrderType;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PoCharge;
import com.rollingstone.scm.purchaseorder.order.PoTaxDetail;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderAddress;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;
import com.rollingstone.scm.purchaseorder.remote.RemoteServices;
import com.rollingstone.scm.purchaseorder.remote.RemoteServices.Ref;
import com.rollingstone.scm.purchaseorder.remote.RemoteServices.SourcedItem;
import com.rollingstone.scm.purchaseorder.remote.RemoteServices.SupplierInfo;

/**
 * Turns a request into checked order content and writes it:
 * <ul>
 *   <li>every code is checked with its owner in one call per service (organization, legal entity, currency, payment
 *       term, incoterm, facilities, countries, items), the supplier and its site with supplier-service;</li>
 *   <li>a line's purchase unit comes from what the supplier sources (its SKU): CS24 holds 24 base units. An item the
 *       supplier does not source may still be bought in its base unit, but then the price must be given;</li>
 *   <li>a price left out is the supplier's contract price for that quantity on the order date (quantity breaks);
 *       the contract price is kept on the line either way, so a buyer paying more is visible;</li>
 *   <li>amounts: gross = quantity x price (to the cent), taxable = gross - discount, tax = taxable x rate per tax,
 *       line total = taxable + tax; order: grand total = subtotal + tax + charges - discounts.</li>
 * </ul>
 */
@Component
public class OrderBuilder {

    /** The checked header of an order. */
    public record Header(PurchaseOrderType type, String organization, String legalEntity, SupplierInfo supplier, String site, String currency,
                         String paymentTerm, String incoterm, LocalDate orderDate) {
    }

    record TaxDraft(String code, String jurisdiction, BigDecimal rate) {
    }

    record ScheduleDraft(String facility, BigDecimal quantity, LocalDate deliveryDate, LocalDate shipDate, String shipTo) {
    }

    /** A checked line, not yet written. */
    record LineDraft(int lineNumber, String item, String sku, String description, BigDecimal quantity, String uom, BigDecimal baseUnits,
                     BigDecimal unitPrice, BigDecimal contractPrice, BigDecimal discount, List<TaxDraft> taxes, List<ScheduleDraft> schedules) {
    }

    /** Everything of a whole order request, checked. */
    public record Draft(Header header, List<LineDraft> lines, List<AddressBody> addresses, List<ChargeBody> charges) {
    }

    private final RemoteServices remote;
    private final PurchaseOrderType.Repository types;
    private final PurchaseOrderLine.Repository lines;
    private final DeliverySchedule.Repository schedules;
    private final PoTaxDetail.Repository taxes;
    private final PoCharge.Repository charges;
    private final PurchaseOrderAddress.Repository addresses;

    public OrderBuilder(RemoteServices remote, PurchaseOrderType.Repository types, PurchaseOrderLine.Repository lines,
                        DeliverySchedule.Repository schedules, PoTaxDetail.Repository taxes, PoCharge.Repository charges,
                        PurchaseOrderAddress.Repository addresses) {
        this.remote = remote;
        this.types = types;
        this.lines = lines;
        this.schedules = schedules;
        this.taxes = taxes;
        this.charges = charges;
        this.addresses = addresses;
    }

    // ------------------------------------------------------------------ checking

    /** Checks a whole order request (create, or replace a draft). */
    public Draft check(CommandRunner.Ctx ctx, OrderBody b) {
        LocalDate orderDate = b.orderDate() == null ? LocalDate.ofInstant(ctx.now(), java.time.ZoneOffset.UTC) : b.orderDate();
        List<AddressBody> addressList = b.addresses() == null ? List.of() : b.addresses();
        Set<String> seenAddress = new HashSet<>();
        Set<String> shipTo = new HashSet<>();
        for (AddressBody a : addressList) {
            OrderRules.parse(PurchaseOrderAddress.Role.class, a.role(), "addresses.role");
            if (!seenAddress.add(a.role().toUpperCase(Locale.ROOT) + "|" + a.code())) {
                throw new ApiException.BusinessRule("DUPLICATE_ADDRESS", "addresses: " + a.role() + " " + a.code() + " is given twice");
            }
            if ("SHIP_TO".equalsIgnoreCase(a.role())) {
                shipTo.add(a.code());
            }
        }
        List<Ref> refs = new ArrayList<>(List.of(Ref.organization(b.organizationCode(), "organizationCode"),
                Ref.legalEntity(b.legalEntityCode(), "legalEntityCode"), Ref.currency(b.currencyCode(), "currencyCode"),
                Ref.paymentTerm(b.paymentTermCode(), "paymentTermCode"), Ref.incoterm(b.incotermCode(), "incotermCode")));
        addressList.forEach(a -> refs.add(Ref.country(a.countryCode(), "addresses.countryCode")));
        for (LineBody l : b.lines()) {
            refs.add(Ref.item(l.itemCode(), "lines.itemCode"));
            schedulesOf(l).forEach(s -> refs.add(Ref.facility(s.facilityCode(), "lines.schedules.facilityCode")));
        }
        remote.requireActive(ctx.tenantId(), refs);
        Header h = header(ctx, b, orderDate);
        List<LineDraft> drafts = new ArrayList<>();
        Set<Integer> numbers = new HashSet<>();
        int next = 1;
        for (LineBody l : b.lines()) {
            int n = l.lineNumber() == null ? next : l.lineNumber();
            if (!numbers.add(n)) {
                throw new ApiException.BusinessRule("DUPLICATE_LINE_NUMBER", "lines: line " + n + " is given twice");
            }
            next = Math.max(next, n) + 1;
            drafts.add(line(ctx, h, l, n, shipTo));
        }
        for (ChargeBody c : b.charges() == null ? List.<ChargeBody>of() : b.charges()) {
            OrderRules.parse(PoCharge.Type.class, c.chargeType(), "charges.chargeType");
            if (c.lineNumber() != null && !numbers.contains(c.lineNumber())) {
                throw new ApiException.BusinessRule("UNKNOWN_LINE", "charges.lineNumber: the order has no line " + c.lineNumber());
            }
        }
        return new Draft(h, drafts, addressList, b.charges() == null ? List.of() : b.charges());
    }

    private Header header(CommandRunner.Ctx ctx, OrderBody b, LocalDate orderDate) {
        PurchaseOrderType type = types.findByTenantIdAndCode(ctx.tenantId(), b.orderTypeCode().trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.BusinessRule("INVALID_REFERENCE", "orderTypeCode: there is no purchase order type '"
                        + b.orderTypeCode() + "'"));
        if (!type.isActive()) {
            throw new ApiException.BusinessRule("INVALID_REFERENCE", "orderTypeCode: purchase order type " + type.getCode() + " is "
                    + type.getLifecycleStatus());
        }
        SupplierInfo s = remote.supplier(ctx.tenantId(), b.supplierCode(), "supplierCode");
        if (s.known()) {
            if (!s.active()) {
                throw new ApiException.BusinessRule("INVALID_REFERENCE", "supplierCode: supplier " + s.code() + " is not ACTIVE in the supplier master");
            }
            Boolean siteActive = s.sites().get(b.supplierSiteCode());
            if (siteActive == null) {
                throw new ApiException.BusinessRule("UNKNOWN_SUPPLIER_SITE", "supplierSiteCode: supplier " + s.code() + " has no site '"
                        + b.supplierSiteCode() + "' (it has " + String.join(", ", s.sites().keySet()) + ")");
            }
            if (!siteActive) {
                throw new ApiException.BusinessRule("SUPPLIER_SITE_NOT_ACTIVE", "supplierSiteCode: site " + b.supplierSiteCode() + " of "
                        + s.code() + " is not ACTIVE");
            }
        }
        String paymentTerm = b.paymentTermCode();
        if (paymentTerm == null) {
            paymentTerm = s.paymentTerms().stream()
                    .filter(t -> t.legalEntityCode().equals(b.legalEntityCode()) && t.currencyCode().equals(b.currencyCode()))
                    .map(RemoteServices.PaymentTerm::paymentTermCode).findFirst().orElse(null);
        }
        return new Header(type, b.organizationCode(), b.legalEntityCode(), s, b.supplierSiteCode(), b.currencyCode(), paymentTerm,
                b.incotermCode(), orderDate);
    }

    private static List<ScheduleBody> schedulesOf(LineBody l) {
        if (l.schedules() != null && !l.schedules().isEmpty()) {
            return l.schedules();
        }
        if (l.facilityCode() == null || l.deliveryDate() == null) {
            return List.of();
        }
        return List.of(new ScheduleBody(l.facilityCode(), l.quantity(), l.deliveryDate(), null, null));
    }

    /** Checks one line against the header: sourcing, unit, price, discount, taxes, deliveries. */
    LineDraft line(CommandRunner.Ctx ctx, Header h, LineBody l, int lineNumber, Set<String> shipToCodes) {
        String at = "line " + lineNumber + ": ";
        String item = l.itemCode().trim().toUpperCase(Locale.ROOT);
        RemoteServices.ItemInfo info = remote.item(ctx.tenantId(), item, "lines.itemCode");
        SourcedItem source = source(h.supplier(), item, l.supplierSku(), l.uomCode(), at);
        String uom;
        BigDecimal baseUnits;
        if (source != null) {
            uom = source.purchaseUom();
            baseUnits = source.baseUnitsPerPurchaseUom();
            if (l.uomCode() != null && !l.uomCode().equals(uom)) {
                throw new ApiException.BusinessRule("PURCHASE_UNIT_MISMATCH", at + h.supplier().code() + " sells " + item + " as "
                        + source.supplierSku() + " in " + uom + ", not " + l.uomCode());
            }
        } else {
            uom = l.uomCode() != null ? l.uomCode() : info.baseUom();
            if (uom == null) {
                throw new ApiException.BusinessRule("UOM_REQUIRED", at + "uomCode is needed (the item's base unit is not known)");
            }
            if (info.baseUom() != null && !uom.equals(info.baseUom())) {
                throw new ApiException.BusinessRule("PURCHASE_UNIT_MISMATCH", at + h.supplier().code() + " does not source " + item
                        + ", so it can only be ordered in its base unit " + info.baseUom() + ", not " + uom);
            }
            baseUnits = BigDecimal.ONE;
        }
        BigDecimal contractPrice = null;
        String contractCurrency = null;
        if (source != null) {
            RemoteServices.Price p = remote.price(ctx.tenantId(), h.supplier().code(), source.supplierSku(), l.quantity(), h.orderDate());
            if (p.found()) {
                contractCurrency = p.currencyCode();
                contractPrice = h.currency().equals(p.currencyCode()) ? p.unitPrice() : null;
            }
        }
        BigDecimal price = l.unitPrice() != null ? l.unitPrice() : contractPrice;
        if (price == null) {
            throw new ApiException.BusinessRule("PRICE_REQUIRED", at + "unitPrice is needed: " + (source == null
                    ? h.supplier().code() + " does not source " + item
                    : contractCurrency != null ? "the contract price is in " + contractCurrency + ", the order in " + h.currency()
                    : "there is no contract price for " + OrderRules.text(l.quantity()) + " " + uom + " on " + h.orderDate()));
        }
        BigDecimal discount = OrderRules.nz(l.discountAmount());
        if (discount.compareTo(OrderRules.money(l.quantity().multiply(price))) > 0) {
            throw new ApiException.BusinessRule("DISCOUNT_TOO_LARGE", at + "the discount is more than quantity x price");
        }
        List<TaxDraft> taxDrafts = new ArrayList<>();
        Set<String> taxKeys = new HashSet<>();
        for (TaxBody t : l.taxes() == null ? List.<TaxBody>of() : l.taxes()) {
            if (!taxKeys.add(t.taxCode() + "|" + t.jurisdictionCode())) {
                throw new ApiException.BusinessRule("DUPLICATE_TAX", at + "tax " + t.taxCode() + " in " + t.jurisdictionCode() + " is given twice");
            }
            taxDrafts.add(new TaxDraft(t.taxCode(), t.jurisdictionCode(), t.rate()));
        }
        List<ScheduleBody> sched = schedulesOf(l);
        if (sched.isEmpty()) {
            throw new ApiException.BusinessRule("SCHEDULE_REQUIRED", at + "give schedules, or facilityCode and deliveryDate");
        }
        BigDecimal sum = BigDecimal.ZERO;
        List<ScheduleDraft> scheduleDrafts = new ArrayList<>();
        for (ScheduleBody s : sched) {
            if (s.deliveryDate().isBefore(h.orderDate())) {
                throw new ApiException.BusinessRule("DELIVERY_BEFORE_ORDER", at + "delivery on " + s.deliveryDate() + " is before the order date "
                        + h.orderDate());
            }
            if (s.shipDate() != null && s.shipDate().isAfter(s.deliveryDate())) {
                throw new ApiException.BusinessRule("SHIP_AFTER_DELIVERY", at + "ship date " + s.shipDate() + " is after delivery " + s.deliveryDate());
            }
            if (s.shipToAddressCode() != null && !shipToCodes.contains(s.shipToAddressCode())) {
                throw new ApiException.BusinessRule("UNKNOWN_ADDRESS", at + "there is no SHIP_TO address " + s.shipToAddressCode() + " on the order");
            }
            sum = sum.add(s.quantity());
            scheduleDrafts.add(new ScheduleDraft(s.facilityCode(), s.quantity(), s.deliveryDate(), s.shipDate(), s.shipToAddressCode()));
        }
        if (sum.compareTo(l.quantity()) != 0) {
            throw new ApiException.BusinessRule("SCHEDULE_QUANTITY_MISMATCH", at + "the schedules add up to " + OrderRules.text(sum)
                    + ", the line orders " + OrderRules.text(l.quantity()));
        }
        String description = l.description() != null && !l.description().isBlank() ? l.description().trim()
                : info.name() != null ? info.name() : item;
        return new LineDraft(lineNumber, item, source == null ? null : source.supplierSku(), description, l.quantity(), uom, baseUnits, price,
                contractPrice, discount, taxDrafts, scheduleDrafts);
    }

    /** Which of the supplier's sourced items the line buys; null when it does not source the item (or nothing is known). */
    private static SourcedItem source(SupplierInfo s, String item, String sku, String uom, String at) {
        if (!s.known()) {
            return null;
        }
        List<SourcedItem> options = s.sourcesOf(item);
        if (sku != null) {
            return options.stream().filter(o -> o.supplierSku().equals(sku)).findFirst()
                    .orElseThrow(() -> new ApiException.BusinessRule("SUPPLIER_ITEM_MISMATCH", at + s.code() + " has no sourced item " + sku
                            + " for " + item + (options.isEmpty() ? "" : " (it has " + String.join(", ", options.stream().map(SourcedItem::supplierSku).toList()) + ")")));
        }
        if (options.size() > 1 && uom != null) {
            List<SourcedItem> byUnit = options.stream().filter(o -> o.purchaseUom().equals(uom)).toList();
            if (byUnit.size() == 1) {
                return byUnit.getFirst();
            }
        }
        if (options.size() > 1) {
            throw new ApiException.BusinessRule("SUPPLIER_SKU_REQUIRED", at + s.code() + " sells " + item + " as "
                    + String.join(", ", options.stream().map(o -> o.supplierSku() + " (" + o.purchaseUom() + ")").toList()) + ": give supplierSku");
        }
        return options.isEmpty() ? null : options.getFirst();
    }

    // ------------------------------------------------------------------ writing

    /** Writes the header values of a checked draft onto the order (create, or replace a draft). */
    public void applyHeader(PurchaseOrder po, Header h) {
        po.setOrderTypeId(h.type().getId());
        po.setOrganizationRef(h.organization());
        po.setLegalEntityRef(h.legalEntity());
        po.setSupplierRef(h.supplier().code());
        po.setSupplierSiteRef(h.site());
        po.setCurrencyCode(h.currency());
        po.setPaymentTermCode(h.paymentTerm());
        po.setIncotermCode(h.incoterm());
        po.setOrderDate(h.orderDate());
    }

    /** Removes the content of a draft before it is written again (PUT replaces the whole order). */
    public void clear(PurchaseOrder po) {
        String t = po.getTenantId();
        taxes.deleteAllInBatch(taxes.findByTenantIdAndPoIdOrderById(t, po.getId()));
        charges.deleteAllInBatch(charges.findByTenantIdAndPoIdOrderById(t, po.getId()));
        schedules.deleteAllInBatch(schedules.findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(t, po.getId()));
        lines.deleteAllInBatch(lines.findByTenantIdAndPoIdOrderByLineNumber(t, po.getId()));
        addresses.deleteAllInBatch(addresses.findByTenantIdAndPoIdOrderById(t, po.getId()));
        lines.flush();
    }

    /** Writes addresses, lines with their schedules and taxes, and charges; then the amounts. */
    public void write(CommandRunner.Ctx ctx, PurchaseOrder po, Draft d) {
        Map<String, Long> shipTo = new HashMap<>();
        for (AddressBody a : d.addresses()) {
            PurchaseOrderAddress e = new PurchaseOrderAddress(ctx.tenantId(), po.getId());
            e.setAddressRole(PurchaseOrderAddress.Role.valueOf(a.role().trim().toUpperCase(Locale.ROOT)));
            e.setAddressCode(a.code());
            e.setPartyName(a.partyName().trim());
            e.setLine1(a.line1().trim());
            e.setLine2(a.line2());
            e.setCity(a.city().trim());
            e.setSubdivision(a.subdivision());
            e.setPostalCode(a.postalCode());
            e.setCountryCode(a.countryCode());
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            addresses.save(e);
            if (e.getAddressRole() == PurchaseOrderAddress.Role.SHIP_TO) {
                shipTo.put(a.code(), e.getId());
            }
        }
        addresses.flush();
        Map<Integer, Long> lineIds = new LinkedHashMap<>();
        for (LineDraft l : d.lines()) {
            lineIds.put(l.lineNumber(), writeLine(ctx, po, d.header().type(), l, shipTo).getId());
        }
        for (ChargeBody c : d.charges()) {
            PoCharge e = new PoCharge(ctx.tenantId(), po.getId());
            e.setPoLineId(c.lineNumber() == null ? null : lineIds.get(c.lineNumber()));
            e.setChargeCode(c.chargeCode());
            e.setChargeType(PoCharge.Type.valueOf(c.chargeType().trim().toUpperCase(Locale.ROOT)));
            e.setAmount(OrderRules.money(c.amount()));
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            charges.save(e);
        }
        charges.flush();
        recompute(ctx, po);
    }

    /** Writes one checked line (also a line added by a change). */
    PurchaseOrderLine writeLine(CommandRunner.Ctx ctx, PurchaseOrder po, PurchaseOrderType type, LineDraft l, Map<String, Long> shipTo) {
        PurchaseOrderLine line = new PurchaseOrderLine(ctx.tenantId(), po.getId(), l.lineNumber());
        line.setItemRef(l.item());
        line.setSupplierItemRef(l.sku());
        line.setItemDescription(l.description().length() > 200 ? l.description().substring(0, 200) : l.description());
        line.setOrderedQty(l.quantity());
        line.setCancelledQty(BigDecimal.ZERO);
        line.setReceivedQty(BigDecimal.ZERO);
        line.setUomCode(l.uom());
        line.setBaseUnitsPerUom(l.baseUnits());
        line.setUnitPrice(l.unitPrice());
        line.setContractUnitPrice(l.contractPrice());
        line.setDiscountAmount(OrderRules.money(l.discount()));
        line.setTaxAmount(BigDecimal.ZERO);
        line.setLineTotal(BigDecimal.ZERO);
        line.setStatus(PurchaseOrderLine.Status.OPEN);
        line.setOverReceiptPct(type.getOverReceiptPct());
        line.setUnderReceiptPct(type.getUnderReceiptPct());
        line.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        lines.saveAndFlush(line);
        int n = 1;
        for (ScheduleDraft s : l.schedules()) {
            DeliverySchedule e = new DeliverySchedule(ctx.tenantId(), po.getId(), line.getId(), n++);
            e.setDestinationFacilityRef(s.facility());
            e.setShipToAddressId(s.shipTo() == null ? null : shipTo.get(s.shipTo()));
            e.setScheduledQty(s.quantity());
            e.setCancelledQty(BigDecimal.ZERO);
            e.setReceivedQty(BigDecimal.ZERO);
            e.setRequestedShipDate(s.shipDate());
            e.setRequestedDeliveryDate(s.deliveryDate());
            e.setStatus(DeliverySchedule.Status.OPEN);
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            schedules.save(e);
        }
        for (TaxDraft t : l.taxes()) {
            PoTaxDetail e = new PoTaxDetail(ctx.tenantId(), po.getId(), line.getId());
            e.setTaxCode(t.code());
            e.setJurisdictionCode(t.jurisdiction());
            e.setTaxRate(t.rate());
            e.setTaxableAmount(BigDecimal.ZERO);
            e.setTaxAmount(BigDecimal.ZERO);
            e.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            taxes.save(e);
        }
        schedules.flush();
        return line;
    }

    /**
     * Recomputes every amount of the order from its lines (net of cancellations), taxes and charges. A discount larger
     * than what is left of a line after cancellations counts only up to that.
     */
    public void recompute(CommandRunner.Ctx ctx, PurchaseOrder po) {
        String t = po.getTenantId();
        Map<Long, List<PoTaxDetail>> taxesByLine = new HashMap<>();
        taxes.findByTenantIdAndPoIdOrderById(t, po.getId()).forEach(x -> taxesByLine.computeIfAbsent(x.getPoLineId(), k -> new ArrayList<>()).add(x));
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal discountTotal = BigDecimal.ZERO;
        BigDecimal taxTotal = BigDecimal.ZERO;
        for (PurchaseOrderLine l : lines.findByTenantIdAndPoIdOrderByLineNumber(t, po.getId())) {
            BigDecimal gross = OrderRules.money(l.netOrdered().multiply(l.getUnitPrice()));
            BigDecimal discount = l.getDiscountAmount().min(gross);
            BigDecimal taxable = gross.subtract(discount);
            BigDecimal lineTax = BigDecimal.ZERO;
            for (PoTaxDetail x : taxesByLine.getOrDefault(l.getId(), List.of())) {
                x.setTaxableAmount(taxable);
                x.setTaxAmount(OrderRules.money(taxable.multiply(x.getTaxRate())));
                x.touch(ctx.who(), ctx.now());
                lineTax = lineTax.add(x.getTaxAmount());
            }
            l.setTaxAmount(lineTax);
            l.setLineTotal(taxable.add(lineTax));
            subtotal = subtotal.add(gross);
            discountTotal = discountTotal.add(discount);
            taxTotal = taxTotal.add(lineTax);
        }
        BigDecimal chargeTotal = charges.findByTenantIdAndPoIdOrderById(t, po.getId()).stream().map(PoCharge::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        po.setSubtotal(subtotal);
        po.setDiscountTotal(discountTotal);
        po.setTaxTotal(taxTotal);
        po.setChargeTotal(chargeTotal);
        po.setGrandTotal(subtotal.add(taxTotal).add(chargeTotal).subtract(discountTotal));
    }
}
