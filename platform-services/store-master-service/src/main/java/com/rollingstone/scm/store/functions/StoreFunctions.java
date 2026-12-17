package com.rollingstone.scm.store.functions;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.store.catalog.HandlerRegistry;
import com.rollingstone.scm.store.catalog.MasterType;
import com.rollingstone.scm.store.catalog.TypeHandler;
import com.rollingstone.scm.store.catalog.handlers.Rules;
import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.GovernedEntity;
import com.rollingstone.scm.store.model.RetailStore;
import com.rollingstone.scm.store.model.StoreAssortment;
import com.rollingstone.scm.store.model.StoreCalendarException;
import com.rollingstone.scm.store.model.StoreCluster;
import com.rollingstone.scm.store.model.StoreClusterMember;
import com.rollingstone.scm.store.model.StoreContact;
import com.rollingstone.scm.store.model.StoreDeliverySchedule;
import com.rollingstone.scm.store.model.StoreDepartment;
import com.rollingstone.scm.store.model.StoreFormat;
import com.rollingstone.scm.store.model.StoreFulfillmentCapability;
import com.rollingstone.scm.store.model.StoreFulfillmentCapability.Capability;
import com.rollingstone.scm.store.model.StoreItemProfile;
import com.rollingstone.scm.store.model.StoreItemShelf;
import com.rollingstone.scm.store.model.StoreOperatingWindow;
import com.rollingstone.scm.store.model.StorePickupConfiguration;
import com.rollingstone.scm.store.model.StorePosMapping;
import com.rollingstone.scm.store.model.StoreReceivingProfile;
import com.rollingstone.scm.store.model.StoreServiceRegion;
import com.rollingstone.scm.store.model.StoreShelf;
import com.rollingstone.scm.store.model.StoreStorageArea;
import com.rollingstone.scm.store.model.StoreSupplySource;
import com.rollingstone.scm.store.tenant.TenantContext;

/**
 * Read models and functions on top of the store records. The profile shows everything that is not archived (drafts
 * included, so a steward sees work in progress); the operational answers (hours, open now, deliveries, replenishment,
 * which store serves a postal code) use ACTIVE records only, as an order or a truck would.
 */
@Service
@Transactional(readOnly = true)
public class StoreFunctions {

    /** How far ahead the next delivery from a source is looked for. */
    private static final int DELIVERY_HORIZON_DAYS = 28;

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final RetailStore.Repository stores;
    private final StoreFormat.Repository formats;
    private final StoreCluster.Repository clusters;
    private final StoreClusterMember.Repository members;
    private final StoreContact.Repository contacts;
    private final StorePosMapping.Repository posCodes;
    private final StoreDepartment.Repository departments;
    private final StoreStorageArea.Repository areas;
    private final StoreShelf.Repository shelves;
    private final StoreOperatingWindow.Repository windows;
    private final StoreCalendarException.Repository exceptions;
    private final StoreReceivingProfile.Repository receiving;
    private final StoreSupplySource.Repository sources;
    private final StoreDeliverySchedule.Repository deliveries;
    private final StoreAssortment.Repository assortments;
    private final StoreItemProfile.Repository itemProfiles;
    private final StoreItemShelf.Repository placements;
    private final StoreFulfillmentCapability.Repository capabilities;
    private final StorePickupConfiguration.Repository pickups;
    private final StoreServiceRegion.Repository regions;
    private final Clock clock;

    public StoreFunctions(TenantContext tenants, HandlerRegistry handlers, RetailStore.Repository stores, StoreFormat.Repository formats,
                          StoreCluster.Repository clusters, StoreClusterMember.Repository members, StoreContact.Repository contacts,
                          StorePosMapping.Repository posCodes, StoreDepartment.Repository departments, StoreStorageArea.Repository areas,
                          StoreShelf.Repository shelves, StoreOperatingWindow.Repository windows, StoreCalendarException.Repository exceptions,
                          StoreReceivingProfile.Repository receiving, StoreSupplySource.Repository sources,
                          StoreDeliverySchedule.Repository deliveries, StoreAssortment.Repository assortments,
                          StoreItemProfile.Repository itemProfiles, StoreItemShelf.Repository placements,
                          StoreFulfillmentCapability.Repository capabilities, StorePickupConfiguration.Repository pickups,
                          StoreServiceRegion.Repository regions, Clock clock) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.stores = stores;
        this.formats = formats;
        this.clusters = clusters;
        this.members = members;
        this.contacts = contacts;
        this.posCodes = posCodes;
        this.departments = departments;
        this.areas = areas;
        this.shelves = shelves;
        this.windows = windows;
        this.exceptions = exceptions;
        this.receiving = receiving;
        this.sources = sources;
        this.deliveries = deliveries;
        this.assortments = assortments;
        this.itemProfiles = itemProfiles;
        this.placements = placements;
        this.capabilities = capabilities;
        this.pickups = pickups;
        this.regions = regions;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ profile and overview

    /** Everything about one store: its layout, hours, supply, range and fulfillment setup, with readiness and open-now. */
    public Map<String, Object> profile(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        RetailStore s = store(t, code);
        Long id = s.getId();
        LocalDate today = localToday(s);
        Map<String, Object> p = new LinkedHashMap<>(view(MasterType.STORE, s));
        p.put("now", now(t, s));
        p.put("clusters", members.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live).map(m -> {
            Map<String, Object> v = view(MasterType.CLUSTER_MEMBER, m);
            v.put("clusterType", clusters.findById(m.getClusterId()).map(StoreCluster::getClusterType).orElse(null));
            v.put("currentToday", m.isActive() && Rules.covers(m.getValidFrom(), m.getValidTo(), today));
            return v;
        }).toList());
        p.put("contacts", live(contacts.findByTenantIdAndStoreId(t, id), MasterType.CONTACT));
        p.put("posCodes", live(posCodes.findByTenantIdAndStoreId(t, id), MasterType.POS_MAPPING));
        p.put("departments", departments.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreDepartment::getSequenceNo)).map(d -> view(MasterType.DEPARTMENT, d)).toList());
        List<StoreShelf> storeShelves = shelves.findByTenantIdAndStoreId(t, id);
        p.put("areas", areas.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreStorageArea::getCode)).map(a -> {
                    Map<String, Object> v = view(MasterType.STORAGE_AREA, a);
                    v.put("shelves", storeShelves.stream().filter(x -> Rules.live(x) && x.getAreaId().equals(a.getId()))
                            .sorted(Comparator.comparing(StoreShelf::getShelfCode)).map(x -> view(MasterType.SHELF, x)).toList());
                    return v;
                }).toList());
        p.put("openingHours", windows.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing((StoreOperatingWindow w) -> w.getWindowType().name()).thenComparing(StoreOperatingWindow::getWeekday)
                        .thenComparing(StoreOperatingWindow::getOpensAt))
                .map(w -> view(MasterType.OPERATING_WINDOW, w)).toList());
        p.put("upcomingExceptions", exceptions.findByTenantIdAndStoreId(t, id).stream()
                .filter(e -> Rules.live(e) && !e.getExceptionDate().isBefore(today))
                .sorted(Comparator.comparing(StoreCalendarException::getExceptionDate)).map(e -> view(MasterType.CALENDAR_EXCEPTION, e)).toList());
        p.put("receivingLimits", receiving.findByTenantIdAndStoreId(t, id).filter(Rules::live).map(r -> view(MasterType.RECEIVING_PROFILE, r)).orElse(null));
        p.put("supplySources", sources.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreSupplySource::getPriority).thenComparing(StoreSupplySource::getValidFrom)).map(x -> {
                    Map<String, Object> v = view(MasterType.SUPPLY_SOURCE, x);
                    v.put("currentToday", x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today));
                    return v;
                }).toList());
        p.put("deliverySchedules", deliveries.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreDeliverySchedule::getWeekday).thenComparing(StoreDeliverySchedule::getWindowStart))
                .map(d -> view(MasterType.DELIVERY_SCHEDULE, d)).toList());
        p.put("assortments", assortments.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreAssortment::getValidFrom)).map(a -> {
                    Map<String, Object> v = view(MasterType.ASSORTMENT, a);
                    v.put("currentToday", a.isActive() && Rules.covers(a.getValidFrom(), a.getValidTo(), today));
                    return v;
                }).toList());
        p.put("itemProfiles", itemProfiles.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreItemProfile::getItemRef).thenComparing(StoreItemProfile::getValidFrom))
                .map(x -> view(MasterType.ITEM_PROFILE, x)).toList());
        p.put("itemPlacements", placements.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreItemShelf::getItemRef).thenComparing(StoreItemShelf::getValidFrom))
                .map(x -> view(MasterType.ITEM_SHELF, x)).toList());
        p.put("capabilities", capabilities.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing((StoreFulfillmentCapability c) -> c.getCapability().name()))
                .map(c -> view(MasterType.FULFILLMENT_CAPABILITY, c)).toList());
        p.put("pickup", pickups.findByTenantIdAndStoreId(t, id).filter(Rules::live).map(x -> view(MasterType.PICKUP_CONFIG, x)).orElse(null));
        p.put("serviceRegions", regions.findByTenantIdAndStoreId(t, id).stream().filter(Rules::live)
                .sorted(Comparator.comparing(StoreServiceRegion::getServiceType).thenComparing(StoreServiceRegion::getPostalPrefix))
                .map(x -> view(MasterType.SERVICE_REGION, x)).toList());
        p.put("readiness", readiness(t, s));
        return p;
    }

    /** Every store with its trading status, whether it is open right now and whether it is ready to trade. */
    public List<Map<String, Object>> overview(String tenant) {
        String t = tenants.read(tenant).tenantId();
        List<Map<String, Object>> out = new ArrayList<>();
        for (RetailStore s : stores.findByTenantIdOrderByStoreCode(t)) {
            if (!Rules.live(s)) {
                continue;
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("code", s.getStoreCode());
            v.put("name", s.getName());
            v.put("status", s.getLifecycleStatus().name());
            v.put("storeStatus", s.getStatus().name());
            v.put("formatCode", formats.findById(s.getFormatId()).map(StoreFormat::getCode).orElse(null));
            v.put("facilityCode", s.getFacilityRef());
            v.put("timeZone", s.getTimeZone());
            Map<String, Object> now = now(t, s);
            v.put("localTime", now.get("localTime"));
            v.put("openNow", now.get("openNow"));
            v.put("capabilities", capabilities.findByTenantIdAndStoreId(t, s.getId()).stream()
                    .filter(c -> c.isActive() && Boolean.TRUE.equals(c.isEnabled())).map(c -> c.getCapability().name()).sorted().toList());
            Map<String, Object> r = readiness(t, s);
            v.put("ready", r.get("ready"));
            v.put("blockers", ((List<?>) r.get("blockers")).size());
            out.add(v);
        }
        return out;
    }

    // ------------------------------------------------------------------ hours

    /** The store's hours of each type for {@code days} days from {@code from} (default: today in the store), exceptions applied. */
    public Map<String, Object> hours(String tenant, String code, LocalDate from, int days) {
        String t = tenants.read(tenant).tenantId();
        RetailStore s = store(t, code);
        int n = Math.max(1, Math.min(days, 62));
        LocalDate start = from == null ? localToday(s) : from;
        List<StoreCalendar.Weekly> weekly = weekly(t, s);
        List<StoreCalendar.Exception> ex = calendarExceptions(t, s);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            LocalDate d = start.plusDays(i);
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", d);
            day.put("dayName", d.getDayOfWeek().name());
            for (String type : Rules.WINDOW_TYPES) {
                StoreCalendar.Day h = StoreCalendar.day(d, type, weekly, ex);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("closed", h.closed());
                v.put("source", h.source());
                v.put("hours", h.spans().stream().map(x -> x.opens() + "-" + x.closes()).toList());
                day.put(type.toLowerCase(Locale.ROOT), v);
            }
            out.add(day);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("storeCode", s.getStoreCode());
        r.put("timeZone", s.getTimeZone());
        r.put("storeStatus", s.getStatus().name());
        r.put("days", out);
        return r;
    }

    /** Whether the store is open for customers, fulfilling and receiving at this moment, in its own time zone. */
    public Map<String, Object> openNow(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        return now(t, store(t, code));
    }

    private Map<String, Object> now(String t, RetailStore s) {
        ZonedDateTime local = ZonedDateTime.now(clock).withZoneSameInstant(ZoneId.of(s.getTimeZone()));
        LocalDateTime at = local.toLocalDateTime();
        List<StoreCalendar.Weekly> weekly = weekly(t, s);
        List<StoreCalendar.Exception> ex = calendarExceptions(t, s);
        boolean trading = s.getStatus() == RetailStore.StoreStatus.OPEN && s.isActive();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("storeCode", s.getStoreCode());
        v.put("timeZone", s.getTimeZone());
        v.put("localTime", at.withNano(0).toString());
        v.put("storeStatus", s.getStatus().name());
        v.put("openNow", trading && StoreCalendar.openAt(at, "CUSTOMER", weekly, ex));
        v.put("fulfillingNow", trading && StoreCalendar.openAt(at, "FULFILLMENT", weekly, ex));
        v.put("receivingNow", trading && StoreCalendar.openAt(at, "RECEIVING", weekly, ex));
        v.put("nextOpening", trading ? StoreCalendar.nextOpening(at, "CUSTOMER", weekly, ex, 14).map(Object::toString).orElse(null) : null);
        if (!trading) {
            v.put("reason", s.isActive() ? "the store is " + s.getStatus() : "the store record is " + s.getLifecycleStatus());
        }
        return v;
    }

    // ------------------------------------------------------------------ readiness

    public Map<String, Object> readiness(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        return readiness(t, store(t, code));
    }

    /**
     * Whether a store can trade today: blockers stop it (an order or a truck would fail), warnings are gaps a planner
     * should close. Only ACTIVE records count.
     */
    private Map<String, Object> readiness(String t, RetailStore s) {
        Long id = s.getId();
        LocalDate today = localToday(s);
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (!s.isActive()) {
            blockers.add("the store record is " + s.getLifecycleStatus());
        }
        if (s.getStatus() != RetailStore.StoreStatus.OPEN) {
            blockers.add("the store is " + s.getStatus());
        }
        List<StoreOperatingWindow> active = windows.findByTenantIdAndStoreId(t, id).stream().filter(GovernedEntity::isActive).toList();
        boolean customer = active.stream().anyMatch(w -> w.getWindowType() == StoreOperatingWindow.WindowType.CUSTOMER);
        boolean fulfillment = active.stream().anyMatch(w -> w.getWindowType() == StoreOperatingWindow.WindowType.FULFILLMENT);
        boolean receivingHours = active.stream().anyMatch(w -> w.getWindowType() == StoreOperatingWindow.WindowType.RECEIVING);
        if (!customer) {
            blockers.add("no ACTIVE customer opening hours");
        }
        List<StoreSupplySource> supply = sources.findByTenantIdAndStoreId(t, id).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today)).toList();
        if (supply.isEmpty()) {
            blockers.add("no ACTIVE supply source today");
        }
        boolean delivered = deliveries.findByTenantIdAndStoreId(t, id).stream()
                .anyMatch(d -> d.isActive() && Rules.covers(d.getValidFrom(), d.getValidTo(), today));
        if (!delivered) {
            warnings.add("no ACTIVE delivery schedule today");
        }
        if (!receivingHours) {
            warnings.add("no ACTIVE receiving hours");
        }
        if (receiving.findByTenantIdAndStoreId(t, id).filter(GovernedEntity::isActive).isEmpty()) {
            warnings.add("no ACTIVE receiving limits");
        }
        if (assortments.findByTenantIdAndStoreId(t, id).stream().noneMatch(a -> a.isActive() && Rules.covers(a.getValidFrom(), a.getValidTo(), today))) {
            warnings.add("no ACTIVE assortment today");
        }
        if (itemProfiles.findByTenantIdAndStoreId(t, id).stream().noneMatch(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today))) {
            warnings.add("no ACTIVE item stock levels today: nothing will be replenished");
        }
        Optional<StorePickupConfiguration> pickup = pickups.findByTenantIdAndStoreId(t, id).filter(GovernedEntity::isActive);
        boolean returnsArea = areas.findByTenantIdAndStoreId(t, id).stream()
                .anyMatch(a -> a.isActive() && a.getAreaType() == StoreStorageArea.AreaType.RETURNS);
        List<String> enabled = new ArrayList<>();
        for (StoreFulfillmentCapability c : capabilities.findByTenantIdAndStoreId(t, id)) {
            if (!c.isActive() || !Boolean.TRUE.equals(c.isEnabled())) {
                continue;
            }
            enabled.add(c.getCapability().name());
            switch (c.getCapability()) {
                case BOPIS, CURBSIDE -> {
                    if (pickup.isEmpty()) {
                        blockers.add(c.getCapability() + " is on but the pickup setup is not ACTIVE");
                    } else if (c.getCapability() == Capability.CURBSIDE && pickup.get().getCurbsideSpaces() < 1) {
                        blockers.add("CURBSIDE is on but there are no curbside spaces");
                    }
                }
                case SHIP_FROM_STORE, SAME_DAY -> {
                    if (!fulfillment) {
                        blockers.add(c.getCapability() + " is on but there are no ACTIVE fulfillment hours");
                    }
                }
                case BORIS -> {
                    if (!returnsArea) {
                        blockers.add("BORIS is on but there is no ACTIVE returns area");
                    }
                }
            }
            boolean served = regions.findByTenantIdAndStoreId(t, id).stream()
                    .anyMatch(g -> g.isActive() && g.getServiceType().equals(c.getCapability().name()));
            if (!served && Rules.REGION_SERVICES.contains(c.getCapability().name())) {
                warnings.add(c.getCapability() + " is on but no ACTIVE service region sends orders here");
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("storeCode", s.getStoreCode());
        r.put("on", today);
        r.put("ready", blockers.isEmpty());
        r.put("blockers", blockers);
        r.put("warnings", warnings);
        r.put("capabilitiesOn", enabled.stream().sorted().toList());
        r.put("supplySources", supply.stream().sorted(Comparator.comparing(StoreSupplySource::getPriority))
                .map(StoreSupplySource::getSourceFacilityRef).toList());
        return r;
    }

    // ------------------------------------------------------------------ deliveries and replenishment

    /** The concrete delivery slots in the coming days: the weekly schedule, minus days the store does not receive. */
    public Map<String, Object> deliverySlots(String tenant, String code, LocalDate from, int days) {
        String t = tenants.read(tenant).tenantId();
        RetailStore s = store(t, code);
        LocalDate start = from == null ? localToday(s) : from;
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("storeCode", s.getStoreCode());
        r.put("timeZone", s.getTimeZone());
        r.put("slots", slots(t, s, start, Math.max(1, Math.min(days, 62)), null));
        return r;
    }

    private List<Map<String, Object>> slots(String t, RetailStore s, LocalDate start, int days, String onlySource) {
        List<StoreDeliverySchedule> schedule = deliveries.findByTenantIdAndStoreId(t, s.getId()).stream()
                .filter(d -> d.isActive() && (onlySource == null || d.getSourceFacilityRef().equals(onlySource)))
                .sorted(Comparator.comparing(StoreDeliverySchedule::getWindowStart)).toList();
        List<StoreCalendar.Weekly> weekly = weekly(t, s);
        List<StoreCalendar.Exception> ex = calendarExceptions(t, s);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            LocalDate d = start.plusDays(i);
            StoreCalendar.Day receivingDay = StoreCalendar.day(d, "RECEIVING", weekly, ex);
            for (StoreDeliverySchedule x : schedule) {
                if (x.getWeekday() != d.getDayOfWeek().getValue() || !Rules.covers(x.getValidFrom(), x.getValidTo(), d)) {
                    continue;
                }
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("date", d);
                v.put("dayName", d.getDayOfWeek().name());
                v.put("windowStart", x.getWindowStart());
                v.put("windowEnd", x.getWindowEnd());
                v.put("sourceFacilityCode", x.getSourceFacilityRef());
                v.put("routeCode", x.getRouteRef());
                boolean fits = receivingDay.spans().stream().anyMatch(sp -> sp.holds(x.getWindowStart(), x.getWindowEnd()));
                v.put("status", fits ? "SCHEDULED" : "CANCELLED");
                if (!fits) {
                    v.put("reason", receivingDay.closed() ? "the store does not receive on " + d : "outside the receiving hours on " + d + " "
                            + receivingDay.spans().stream().map(sp -> sp.opens() + "-" + sp.closes()).toList());
                }
                out.add(v);
            }
        }
        return out;
    }

    /**
     * What to order of an item given what is on hand: up to max stock in order multiples once stock is at or below the
     * reorder point, from the first-priority supply source, arriving with the first delivery from that source after its lead time.
     */
    public Map<String, Object> replenishment(String tenant, String code, String itemCode, BigDecimal onHand, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        RetailStore s = store(t, code);
        if (onHand == null || onHand.signum() < 0) {
            throw new ApiException.BadRequest("INVALID_ON_HAND", "onHand must be zero or more");
        }
        LocalDate day = on == null ? localToday(s) : on;
        String item = itemCode.trim().toUpperCase(Locale.ROOT);
        StoreItemProfile p = itemProfiles.findByTenantIdAndStoreIdAndItemRef(t, s.getId(), item).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), day)).findFirst()
                .orElseThrow(() -> new ApiException.NotFound("ACTIVE item profile", s.getStoreCode() + "/" + item + " on " + day));
        BigDecimal qty = Rules.orderQuantity(onHand, p.getReorderPoint(), p.getMaxStock(), p.getOrderMultiple());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("storeCode", s.getStoreCode());
        r.put("itemCode", item);
        r.put("on", day);
        r.put("onHand", Rules.num(onHand));
        r.put("reorderPoint", Rules.num(p.getReorderPoint()));
        r.put("maxStock", Rules.num(p.getMaxStock()));
        r.put("orderMultiple", Rules.num(p.getOrderMultiple()));
        r.put("caseOnly", p.isCaseOnly());
        r.put("orderNeeded", qty.signum() > 0);
        r.put("orderQuantity", Rules.num(qty));
        if (qty.signum() == 0) {
            r.put("reason", onHand.compareTo(p.getReorderPoint()) > 0 ? "stock is above the reorder point" : "stock is at max");
            return r;
        }
        if (s.getStatus() != RetailStore.StoreStatus.OPEN || !s.isActive()) {
            r.put("warning", "the store is " + (s.isActive() ? s.getStatus() : s.getLifecycleStatus()) + "; nothing will be delivered");
        }
        Optional<StoreSupplySource> source = sources.findByTenantIdAndStoreId(t, s.getId()).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), day))
                .min(Comparator.comparing(StoreSupplySource::getPriority));
        if (source.isEmpty()) {
            r.put("source", null);
            r.put("reason", "no ACTIVE supply source on " + day);
            return r;
        }
        StoreSupplySource src = source.get();
        LocalDate earliest = day.plusDays(src.getLeadTimeDays());
        r.put("sourceFacilityCode", src.getSourceFacilityRef());
        r.put("leadTimeDays", src.getLeadTimeDays());
        r.put("earliestArrival", earliest);
        r.put("deliverySlot", slots(t, s, earliest, DELIVERY_HORIZON_DAYS, src.getSourceFacilityRef()).stream()
                .filter(x -> "SCHEDULED".equals(x.get("status"))).findFirst().orElse(null));
        if (r.get("deliverySlot") == null) {
            r.put("reason", "no scheduled delivery from " + src.getSourceFacilityRef() + " within " + DELIVERY_HORIZON_DAYS + " days of " + earliest);
        }
        return r;
    }

    /** Where an item sits in the store today, and its stock levels. */
    public Map<String, Object> itemLocations(String tenant, String code, String itemCode) {
        String t = tenants.read(tenant).tenantId();
        RetailStore s = store(t, code);
        LocalDate today = localToday(s);
        String item = itemCode.trim().toUpperCase(Locale.ROOT);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("storeCode", s.getStoreCode());
        r.put("itemCode", item);
        r.put("on", today);
        r.put("stockLevels", itemProfiles.findByTenantIdAndStoreIdAndItemRef(t, s.getId(), item).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today)).findFirst()
                .map(x -> view(MasterType.ITEM_PROFILE, x)).orElse(null));
        r.put("locations", placements.findByTenantIdAndStoreIdAndItemRef(t, s.getId(), item).stream()
                .filter(x -> x.isActive() && Rules.covers(x.getValidFrom(), x.getValidTo(), today)).map(x -> {
                    StoreShelf shelf = shelves.findById(x.getShelfId()).orElseThrow();
                    StoreStorageArea area = areas.findById(shelf.getAreaId()).orElseThrow();
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("shelfCode", shelf.getShelfCode());
                    v.put("areaCode", area.getCode());
                    v.put("areaType", area.getAreaType().name());
                    v.put("departmentCode", shelf.getDepartmentId() == null ? null
                            : departments.findById(shelf.getDepartmentId()).map(StoreDepartment::getCode).orElse(null));
                    v.put("facings", x.getFacings());
                    v.put("capacityEach", x.getCapacityEach());
                    return v;
                }).toList());
        return r;
    }

    // ------------------------------------------------------------------ fulfillment

    /**
     * Which store serves a customer's postal code for a service: ACTIVE regions of the country whose prefix starts the
     * postal code, longest prefix first, then priority. A candidate is eligible when the store trades (ACTIVE, OPEN) and
     * has the capability ACTIVE and on; past the cut-off in the store's time zone the order goes out the next day.
     */
    public Map<String, Object> fulfillmentStores(String tenant, String country, String postalCode, String service) {
        String t = tenants.read(tenant).tenantId();
        String cc = country == null ? "" : country.trim().toUpperCase(Locale.ROOT);
        String postal = Rules.postal(postalCode);
        String svc = Rules.oneOf(service, Rules.REGION_SERVICES, "service");
        if (postal == null || postal.isEmpty()) {
            throw new ApiException.BadRequest("POSTAL_CODE_REQUIRED", "postalCode is required");
        }
        List<StoreServiceRegion> matches = regions.findByTenantIdAndCountryCode(t, cc).stream()
                .filter(g -> g.isActive() && g.getServiceType().equals(svc) && postal.startsWith(g.getPostalPrefix()))
                .sorted(Comparator.comparing((StoreServiceRegion g) -> -g.getPostalPrefix().length()).thenComparing(StoreServiceRegion::getPriority))
                .toList();
        List<Map<String, Object>> candidates = new ArrayList<>();
        for (StoreServiceRegion g : matches) {
            RetailStore s = stores.findById(g.getStoreId()).orElseThrow();
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("storeCode", s.getStoreCode());
            v.put("name", s.getName());
            v.put("postalPrefix", g.getPostalPrefix());
            v.put("priority", g.getPriority());
            List<String> reasons = new ArrayList<>();
            if (!s.isActive()) {
                reasons.add("the store record is " + s.getLifecycleStatus());
            }
            if (s.getStatus() != RetailStore.StoreStatus.OPEN) {
                reasons.add("the store is " + s.getStatus());
            }
            Optional<StoreFulfillmentCapability> cap = capabilities.findByTenantIdAndStoreId(t, s.getId()).stream()
                    .filter(c -> c.isActive() && Boolean.TRUE.equals(c.isEnabled()) && c.getCapability().name().equals(svc)).findFirst();
            if (cap.isEmpty()) {
                reasons.add(svc + " is not switched on");
            }
            ZonedDateTime local = ZonedDateTime.now(clock).withZoneSameInstant(ZoneId.of(s.getTimeZone()));
            v.put("localTime", local.toLocalDateTime().withNano(0).toString());
            cap.ifPresent(c -> {
                v.put("cutoffLocal", c.getCutoffLocal());
                v.put("dailyOrderLimit", c.getDailyOrderLimit());
                v.put("goesOut", c.getCutoffLocal() == null || local.toLocalTime().isBefore(c.getCutoffLocal()) ? "TODAY" : "NEXT_DAY");
            });
            v.put("eligible", reasons.isEmpty());
            v.put("reasons", reasons);
            candidates.add(v);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("countryCode", cc);
        r.put("postalCode", postal);
        r.put("service", svc);
        r.put("chosen", candidates.stream().filter(v -> Boolean.TRUE.equals(v.get("eligible"))).findFirst().map(v -> v.get("storeCode")).orElse(null));
        r.put("candidates", candidates);
        return r;
    }

    // ------------------------------------------------------------------ lookups

    /** Which store does a code in another system (a POS store number) mean? ACTIVE mappings only. */
    public Map<String, Object> resolvePos(String tenant, String system, String externalCode) {
        String t = tenants.read(tenant).tenantId();
        String sys = system == null ? "" : system.trim().toUpperCase(Locale.ROOT);
        String ext = externalCode == null ? "" : externalCode.trim();
        StorePosMapping m = posCodes.findByTenantIdAndSourceSystemAndExternalStoreCode(t, sys, ext).filter(GovernedEntity::isActive)
                .orElseThrow(() -> new ApiException.NotFound("ACTIVE POS mapping", sys + "/" + ext));
        RetailStore s = stores.findById(m.getStoreId()).orElseThrow();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("sourceSystem", sys);
        r.put("externalStoreCode", ext);
        r.put("storeCode", s.getStoreCode());
        r.put("name", s.getName());
        r.put("facilityCode", s.getFacilityRef());
        r.put("storeStatus", s.getStatus().name());
        r.put("status", s.getLifecycleStatus().name());
        return r;
    }

    /** The stores in a cluster on a day (default today), ACTIVE memberships only. */
    public Map<String, Object> clusterStores(String tenant, String clusterCode, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        StoreCluster c = clusters.findByTenantIdAndCode(t, clusterCode.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("StoreCluster", clusterCode));
        LocalDate day = on == null ? LocalDate.now(clock) : on;
        Map<String, Object> r = new LinkedHashMap<>(view(MasterType.STORE_CLUSTER, c));
        r.put("on", day);
        r.put("stores", members.findByTenantIdAndClusterId(t, c.getId()).stream()
                .filter(m -> m.isActive() && Rules.covers(m.getValidFrom(), m.getValidTo(), day))
                .map(m -> stores.findById(m.getStoreId()).orElseThrow())
                .sorted(Comparator.comparing(RetailStore::getStoreCode)).map(s -> {
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("storeCode", s.getStoreCode());
                    v.put("name", s.getName());
                    v.put("storeStatus", s.getStatus().name());
                    v.put("status", s.getLifecycleStatus().name());
                    return v;
                }).toList());
        return r;
    }

    // ------------------------------------------------------------------ helpers

    private RetailStore store(String t, String code) {
        return stores.findByTenantIdAndStoreCode(t, code == null ? "" : code.trim().toUpperCase(Locale.ROOT))
                .filter(Rules::live)
                .orElseThrow(() -> new ApiException.NotFound("RetailStore", code));
    }

    private LocalDate localToday(RetailStore s) {
        return LocalDate.now(clock.withZone(ZoneId.of(s.getTimeZone())));
    }

    private List<StoreCalendar.Weekly> weekly(String t, RetailStore s) {
        return windows.findByTenantIdAndStoreId(t, s.getId()).stream().filter(GovernedEntity::isActive)
                .map(w -> new StoreCalendar.Weekly(w.getWeekday(), w.getWindowType().name(), w.getOpensAt(), w.getClosesAt())).toList();
    }

    private List<StoreCalendar.Exception> calendarExceptions(String t, RetailStore s) {
        return exceptions.findByTenantIdAndStoreId(t, s.getId()).stream().filter(GovernedEntity::isActive)
                .map(e -> new StoreCalendar.Exception(e.getExceptionDate(), e.getWindowType(), Boolean.TRUE.equals(e.isClosed()),
                        e.getOpensAt(), e.getClosesAt())).toList();
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return new LinkedHashMap<>(h.view(e));
    }

    private <E extends GovernedEntity> List<Map<String, Object>> live(List<E> list, MasterType type) {
        return list.stream().filter(Rules::live).map(e -> view(type, e)).toList();
    }
}
