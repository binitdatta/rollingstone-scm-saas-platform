package com.rollingstone.scm.supplier.functions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.supplier.catalog.HandlerRegistry;
import com.rollingstone.scm.supplier.catalog.MasterType;
import com.rollingstone.scm.supplier.catalog.TypeHandler;
import com.rollingstone.scm.supplier.catalog.handlers.Rules;
import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.*;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.remote.OwnerServices;
import com.rollingstone.scm.supplier.remote.OwnerServices.Ref;
import com.rollingstone.scm.supplier.tenant.TenantContext;

/**
 * Read models other services and people ask for, built from the records of one tenant:
 * <ul>
 *   <li>supplier profile: everything about one supplier on one page, with what it still needs (to become ACTIVE, to be
 *       qualified) and whether the tenant may order from it today;</li>
 *   <li>sourcing options for an item: which suppliers can deliver a quantity, to which facility, how fast, at what
 *       price break, with how much free capacity - what purchasing and replenishment ask before an order;</li>
 *   <li>the price of a sourced item for a quantity on a day (quantity breaks);</li>
 *   <li>certifications about to expire (supplier compliance monitoring).</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class SupplierFunctions {

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final Supplier.Repository suppliers;
    private final SupplierCategory.Repository categories;
    private final SupplierSite.Repository sites;
    private final SupplierAddress.Repository addresses;
    private final SupplierContact.Repository contacts;
    private final SupplierQualification.Repository qualifications;
    private final SupplierCertification.Repository certifications;
    private final SupplierRiskAssessment.Repository risks;
    private final SupplierContract.Repository contracts;
    private final SupplierPaymentTerm.Repository terms;
    private final SupplierBankReference.Repository banks;
    private final SupplierIntegrationProfile.Repository integrations;
    private final SupplierItem.Repository items;
    private final SupplierItemSite.Repository itemSites;
    private final SupplierLane.Repository lanes;
    private final SupplierCapacity.Repository capacities;
    private final SupplierItemPrice.Repository prices;
    private final OwnerServices owners;
    private final java.time.Clock clock;

    public SupplierFunctions(TenantContext tenants, HandlerRegistry handlers, Supplier.Repository suppliers, SupplierCategory.Repository categories,
                             SupplierSite.Repository sites, SupplierAddress.Repository addresses, SupplierContact.Repository contacts,
                             SupplierQualification.Repository qualifications, SupplierCertification.Repository certifications,
                             SupplierRiskAssessment.Repository risks, SupplierContract.Repository contracts, SupplierPaymentTerm.Repository terms,
                             SupplierBankReference.Repository banks, SupplierIntegrationProfile.Repository integrations, SupplierItem.Repository items,
                             SupplierItemSite.Repository itemSites, SupplierLane.Repository lanes, SupplierCapacity.Repository capacities,
                             SupplierItemPrice.Repository prices, OwnerServices owners, java.time.Clock clock) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.suppliers = suppliers;
        this.categories = categories;
        this.sites = sites;
        this.addresses = addresses;
        this.contacts = contacts;
        this.qualifications = qualifications;
        this.certifications = certifications;
        this.risks = risks;
        this.contracts = contracts;
        this.terms = terms;
        this.banks = banks;
        this.integrations = integrations;
        this.items = items;
        this.itemSites = itemSites;
        this.lanes = lanes;
        this.capacities = capacities;
        this.prices = prices;
        this.owners = owners;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ supplier profile

    public Map<String, Object> profile(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        Supplier s = supplier(t, code);
        LocalDate today = LocalDate.now(clock);
        Map<String, Object> p = new LinkedHashMap<>(view(MasterType.SUPPLIER, s));
        p.put("categoryName", categories.findById(s.getCategoryId()).map(SupplierCategory::getName).orElse(null));
        p.put("sites", live(sites.findByTenantIdAndSupplierId(t, s.getId()), MasterType.SUPPLIER_SITE));
        p.put("addresses", live(addresses.findByTenantIdAndSupplierId(t, s.getId()), MasterType.SUPPLIER_ADDRESS));
        p.put("contacts", live(contacts.findByTenantIdAndSupplierId(t, s.getId()), MasterType.SUPPLIER_CONTACT));
        p.put("qualifications", qualifications.findByTenantIdAndSupplierId(t, s.getId()).stream()
                .sorted(Comparator.comparing(SupplierQualification::getSubmittedAt).reversed()).map(q -> view(MasterType.SUPPLIER_QUALIFICATION, q)).toList());
        p.put("certifications", certifications.findByTenantIdAndSupplierId(t, s.getId()).stream().filter(Rules::live).map(c -> {
            Map<String, Object> v = view(MasterType.SUPPLIER_CERTIFICATION, c);
            v.put("expired", c.getExpiresOn() != null && !c.getExpiresOn().isAfter(today));
            v.put("daysLeft", c.getExpiresOn() == null ? null : ChronoUnit.DAYS.between(today, c.getExpiresOn()));
            return v;
        }).toList());
        List<SupplierRiskAssessment> assessments = risks.findByTenantIdAndSupplierId(t, s.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(SupplierRiskAssessment::getAssessedAt).reversed()).toList();
        p.put("riskAssessments", assessments.stream().map(r -> view(MasterType.SUPPLIER_RISK_ASSESSMENT, r)).toList());
        p.put("currentRisk", assessments.stream().filter(GovernedEntity::isActive).findFirst().map(r -> r.getRiskLevel().name()).orElse(null));

        List<SupplierContract> cs = contracts.findByTenantIdAndSupplierId(t, s.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(SupplierContract::getContractNumber).thenComparing(SupplierContract::getRevision)).toList();
        List<SupplierPaymentTerm> pts = terms.findByTenantIdAndSupplierId(t, s.getId()).stream().filter(Rules::live).toList();
        List<Ref> named = new ArrayList<>();
        cs.forEach(c -> named.add(Ref.legalEntity(c.getLegalEntityRef(), "legalEntityCode")));
        pts.forEach(x -> named.add(Ref.legalEntity(x.getLegalEntityRef(), "legalEntityCode")));
        Map<String, String> names = owners.names(t, named);   // display only: empty when enterprise-service is down
        p.put("contracts", cs.stream().map(c -> {
            Map<String, Object> v = view(MasterType.SUPPLIER_CONTRACT, c);
            v.put("legalEntityName", names.get("LEGAL_ENTITY:" + c.getLegalEntityRef()));
            v.put("currentToday", c.isActive() && Rules.covers(c.getValidFrom(), c.getValidTo(), today));
            return v;
        }).toList());
        p.put("paymentTerms", pts.stream().map(x -> {
            Map<String, Object> v = view(MasterType.SUPPLIER_PAYMENT_TERM, x);
            v.put("legalEntityName", names.get("LEGAL_ENTITY:" + x.getLegalEntityRef()));
            return v;
        }).toList());
        p.put("bankDetails", live(banks.findByTenantIdAndSupplierId(t, s.getId()), MasterType.SUPPLIER_BANK_REFERENCE));
        p.put("integrations", live(integrations.findByTenantIdAndSupplierId(t, s.getId()), MasterType.SUPPLIER_INTEGRATION_PROFILE));

        List<Map<String, Object>> sourced = new ArrayList<>();
        for (SupplierItem i : items.findByTenantIdAndSupplierId(t, s.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(SupplierItem::getItemRef)).toList()) {
            Map<String, Object> v = view(MasterType.SUPPLIER_ITEM, i);
            List<SupplierItemSite> iss = itemSites.findByTenantIdAndSupplierItemId(t, i.getId()).stream().filter(Rules::live).toList();
            v.put("sites", iss.stream().map(is -> {
                Map<String, Object> sv = view(MasterType.SUPPLIER_ITEM_SITE, is);
                sv.put("lanes", live(lanes.findByTenantIdAndSupplierItemSiteId(t, is.getId()), MasterType.SUPPLIER_LANE));
                sv.put("capacity", live(capacities.findByTenantIdAndSupplierItemSiteId(t, is.getId()), MasterType.SUPPLIER_CAPACITY));
                return sv;
            }).toList());
            v.put("prices", prices.findByTenantIdAndSupplierItemId(t, i.getId()).stream().filter(Rules::live)
                    .sorted(Comparator.comparing(SupplierItemPrice::getValidFrom).thenComparing(SupplierItemPrice::getMinimumQuantity))
                    .map(x -> view(MasterType.SUPPLIER_ITEM_PRICE, x)).toList());
            sourced.add(v);
        }
        p.put("sourcedItems", sourced);
        p.put("readiness", readiness(s, today));
        return p;
    }

    /** What the supplier still needs, and whether the tenant may place orders with it today. */
    private Map<String, Object> readiness(Supplier s, LocalDate today) {
        String t = s.getTenantId();
        List<String> missing = new ArrayList<>();
        boolean registered = addresses.findByTenantIdAndSupplierId(t, s.getId()).stream()
                .anyMatch(a -> Rules.PENDING_OR_ACTIVE.contains(a.getLifecycleStatus()) && "REGISTERED".equals(a.getAddressType()));
        if (!registered) {
            missing.add("a REGISTERED address");
        }
        if (contacts.countByTenantIdAndSupplierIdAndLifecycleStatusIn(t, s.getId(), Rules.PENDING_OR_ACTIVE) == 0) {
            missing.add("a contact");
        }
        boolean certified = certifications.findByTenantIdAndSupplierId(t, s.getId()).stream()
                .anyMatch(c -> c.isActive() && (c.getExpiresOn() == null || c.getExpiresOn().isAfter(today)));
        boolean contract = contracts.findByTenantIdAndSupplierId(t, s.getId()).stream()
                .anyMatch(c -> c.isActive() && Rules.covers(c.getValidFrom(), c.getValidTo(), today));
        boolean bank = banks.findByTenantIdAndSupplierId(t, s.getId()).stream().anyMatch(GovernedEntity::isActive);
        boolean qualified = s.getQualificationStatus() == Supplier.Qualification.QUALIFIED;
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("recordComplete", missing.isEmpty());
        r.put("missing", missing);
        r.put("validCertification", certified);
        r.put("qualified", qualified);
        r.put("contractInForceToday", contract);
        r.put("verifiedBankDetails", bank);
        r.put("canOrder", s.isActive() && qualified && contract);
        r.put("canPay", s.isActive() && qualified && bank);
        return r;
    }

    // ------------------------------------------------------------------ sourcing options for an item

    /**
     * Which suppliers can deliver {@code quantity} base units of an item (to a facility, on a day). For each source:
     * the order quantity in purchase units (rounded up to the order multiple, at least the minimum), the price break
     * that applies, lead time to the facility (production + handling + transit), free capacity in the period, and why
     * a source is not eligible. Eligible sources first, then the fastest, then the cheapest per base unit.
     */
    public Map<String, Object> sources(String tenant, String itemCode, BigDecimal quantity, String destination, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        String item = itemCode.trim().toUpperCase(Locale.ROOT);
        BigDecimal q = quantity == null ? BigDecimal.ONE : quantity;
        if (q.signum() <= 0) {
            throw new ApiException.BadRequest("INVALID_QUANTITY", "quantity must be positive");
        }
        LocalDate day = on == null ? LocalDate.now(clock) : on;
        String dest = destination == null || destination.isBlank() ? null : destination.trim().toUpperCase(Locale.ROOT);
        List<SupplierItem> found = items.findByTenantIdAndItemRef(t, item).stream().filter(Rules::live).toList();
        if (found.isEmpty()) {
            throw new ApiException.NotFound("Supplier for item", item);
        }
        List<Map<String, Object>> options = new ArrayList<>();
        for (SupplierItem si : found) {
            options.add(option(t, si, q, dest, day));
        }
        options.sort(Comparator.<Map<String, Object>, Boolean>comparing(o -> !(Boolean) o.get("eligible"))
                .thenComparing(o -> o.get("leadDays") == null ? Integer.MAX_VALUE : (Integer) o.get("leadDays"))
                .thenComparing(o -> o.get("pricePerBaseUnit") == null ? new BigDecimal("1e12") : (BigDecimal) o.get("pricePerBaseUnit")));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("itemCode", item);
        r.put("quantityBaseUnits", Rules.num(q));
        r.put("destinationFacilityCode", dest);
        r.put("on", day);
        r.put("options", options);
        r.put("best", options.stream().filter(o -> (Boolean) o.get("eligible")).findFirst().orElse(null));
        return r;
    }

    private Map<String, Object> option(String t, SupplierItem si, BigDecimal baseQty, String dest, LocalDate day) {
        Supplier s = suppliers.findById(si.getSupplierId()).orElseThrow();
        List<String> reasons = new ArrayList<>();
        if (!s.isActive()) {
            reasons.add("supplier is " + s.getLifecycleStatus());
        }
        if (s.getQualificationStatus() != Supplier.Qualification.QUALIFIED) {
            reasons.add("supplier is " + s.getQualificationStatus() + ", not QUALIFIED");
        }
        if (!si.isActive() || !Boolean.TRUE.equals(si.getApproved())) {
            reasons.add("source is not approved (" + si.getLifecycleStatus() + ")");
        }
        BigDecimal units = si.getBaseUnitsPerPurchaseUom();
        BigDecimal needed = baseQty.divide(units, 0, RoundingMode.CEILING);
        BigDecimal rounded = needed.divide(si.getOrderMultiple(), 0, RoundingMode.CEILING).multiply(si.getOrderMultiple());
        BigDecimal orderQty = rounded.max(si.getMinimumOrderQty());
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("supplierCode", s.getCode());
        o.put("supplierName", s.getName());
        o.put("qualificationStatus", s.getQualificationStatus().name());
        o.put("supplierSku", si.getSupplierSku());
        o.put("purchaseUomCode", si.getPurchaseUomRef());
        o.put("baseUnitsPerPurchaseUom", Rules.num(units));
        o.put("orderQuantity", Rules.num(orderQty));
        o.put("orderBaseUnits", Rules.num(orderQty.multiply(units)));
        o.put("roundedBy", Rules.num(orderQty.multiply(units).subtract(baseQty)));

        Optional<PriceBreak> price = priceFor(t, si, orderQty, day);
        if (price.isEmpty()) {
            reasons.add("no ACTIVE price under an approved contract on " + day);
        }
        o.put("unitPrice", price.map(x -> Rules.num(x.price().getUnitPrice())).orElse(null));
        o.put("currencyCode", price.map(x -> x.price().getCurrencyCode()).orElse(null));
        o.put("priceFromQuantity", price.map(x -> Rules.num(x.price().getMinimumQuantity())).orElse(null));
        o.put("contract", price.map(x -> x.contract().getContractNumber() + " rev " + x.contract().getRevision()).orElse(null));
        o.put("totalPrice", price.map(x -> Rules.num(x.price().getUnitPrice().multiply(orderQty).setScale(2, RoundingMode.HALF_UP))).orElse(null));
        o.put("pricePerBaseUnit", price.map(x -> x.price().getUnitPrice().divide(units, 6, RoundingMode.HALF_UP)).orElse(null));

        // the fastest ACTIVE site (with a lane to the destination, when one is asked for)
        Map<String, Object> bestSite = null;
        Integer bestLead = null;
        for (SupplierItemSite is : itemSites.findByTenantIdAndSupplierItemId(t, si.getId()).stream().filter(GovernedEntity::isActive).toList()) {
            int lead = is.getProductionLeadDays() + is.getHandlingLeadDays();
            SupplierLane lane = null;
            if (dest != null) {
                lane = lanes.findByTenantIdAndSupplierItemSiteIdAndDestinationFacilityRef(t, is.getId(), dest).filter(GovernedEntity::isActive).orElse(null);
                if (lane == null) {
                    continue;
                }
                lead += lane.getTransitDays();
            }
            if (bestLead == null || lead < bestLead) {
                bestLead = lead;
                bestSite = new LinkedHashMap<>();
                bestSite.put("siteCode", sites.findById(is.getSiteId()).map(SupplierSite::getCode).orElse(null));
                bestSite.put("originCountry", is.getOriginCountry());
                bestSite.put("productionLeadDays", is.getProductionLeadDays());
                bestSite.put("handlingLeadDays", is.getHandlingLeadDays());
                bestSite.put("transitDays", lane == null ? null : lane.getTransitDays());
                bestSite.put("incotermCode", lane == null ? null : lane.getIncotermCode());
                SupplierCapacity cap = capacities.findByTenantIdAndSupplierItemSiteId(t, is.getId()).stream()
                        .filter(c -> c.isActive() && Rules.covers(c.getPeriodStart(), c.getPeriodEnd(), day)).findFirst().orElse(null);
                bestSite.put("capacityPeriod", cap == null ? null : cap.getPeriodStart() + ".." + cap.getPeriodEnd());
                bestSite.put("freeCapacity", cap == null ? null : Rules.num(cap.getAvailableQuantity().subtract(cap.getCommittedQuantity())));
            }
        }
        if (bestSite == null) {
            reasons.add(dest == null ? "no ACTIVE site supplies it" : "no ACTIVE lane to " + dest);
        } else if (bestSite.get("freeCapacity") instanceof BigDecimal free && free.compareTo(orderQty) < 0) {
            reasons.add("only " + Rules.plain(free) + " " + si.getPurchaseUomRef() + " free capacity in " + bestSite.get("capacityPeriod"));
        }
        o.put("site", bestSite);
        o.put("leadDays", bestLead);
        o.put("arrivesOn", bestLead == null ? null : day.plusDays(bestLead));
        o.put("eligible", reasons.isEmpty());
        o.put("reasons", reasons);
        return o;
    }

    private record PriceBreak(SupplierItemPrice price, SupplierContract contract) {
    }

    /** The ACTIVE price with the largest minimum quantity not above the order quantity, under an ACTIVE contract in force on the day. */
    private Optional<PriceBreak> priceFor(String t, SupplierItem si, BigDecimal orderQty, LocalDate day) {
        Instant at = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        return prices.findByTenantIdAndSupplierItemId(t, si.getId()).stream()
                .filter(p -> p.isActive() && Rules.covers(p.getValidFrom(), p.getValidTo(), at) && p.getMinimumQuantity().compareTo(orderQty) <= 0)
                .map(p -> new PriceBreak(p, contracts.findById(p.getContractId()).orElseThrow()))
                .filter(pb -> pb.contract().isActive() && Rules.covers(pb.contract().getValidFrom(), pb.contract().getValidTo(), day))
                .max(Comparator.comparing(pb -> pb.price().getMinimumQuantity()));
    }

    // ------------------------------------------------------------------ price for a quantity

    public Map<String, Object> price(String tenant, String supplierCode, String supplierSku, BigDecimal quantity, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        Supplier s = supplier(t, supplierCode);
        SupplierItem si = items.findByTenantIdAndSupplierIdAndSupplierSku(t, s.getId(), supplierSku.trim())
                .orElseThrow(() -> new ApiException.NotFound("SupplierItem", s.getCode() + "/" + supplierSku));
        BigDecimal q = quantity == null ? si.getMinimumOrderQty() : quantity;
        LocalDate day = on == null ? LocalDate.now(clock) : on;
        Optional<PriceBreak> pb = priceFor(t, si, q, day);
        Instant at = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("supplierCode", s.getCode());
        r.put("supplierSku", si.getSupplierSku());
        r.put("itemCode", si.getItemRef());
        r.put("quantity", Rules.num(q));
        r.put("purchaseUomCode", si.getPurchaseUomRef());
        r.put("on", day);
        r.put("belowMinimumOrder", q.compareTo(si.getMinimumOrderQty()) < 0);
        r.put("notAnOrderMultiple", !Rules.wholeMultiple(q, si.getOrderMultiple()));
        r.put("found", pb.isPresent());
        r.put("unitPrice", pb.map(x -> Rules.num(x.price().getUnitPrice())).orElse(null));
        r.put("currencyCode", pb.map(x -> x.price().getCurrencyCode()).orElse(null));
        r.put("fromQuantity", pb.map(x -> Rules.num(x.price().getMinimumQuantity())).orElse(null));
        r.put("totalPrice", pb.map(x -> Rules.num(x.price().getUnitPrice().multiply(q).setScale(2, RoundingMode.HALF_UP))).orElse(null));
        r.put("contract", pb.map(x -> x.contract().getContractNumber() + " rev " + x.contract().getRevision()).orElse(null));
        r.put("breaks", prices.findByTenantIdAndSupplierItemId(t, si.getId()).stream()
                .filter(p -> p.isActive() && Rules.covers(p.getValidFrom(), p.getValidTo(), at))
                .sorted(Comparator.comparing(SupplierItemPrice::getMinimumQuantity))
                .map(p -> Map.of("fromQuantity", Rules.num(p.getMinimumQuantity()), "unitPrice", Rules.num(p.getUnitPrice()), "currencyCode", p.getCurrencyCode()))
                .toList());
        return r;
    }

    // ------------------------------------------------------------------ compliance

    /** ACTIVE certifications expiring within {@code days}, soonest first, with the supplier's qualification status. */
    public List<Map<String, Object>> expiringCertifications(String tenant, int days) {
        String t = tenants.read(tenant).tenantId();
        LocalDate today = LocalDate.now(clock);
        return certifications.findByTenantIdAndLifecycleStatusAndExpiresOnLessThanEqualOrderByExpiresOn(t, Lifecycle.ACTIVE, today.plusDays(Math.max(0, days)))
                .stream().map(c -> {
                    Supplier s = suppliers.findById(c.getSupplierId()).orElseThrow();
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("id", c.getId());
                    v.put("supplierCode", s.getCode());
                    v.put("supplierName", s.getName());
                    v.put("qualificationStatus", s.getQualificationStatus().name());
                    v.put("certificateType", c.getCertificateType());
                    v.put("certificateNumber", c.getCertificateNumber());
                    v.put("expiresOn", c.getExpiresOn());
                    v.put("daysLeft", ChronoUnit.DAYS.between(today, c.getExpiresOn()));
                    v.put("expired", !c.getExpiresOn().isAfter(today));
                    return v;
                }).toList();
    }

    /** Suppliers per qualification status (ACTIVE and DRAFT records), for the dashboard. */
    public Map<String, Long> qualificationCounts(String tenantId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Supplier.Qualification q : Supplier.Qualification.values()) {
            counts.put(q.name(), 0L);
        }
        suppliers.findByTenantId(tenantId, org.springframework.data.domain.Pageable.unpaged()).forEach(s -> {
            if (Rules.PENDING_OR_ACTIVE.contains(s.getLifecycleStatus())) {
                counts.merge(s.getQualificationStatus().name(), 1L, Long::sum);
            }
        });
        return counts;
    }

    // ------------------------------------------------------------------ helpers

    private Supplier supplier(String t, String code) {
        return suppliers.findByTenantIdAndCode(t, code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Supplier", code));
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return new LinkedHashMap<>(h.view(e));
    }

    private <E extends GovernedEntity> List<Map<String, Object>> live(List<E> list, MasterType type) {
        return list.stream().filter(Rules::live).map(e -> view(type, e)).toList();
    }
}
