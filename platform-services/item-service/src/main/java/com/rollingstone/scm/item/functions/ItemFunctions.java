package com.rollingstone.scm.item.functions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.item.catalog.HandlerRegistry;
import com.rollingstone.scm.item.catalog.MasterType;
import com.rollingstone.scm.item.catalog.TypeHandler;
import com.rollingstone.scm.item.catalog.handlers.ItemFacilityProfileHandler;
import com.rollingstone.scm.item.catalog.handlers.ItemPackagingHandler;
import com.rollingstone.scm.item.catalog.handlers.Rules;
import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.*;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.item.remote.OwnerServices;
import com.rollingstone.scm.item.remote.OwnerServices.Ref;
import com.rollingstone.scm.item.tenant.TenantContext;

/**
 * Read models other services and people ask for, built from the records of one tenant:
 * <ul>
 *   <li>item profile: everything about one SKU on one page, with what it still needs to become ACTIVE;</li>
 *   <li>barcode scan: which item and package a scanned barcode is, and how many base units that is (RF guns);</li>
 *   <li>unit conversion along the packaging ladder (100 EA = 8 cases of 12 + 4 EA);</li>
 *   <li>kit explosion down to the leaf components, substitutes in priority order;</li>
 *   <li>effective-dated lookups: assortment on a day, tariff code in a country on a day;</li>
 *   <li>the merchandise hierarchy as a tree, documents about to expire.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class ItemFunctions {

    public record Conversion(String itemCode, BigDecimal quantity, String from, String to, BigDecimal baseUnits, String baseUom,
                             BigDecimal result, BigDecimal whole, BigDecimal remainderBaseUnits, boolean exact, String explanation) {
    }

    public record ScanResult(String barcode, String symbology, String barcodeStatus, String itemCode, String itemName, String itemStatus,
                             String packageCode, String packageLevel, BigDecimal baseQuantity, String baseUom, boolean usable, String note) {
    }

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final Item.Repository items;
    private final Product.Repository products;
    private final MerchandiseCategory.Repository categories;
    private final Brand.Repository brands;
    private final ItemPackaging.Repository packagings;
    private final ItemBarcode.Repository barcodes;
    private final ItemVariantAttribute.Repository attributes;
    private final ItemSubstitution.Repository substitutions;
    private final KitComponent.Repository kits;
    private final ItemFacilityProfile.Repository facilityProfiles;
    private final ItemDocument.Repository documents;
    private final ItemTradeClassification.Repository tariffs;
    private final Assortment.Repository assortments;
    private final AssortmentItem.Repository assortmentItems;
    private final TemperatureProfile.Repository temperatures;
    private final OwnerServices owners;
    private final java.time.Clock clock;

    public ItemFunctions(TenantContext tenants, HandlerRegistry handlers, Item.Repository items, Product.Repository products,
                         MerchandiseCategory.Repository categories, Brand.Repository brands, ItemPackaging.Repository packagings,
                         ItemBarcode.Repository barcodes, ItemVariantAttribute.Repository attributes, ItemSubstitution.Repository substitutions,
                         KitComponent.Repository kits, ItemFacilityProfile.Repository facilityProfiles, ItemDocument.Repository documents,
                         ItemTradeClassification.Repository tariffs, Assortment.Repository assortments, AssortmentItem.Repository assortmentItems,
                         TemperatureProfile.Repository temperatures, OwnerServices owners, java.time.Clock clock) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.items = items;
        this.products = products;
        this.categories = categories;
        this.brands = brands;
        this.packagings = packagings;
        this.barcodes = barcodes;
        this.attributes = attributes;
        this.substitutions = substitutions;
        this.kits = kits;
        this.facilityProfiles = facilityProfiles;
        this.documents = documents;
        this.tariffs = tariffs;
        this.assortments = assortments;
        this.assortmentItems = assortmentItems;
        this.temperatures = temperatures;
        this.owners = owners;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ item profile

    public Map<String, Object> profile(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        Item item = item(t, code);
        Map<String, Object> p = new LinkedHashMap<>(view(MasterType.ITEM, item));
        Product product = products.findById(item.getProductId()).orElseThrow();
        p.put("product", Map.of("code", product.getCode(), "name", product.getName(), "status", product.getLifecycleStatus().name(),
                "productType", product.getProductType()));
        p.put("brand", product.getBrandId() == null ? null : brands.findById(product.getBrandId()).map(b -> b.getCode() + " - " + b.getName()).orElse(null));
        p.put("categoryPath", categoryPath(product.getCategoryId()));
        if (item.getTemperatureProfileId() != null) {
            TemperatureProfile tp = temperatures.findById(item.getTemperatureProfileId()).orElseThrow();
            p.put("temperature", Map.of("code", tp.getCode(), "minimumC", Rules.num(tp.getMinimumC()), "maximumC", Rules.num(tp.getMaximumC()),
                    "requiredStorageClass", Objects.requireNonNullElse(ItemFacilityProfileHandler.requiredStorage(tp.getMaximumC()), "any")));
        }

        List<ItemPackaging> packs = packagings.findByTenantIdAndItemId(t, item.getId()).stream()
                .filter(Rules::live).sorted(Comparator.comparing(ItemPackaging::getBaseQuantity)).toList();
        Map<Long, List<ItemBarcode>> codesByPack = new HashMap<>();
        if (!packs.isEmpty()) {
            barcodes.findByTenantIdAndPackagingIdIn(t, packs.stream().map(ItemPackaging::getId).toList())
                    .forEach(b -> codesByPack.computeIfAbsent(b.getPackagingId(), k -> new ArrayList<>()).add(b));
        }
        List<Map<String, Object>> packViews = new ArrayList<>();
        for (ItemPackaging pk : packs) {
            Map<String, Object> v = view(MasterType.ITEM_PACKAGING, pk);
            BigDecimal vol = ItemPackagingHandler.volume(pk);
            v.put("volumeCm3", vol == null ? null : Rules.num(vol.movePointLeft(3).setScale(1, RoundingMode.HALF_UP)));
            v.put("barcodes", codesByPack.getOrDefault(pk.getId(), List.of()).stream().map(b -> view(MasterType.ITEM_BARCODE, b)).toList());
            packViews.add(v);
        }
        p.put("packaging", packViews);
        p.put("variantAttributes", live(attributes.findByTenantIdAndItemId(t, item.getId()), MasterType.ITEM_VARIANT_ATTRIBUTE));
        p.put("substitutes", substitutions.findByTenantIdAndItemId(t, item.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(ItemSubstitution::getPriority)).map(s -> view(MasterType.ITEM_SUBSTITUTION, s)).toList());
        p.put("kitComponents", live(kits.findByTenantIdAndKitItemId(t, item.getId()), MasterType.KIT_COMPONENT));
        p.put("usedInKits", live(kits.findByTenantIdAndComponentItemId(t, item.getId()), MasterType.KIT_COMPONENT));

        List<ItemFacilityProfile> fps = facilityProfiles.findByTenantIdAndItemId(t, item.getId()).stream().filter(Rules::live).toList();
        Map<String, String> names = fps.isEmpty() ? Map.of() : owners.names(t, fps.stream()
                .flatMap(f -> java.util.stream.Stream.of(Ref.facility(f.getFacilityRef(), "facility"), Ref.legalEntity(f.getInventoryOwnerRef(), "owner"))).toList());
        p.put("facilitySettings", fps.stream().map(f -> {
            Map<String, Object> v = view(MasterType.ITEM_FACILITY_PROFILE, f);
            v.put("facilityName", names.get("FACILITY:" + f.getFacilityRef()));
            v.put("inventoryOwnerName", names.get("LEGAL_ENTITY:" + f.getInventoryOwnerRef()));
            return v;
        }).toList());

        LocalDate today = LocalDate.now(clock);
        p.put("documents", documents.findByTenantIdAndItemId(t, item.getId()).stream().filter(Rules::live).map(d -> {
            Map<String, Object> v = view(MasterType.ITEM_DOCUMENT, d);
            v.put("expired", d.getExpiresOn() != null && !d.getExpiresOn().isAfter(today));
            return v;
        }).toList());
        p.put("tradeClassifications", tariffs.findByTenantIdAndItemId(t, item.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(ItemTradeClassification::getCountryCode).thenComparing(ItemTradeClassification::getValidFrom))
                .map(c -> {
                    Map<String, Object> v = view(MasterType.ITEM_TRADE_CLASSIFICATION, c);
                    v.put("currentToday", c.isActive() && Rules.covers(c.getValidFrom(), c.getValidTo(), today));
                    return v;
                }).toList());
        p.put("assortments", assortmentItems.findByTenantIdAndItemId(t, item.getId()).stream().filter(Rules::live)
                .map(a -> view(MasterType.ASSORTMENT_ITEM, a)).toList());
        p.put("readiness", readiness(item, packs, today));
        return p;
    }

    /** What ITEM_NOT_READY would say, without throwing: the profile page shows it as a checklist. */
    private Map<String, Object> readiness(Item item, List<ItemPackaging> packs, LocalDate today) {
        Map<String, Object> r = new LinkedHashMap<>();
        boolean each = packs.stream().anyMatch(p -> p.getPackageLevel() == ItemPackaging.Level.EACH && Rules.PENDING_OR_ACTIVE.contains(p.getLifecycleStatus()));
        r.put("hasEach", each);
        boolean hazmat = item.getHazmatProfileId() != null;
        r.put("dangerousGood", hazmat);
        boolean sds = !hazmat || documents.findByTenantIdAndItemId(item.getTenantId(), item.getId()).stream()
                .anyMatch(d -> "SDS".equals(d.getDocumentType()) && Rules.PENDING_OR_ACTIVE.contains(d.getLifecycleStatus())
                        && (d.getExpiresOn() == null || d.getExpiresOn().isAfter(today)));
        r.put("hasSafetyDataSheet", sds);
        r.put("ready", each && sds);
        return r;
    }

    private List<String> categoryPath(Long categoryId) {
        List<String> path = new ArrayList<>();
        for (MerchandiseCategory c = categories.findById(categoryId).orElse(null); c != null && path.size() < 10;
             c = c.getParentId() == null ? null : categories.findById(c.getParentId()).orElse(null)) {
            path.addFirst(c.getCode() + " - " + c.getName());
        }
        return path;
    }

    // ------------------------------------------------------------------ barcode scan

    public ScanResult scan(String tenant, String barcode) {
        String t = tenants.read(tenant).tenantId();
        ItemBarcode b = barcodes.findByTenantIdAndBarcode(t, barcode).orElseThrow(() -> {
            String hint = barcode.chars().allMatch(Character::isDigit) && List.of(8, 12, 13, 14).contains(barcode.length())
                    && !Rules.gtinValid(barcode, barcode.length()) ? " (its GS1 check digit is wrong: probably mis-keyed or mis-read)" : "";
            return new ApiException.NotFound("Barcode", barcode + hint);
        });
        ItemPackaging p = packagings.findById(b.getPackagingId()).orElseThrow();
        Item i = items.findById(p.getItemId()).orElseThrow();
        boolean usable = b.isActive() && p.isActive() && i.isActive();
        String note = usable ? "OK" : !i.isActive() ? "Item is " + i.getLifecycleStatus() + ": do not receive, pick or sell"
                : !p.isActive() ? "Packaging level is " + p.getLifecycleStatus() : "Barcode is " + b.getLifecycleStatus();
        return new ScanResult(b.getBarcode(), b.getSymbology().name(), b.getLifecycleStatus().name(), i.getCode(), i.getName(),
                i.getLifecycleStatus().name(), p.getPackageCode(), p.getPackageLevel().name(), Rules.num(p.getBaseQuantity()), i.getBaseUomRef(), usable, note);
    }

    // ------------------------------------------------------------------ unit conversion

    /**
     * Converts a quantity between packaging levels of one item. {@code from} / {@code to} are a package code (CS12), a
     * level (CASE: the ACTIVE package of that level with the smallest quantity) or the base unit (EA).
     */
    public Conversion convert(String tenant, String code, BigDecimal quantity, String from, String to) {
        String t = tenants.read(tenant).tenantId();
        Item item = item(t, code);
        if (quantity == null || quantity.signum() < 0) {
            throw new ApiException.BadRequest("INVALID_QUANTITY", "quantity must be zero or more");
        }
        List<ItemPackaging> packs = packagings.findByTenantIdAndItemId(t, item.getId()).stream().filter(Rules::live).toList();
        BigDecimal f = unitSize(item, packs, from, "from");
        BigDecimal s = unitSize(item, packs, to, "to");
        BigDecimal base = quantity.multiply(f);
        BigDecimal result = base.divide(s, 6, RoundingMode.HALF_UP);
        BigDecimal whole = base.divide(s, 0, RoundingMode.DOWN);
        BigDecimal remainder = base.subtract(whole.multiply(s));
        boolean exact = remainder.signum() == 0;
        String uom = item.getBaseUomRef();
        String start = Rules.plain(quantity) + " " + from.trim().toUpperCase(Locale.ROOT)
                + (f.compareTo(BigDecimal.ONE) == 0 ? "" : " = " + Rules.plain(base) + " " + uom);
        String explanation = start + " = " + Rules.plain(whole) + " " + to.trim().toUpperCase(Locale.ROOT)
                + (exact ? "" : " + " + Rules.plain(remainder) + " " + uom);
        return new Conversion(item.getCode(), Rules.num(quantity), from, to, Rules.num(base), uom, Rules.num(result), whole, Rules.num(remainder), exact, explanation);
    }

    private static BigDecimal unitSize(Item item, List<ItemPackaging> packs, String unit, String field) {
        if (unit == null || unit.isBlank()) {
            throw new ApiException.BadRequest("UNIT_REQUIRED", field + " is required: a package code, a level or the base unit");
        }
        String u = unit.trim().toUpperCase(Locale.ROOT);
        if (u.equals(item.getBaseUomRef())) {
            return BigDecimal.ONE;
        }
        for (ItemPackaging p : packs) {
            if (p.getPackageCode().equals(u)) {
                return p.getBaseQuantity();
            }
        }
        return packs.stream().filter(p -> p.isActive() && p.getPackageLevel().name().equals(u))
                .map(ItemPackaging::getBaseQuantity).min(Comparator.naturalOrder())
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_UNIT", field + ": item " + item.getCode() + " has no package or ACTIVE level '"
                        + unit + "' (packages: " + String.join(", ", packs.stream().map(ItemPackaging::getPackageCode).toList()) + "; base unit " + item.getBaseUomRef() + ")"));
    }

    // ------------------------------------------------------------------ kits

    /** All ACTIVE components of a kit, sub-kits exploded, for {@code quantity} kits: the lines and the leaf totals. */
    public Map<String, Object> explode(String tenant, String code, BigDecimal quantity) {
        String t = tenants.read(tenant).tenantId();
        Item kit = item(t, code);
        BigDecimal q = quantity == null ? BigDecimal.ONE : quantity;
        List<Map<String, Object>> lines = new ArrayList<>();
        Map<String, BigDecimal> leaves = new LinkedHashMap<>();
        explode(t, kit, q, 1, lines, leaves, new java.util.HashSet<>());
        if (lines.isEmpty()) {
            throw new ApiException.BusinessRule("NOT_A_KIT", "Item " + kit.getCode() + " has no ACTIVE kit components");
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kitItemCode", kit.getCode());
        r.put("quantity", Rules.num(q));
        r.put("lines", lines);
        r.put("leafComponents", leaves.entrySet().stream().map(e -> Map.of("itemCode", e.getKey(), "quantity", Rules.num(e.getValue()))).toList());
        return r;
    }

    private void explode(String t, Item kit, BigDecimal q, int level, List<Map<String, Object>> lines, Map<String, BigDecimal> leaves, java.util.Set<Long> path) {
        if (!path.add(kit.getId())) {
            return;   // cannot happen (KIT_CYCLE), but never loop
        }
        for (KitComponent c : kits.findByTenantIdAndKitItemId(t, kit.getId())) {
            if (!c.isActive()) {
                continue;
            }
            Item comp = items.findById(c.getComponentItemId()).orElseThrow();
            BigDecimal need = q.multiply(c.getQuantity());
            boolean subKit = kits.findByTenantIdAndKitItemId(t, comp.getId()).stream().anyMatch(GovernedEntity::isActive);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("level", level);
            line.put("parentItemCode", kit.getCode());
            line.put("itemCode", comp.getCode());
            line.put("name", comp.getName());
            line.put("quantityPerParent", Rules.num(c.getQuantity()));
            line.put("quantity", Rules.num(need));
            line.put("uom", comp.getBaseUomRef());
            line.put("subKit", subKit);
            lines.add(line);
            if (subKit) {
                explode(t, comp, need, level + 1, lines, leaves, path);
            } else {
                leaves.merge(comp.getCode(), need, BigDecimal::add);
            }
        }
        path.remove(kit.getId());
    }

    /** ACTIVE substitutes of an item in priority order, with the quantity needed to replace {@code quantity} units. */
    public List<Map<String, Object>> substitutes(String tenant, String code, BigDecimal quantity) {
        String t = tenants.read(tenant).tenantId();
        Item item = item(t, code);
        BigDecimal q = quantity == null ? BigDecimal.ONE : quantity;
        List<Map<String, Object>> out = new ArrayList<>();
        substitutions.findByTenantIdAndItemId(t, item.getId()).stream().filter(GovernedEntity::isActive)
                .sorted(Comparator.comparing(ItemSubstitution::getPriority)).forEach(s -> {
                    Item sub = items.findById(s.getSubstituteItemId()).orElseThrow();
                    if (!sub.isActive()) {
                        return;
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("priority", s.getPriority());
                    m.put("itemCode", sub.getCode());
                    m.put("name", sub.getName());
                    m.put("quantityRatio", Rules.num(s.getQuantityRatio()));
                    m.put("quantityNeeded", Rules.num(q.multiply(s.getQuantityRatio())));
                    m.put("uom", sub.getBaseUomRef());
                    out.add(m);
                });
        return out;
    }

    // ------------------------------------------------------------------ effective-dated lookups

    public Map<String, Object> assortmentOn(String tenant, String code, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        Assortment a = assortments.findByTenantIdAndCode(t, code.toUpperCase(Locale.ROOT)).orElseThrow(() -> new ApiException.NotFound("Assortment", code));
        LocalDate day = on == null ? LocalDate.now(clock) : on;
        List<Map<String, Object>> listed = new ArrayList<>();
        for (AssortmentItem ai : assortmentItems.findByTenantIdAndAssortmentId(t, a.getId())) {
            if (ai.isActive() && Rules.covers(ai.getValidFrom(), ai.getValidTo(), day)) {
                Item i = items.findById(ai.getItemId()).orElseThrow();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("itemCode", i.getCode());
                m.put("name", i.getName());
                m.put("itemStatus", i.getLifecycleStatus().name());
                m.put("validFrom", ai.getValidFrom());
                m.put("validTo", ai.getValidTo());
                listed.add(m);
            }
        }
        listed.sort(Comparator.comparing(m -> (String) m.get("itemCode")));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("assortmentCode", a.getCode());
        r.put("channel", a.getChannelRef());
        r.put("status", a.getLifecycleStatus().name());
        r.put("on", day);
        r.put("itemCount", listed.size());
        r.put("items", listed);
        return r;
    }

    public Map<String, Object> tariff(String tenant, String code, String country, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        Item item = item(t, code);
        LocalDate day = on == null ? LocalDate.now(clock) : on;
        String c = country.trim().toUpperCase(Locale.ROOT);
        ItemTradeClassification hit = tariffs.findByTenantIdAndItemIdAndCountryCode(t, item.getId(), c).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), day)).findFirst()
                .orElseThrow(() -> new ApiException.NotFound("Tariff classification", item.getCode() + " in " + c + " on " + day));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("itemCode", item.getCode());
        r.put("countryCode", c);
        r.put("on", day);
        r.put("tariffCode", hit.getTariffCode());
        r.put("hsHeading", hit.getTariffCode().substring(0, 4));
        r.put("hsSubheading", hit.getTariffCode().substring(0, 6));
        r.put("originCountryCode", hit.getOriginCountryCode());
        r.put("validFrom", hit.getValidFrom());
        r.put("validTo", hit.getValidTo());
        return r;
    }

    // ------------------------------------------------------------------ hierarchy and documents

    /** The merchandise hierarchy (archived categories left out) with product counts per node. */
    public Map<String, Object> categoryTree(String tenant) {
        String t = tenants.read(tenant).tenantId();
        List<MerchandiseCategory> all = categories.findByTenantId(t).stream().filter(Rules::live)
                .sorted(Comparator.comparing(MerchandiseCategory::getCode)).toList();
        Map<Long, Long> productCount = new HashMap<>();
        for (MerchandiseCategory c : all) {
            productCount.put(c.getId(), products.countByTenantIdAndCategoryIdAndLifecycleStatusIn(t, c.getId(), Rules.LIVE));
        }
        List<Map<String, Object>> roots = all.stream().filter(c -> c.getParentId() == null || all.stream().noneMatch(x -> x.getId().equals(c.getParentId())))
                .map(c -> node(c, all, productCount, 1)).toList();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("categories", all.size());
        r.put("products", productCount.values().stream().mapToLong(Long::longValue).sum());
        r.put("roots", roots);
        return r;
    }

    private Map<String, Object> node(MerchandiseCategory c, List<MerchandiseCategory> all, Map<Long, Long> productCount, int level) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("code", c.getCode());
        n.put("name", c.getName());
        n.put("status", c.getLifecycleStatus().name());
        n.put("level", level);
        n.put("products", productCount.getOrDefault(c.getId(), 0L));
        n.put("children", all.stream().filter(x -> c.getId().equals(x.getParentId())).map(x -> node(x, all, productCount, level + 1)).toList());
        return n;
    }

    public List<Map<String, Object>> expiringDocuments(String tenant, int days) {
        String t = tenants.read(tenant).tenantId();
        LocalDate until = LocalDate.now(clock).plusDays(Math.max(0, Math.min(days, 3650)));
        LocalDate today = LocalDate.now(clock);
        return documents.findByTenantIdAndLifecycleStatusAndExpiresOnLessThanEqualOrderByExpiresOn(t, Lifecycle.ACTIVE, until).stream().map(d -> {
            Map<String, Object> v = view(MasterType.ITEM_DOCUMENT, d);
            v.put("daysLeft", java.time.temporal.ChronoUnit.DAYS.between(today, d.getExpiresOn()));
            return v;
        }).toList();
    }

    // ------------------------------------------------------------------ helpers

    private Item item(String tenantId, String code) {
        return items.findByTenantIdAndCode(tenantId, code == null ? null : code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Item", code));
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return new LinkedHashMap<>(h.view(e));
    }

    private <E extends GovernedEntity> List<Map<String, Object>> live(List<E> list, MasterType type) {
        return list.stream().filter(Rules::live).map(e -> view(type, e)).toList();
    }
}
