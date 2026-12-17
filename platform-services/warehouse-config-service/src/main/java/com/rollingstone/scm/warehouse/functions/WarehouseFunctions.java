package com.rollingstone.scm.warehouse.functions;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.warehouse.catalog.HandlerRegistry;
import com.rollingstone.scm.warehouse.catalog.MasterType;
import com.rollingstone.scm.warehouse.catalog.TypeHandler;
import com.rollingstone.scm.warehouse.catalog.handlers.Rules;
import com.rollingstone.scm.warehouse.catalog.handlers.WarehouseRefs;
import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.model.*;
import com.rollingstone.scm.warehouse.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.warehouse.tenant.TenantContext;

/**
 * Read models the floor systems and other services ask for, built from one tenant's configuration:
 * <ul>
 *   <li>warehouse layout: zones with their aisles and location counts, doors, yard, equipment, work areas, paths,
 *       strategies in force and the printing label revisions - one call for a warehouse's whole picture;</li>
 *   <li>location by barcode: what a scanner (RF gun) gets back when it reads a location label;</li>
 *   <li>putaway candidates: where goods of a handling class, weight and volume may go - storage compatibility,
 *       temperature, capacity and the operational state applied;</li>
 *   <li>the strategies in force for a warehouse and type at an instant, in priority order;</li>
 *   <li>a pick path's route: its ACTIVE steps in order, flagging stops that cannot be visited today.</li>
 * </ul>
 * Only ACTIVE records count, and a location is usable only when it is ACTIVE and OPEN.
 */
@Service
@Transactional(readOnly = true)
public class WarehouseFunctions {

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final WarehouseRefs refs;
    private final Warehouse.Repository warehouses;
    private final Zone.Repository zones;
    private final ZoneType.Repository zoneTypes;
    private final Aisle.Repository aisles;
    private final Rack.Repository racks;
    private final Location.Repository locations;
    private final LocationType.Repository locationTypes;
    private final LocationCapacity.Repository capacities;
    private final StorageCompatibility.Repository compatibility;
    private final DockDoor.Repository doors;
    private final YardPosition.Repository yard;
    private final Equipment.Repository equipment;
    private final EquipmentType.Repository equipmentTypes;
    private final WorkArea.Repository workAreas;
    private final WorkAreaZone.Repository workAreaZones;
    private final PackingStation.Repository stations;
    private final PickPath.Repository pickPaths;
    private final PickPathStep.Repository steps;
    private final WarehouseStrategy.Repository strategies;
    private final WaveTemplate.Repository waves;
    private final LabelTemplate.Repository labels;
    private final Clock clock;
    private final com.rollingstone.scm.warehouse.remote.OwnerServices owners;

    public WarehouseFunctions(TenantContext tenants, HandlerRegistry handlers, WarehouseRefs refs, Warehouse.Repository warehouses,
                              Zone.Repository zones, ZoneType.Repository zoneTypes, Aisle.Repository aisles, Rack.Repository racks,
                              Location.Repository locations, LocationType.Repository locationTypes, LocationCapacity.Repository capacities,
                              StorageCompatibility.Repository compatibility, DockDoor.Repository doors, YardPosition.Repository yard,
                              Equipment.Repository equipment, EquipmentType.Repository equipmentTypes, WorkArea.Repository workAreas,
                              WorkAreaZone.Repository workAreaZones, PackingStation.Repository stations, PickPath.Repository pickPaths,
                              PickPathStep.Repository steps, WarehouseStrategy.Repository strategies, WaveTemplate.Repository waves,
                              LabelTemplate.Repository labels, Clock clock,
                              com.rollingstone.scm.warehouse.remote.OwnerServices owners) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.refs = refs;
        this.warehouses = warehouses;
        this.zones = zones;
        this.zoneTypes = zoneTypes;
        this.aisles = aisles;
        this.racks = racks;
        this.locations = locations;
        this.locationTypes = locationTypes;
        this.capacities = capacities;
        this.compatibility = compatibility;
        this.doors = doors;
        this.yard = yard;
        this.equipment = equipment;
        this.equipmentTypes = equipmentTypes;
        this.workAreas = workAreas;
        this.workAreaZones = workAreaZones;
        this.stations = stations;
        this.pickPaths = pickPaths;
        this.steps = steps;
        this.strategies = strategies;
        this.waves = waves;
        this.labels = labels;
        this.clock = clock;
        this.owners = owners;
    }

    // ------------------------------------------------------------------ layout

    public Map<String, Object> layout(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        Warehouse w = warehouse(t, code);
        Map<String, Object> out = new LinkedHashMap<>(view(MasterType.WAREHOUSE, w));
        List<Zone> zoneList = zones.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()).stream().filter(Rules::live).toList();
        Map<Long, List<Location>> byZone = zoneList.isEmpty() ? Map.of()
                : locations.findByTenantIdAndZoneIdInOrderByPickSequenceAscCodeAsc(t, zoneList.stream().map(Zone::getId).toList()).stream()
                .filter(Rules::live).collect(Collectors.groupingBy(Location::getZoneId));
        Map<Long, LocationCapacity> capacityOf = capacityByLocation(t, byZone.values().stream().flatMap(List::stream).toList());

        List<Map<String, Object>> zoneViews = new ArrayList<>();
        int totalLocations = 0;
        int usable = 0;
        for (Zone z : zoneList) {
            Map<String, Object> zv = view(MasterType.ZONE, z);
            List<Location> locs = byZone.getOrDefault(z.getId(), List.of());
            totalLocations += locs.size();
            long open = locs.stream().filter(l -> l.isActive() && l.getOperationalState() == Location.OperationalState.OPEN).count();
            usable += (int) open;
            zv.put("aisles", aisles.findByTenantIdAndZoneIdOrderByTraversalOrderAscCodeAsc(t, z.getId()).stream().filter(Rules::live).map(a -> {
                Map<String, Object> av = new LinkedHashMap<>();
                av.put("code", a.getCode());
                av.put("traversalOrder", a.getTraversalOrder());
                av.put("status", a.getLifecycleStatus().name());
                av.put("racks", racks.findByTenantIdAndAisleIdOrderByCode(t, a.getId()).stream().filter(Rules::live)
                        .map(r -> r.getCode() + " (" + r.getRackType() + ")").toList());
                return av;
            }).toList());
            zv.put("locationCount", locs.size());
            zv.put("usableLocations", open);
            zv.put("locationsByState", countBy(locs, l -> l.getOperationalState().name()));
            zv.put("locationsByType", countBy(locs, l -> code(locationTypes, l.getLocationTypeId())));
            zv.put("capacity", capacityTotals(locs.stream().map(l -> capacityOf.get(l.getId())).filter(c -> c != null && c.isActive()).toList()));
            zoneViews.add(zv);
        }
        out.put("zones", zoneViews);
        out.put("locationCount", totalLocations);
        out.put("usableLocations", usable);
        out.put("dockDoors", live(doors.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()), MasterType.DOCK_DOOR));
        out.put("yardPositions", countBy(yard.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()).stream().filter(GovernedEntity::isActive).toList(),
                y -> y.getPositionType().name()));
        out.put("equipment", countBy(equipment.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()).stream().filter(GovernedEntity::isActive).toList(),
                e -> code(equipmentTypes, e.getEquipmentTypeId())));
        out.put("workAreas", workAreas.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()).stream().filter(Rules::live).map(a -> {
            Map<String, Object> v = view(MasterType.WORK_AREA, a);
            v.put("zones", workAreaZones.findByTenantIdAndWorkAreaId(t, a.getId()).stream().filter(Rules::live)
                    .map(m -> refs.zoneById(m.getZoneId()).getCode()).sorted().toList());
            v.put("packingStations", stations.findByTenantIdAndWorkAreaId(t, a.getId()).stream().filter(Rules::live)
                    .map(s -> s.getCode() + " (" + s.getStationType() + ")").sorted().toList());
            return v;
        }).toList());
        out.put("pickPaths", live(pickPaths.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()), MasterType.PICK_PATH));
        Instant now = clock.instant();
        out.put("strategiesInForce", strategies.findByTenantIdAndWarehouseIdOrderByStrategyTypeAscPriorityAsc(t, w.getId()).stream()
                .filter(s -> s.isActive() && Rules.covers(s.getEffectiveFrom(), s.getEffectiveTo(), now))
                .map(s -> view(MasterType.WAREHOUSE_STRATEGY, s)).toList());
        out.put("waveTemplates", live(waves.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()), MasterType.WAVE_TEMPLATE));
        out.put("labelTemplates", labels.findByTenantIdAndWarehouseIdOrderByCodeAscRevisionAsc(t, w.getId()).stream()
                .filter(GovernedEntity::isActive).map(l -> view(MasterType.LABEL_TEMPLATE, l)).toList());
        return out;
    }

    // ------------------------------------------------------------------ location by barcode

    /** What a scanner gets back for a location label: the full address, what the location allows and whether it is usable now. */
    public Map<String, Object> locationByBarcode(String tenant, String barcode) {
        String t = tenants.read(tenant).tenantId();
        Location l = locations.findByTenantIdAndBarcode(t, barcode == null ? "" : barcode.trim())
                .orElseThrow(() -> new ApiException.NotFound("Location with barcode", barcode));
        Map<String, Object> v = view(MasterType.LOCATION, l);
        Zone z = refs.zoneById(l.getZoneId());
        LocationType type = locationTypes.findById(l.getLocationTypeId()).orElseThrow();
        v.put("address", refs.locationAddress(l));
        v.put("zoneTypeCode", code(zoneTypes, z.getZoneTypeId()));
        v.put("temperatureProfileCode", z.getTemperatureProfileRef());
        v.put("pickable", type.isPickable());
        v.put("reservable", type.isReservable());
        v.put("mixedItemAllowed", type.isMixedItemAllowed());
        v.put("mixedLotAllowed", type.isMixedLotAllowed());
        v.put("capacity", capacities.findByTenantIdAndLocationId(t, l.getId()).filter(GovernedEntity::isActive)
                .map(c -> view(MasterType.LOCATION_CAPACITY, c)).orElse(null));
        v.put("usable", usable(l, z));
        v.put("reason", usable(l, z) ? null : !l.isActive() ? "Location is " + l.getLifecycleStatus()
                : !z.isActive() ? "Zone " + z.getCode() + " is " + z.getLifecycleStatus() : "Location is " + l.getOperationalState());
        return v;
    }

    // ------------------------------------------------------------------ putaway candidates

    /**
     * Where goods may be put away: ACTIVE and OPEN locations of reservable types in ACTIVE zones, whose type is not
     * excluded for the handling class (ACTIVE storage rule with allowed = false), in a zone with the required
     * temperature profile, and with room for the weight, volume and pallets given (locations without an ACTIVE
     * capacity record are listed last, as "capacity unknown"). Forward-pick zones first, then by zone and pick sequence.
     */
    public Map<String, Object> putawayCandidates(String tenant, String code, String handlingClass, String temperatureProfile,
                                                 BigDecimal weightKg, BigDecimal volumeM3, Integer pallets, int limit) {
        String t = tenants.read(tenant).tenantId();
        Warehouse w = warehouse(t, code);
        Rules.positive(weightKg, "weightKg");
        Rules.positive(volumeM3, "volumeM3");
        Rules.positive(pallets, "pallets");
        int max = Math.max(1, Math.min(limit, 200));
        String handling = blankToUpper(handlingClass);
        String temperature = blankToUpper(temperatureProfile);
        // an unknown class or profile would silently give a wrong answer (no rule, no matching zone): ask the owner
        List<com.rollingstone.scm.warehouse.remote.OwnerServices.Ref> asked = new ArrayList<>();
        if (handling != null) {
            asked.add(com.rollingstone.scm.warehouse.remote.OwnerServices.Ref.handlingProfile(handling, "handlingClass"));
        }
        if (temperature != null) {
            asked.add(com.rollingstone.scm.warehouse.remote.OwnerServices.Ref.temperatureProfile(temperature, "temperatureProfile"));
        }
        if (!asked.isEmpty()) {
            owners.requireActive(t, asked);
        }
        Set<Long> excludedTypes = new HashSet<>();
        if (handling != null) {
            compatibility.findByTenantIdAndWarehouseIdAndHandlingClassAndLifecycleStatus(t, w.getId(), handling, Lifecycle.ACTIVE).stream()
                    .filter(r -> !r.isAllowed()).forEach(r -> excludedTypes.add(r.getLocationTypeId()));
        }
        List<Zone> zoneList = zones.findByTenantIdAndWarehouseIdOrderByCode(t, w.getId()).stream().filter(GovernedEntity::isActive).toList();
        Map<Long, Zone> zoneById = zoneList.stream().collect(Collectors.toMap(Zone::getId, Function.identity()));
        Map<Long, LocationType> typeById = locationTypes.findByTenantIdAndLifecycleStatus(t, Lifecycle.ACTIVE).stream()
                .collect(Collectors.toMap(LocationType::getId, Function.identity()));
        List<Location> all = zoneList.isEmpty() ? List.of()
                : locations.findByTenantIdAndZoneIdInOrderByPickSequenceAscCodeAsc(t, zoneList.stream().map(Zone::getId).toList());
        Map<Long, LocationCapacity> capacityOf = capacityByLocation(t, all);

        Map<String, Integer> skipped = new TreeMap<>();
        List<Map<String, Object>> fits = new ArrayList<>();
        List<Map<String, Object>> unknown = new ArrayList<>();
        for (Location l : all) {
            Zone z = zoneById.get(l.getZoneId());
            LocationType type = typeById.get(l.getLocationTypeId());
            String reason = !l.isActive() ? "NOT_ACTIVE"
                    : l.getOperationalState() != Location.OperationalState.OPEN ? l.getOperationalState().name()
                    : type == null || !type.isReservable() ? "TYPE_NOT_RESERVABLE"
                    : excludedTypes.contains(type.getId()) ? "STORAGE_NOT_ALLOWED"
                    : temperature != null && !temperature.equals(z.getTemperatureProfileRef()) ? "TEMPERATURE_MISMATCH"
                    : null;
            LocationCapacity c = capacityOf.get(l.getId());
            boolean known = c != null && c.isActive();
            if (reason == null && known) {
                reason = exceeds(c, weightKg, volumeM3, pallets);
            }
            if (reason != null) {
                skipped.merge(reason, 1, Integer::sum);
                continue;
            }
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("address", refs.locationAddress(l));
            v.put("zoneCode", z.getCode());
            v.put("zoneTypeCode", code(zoneTypes, z.getZoneTypeId()));
            v.put("locationCode", l.getCode());
            v.put("barcode", l.getBarcode());
            v.put("locationTypeCode", type.getCode());
            v.put("pickable", type.isPickable());
            v.put("pickSequence", l.getPickSequence());
            v.put("capacityKnown", known);
            if (known) {
                v.put("maxWeightKg", Rules.num(c.getMaxWeightKg()));
                v.put("maxVolumeM3", Rules.num(c.getMaxVolumeM3()));
                v.put("maxPallets", c.getMaxPallets());
            }
            (known ? fits : unknown).add(v);
        }
        Comparator<Map<String, Object>> order = Comparator.comparing((Map<String, Object> v) -> !"FORWARD_PICK".equals(v.get("zoneTypeCode")))
                .thenComparing(v -> (String) v.get("zoneCode")).thenComparing(v -> (Integer) v.get("pickSequence"));
        fits.sort(order);
        unknown.sort(order);
        List<Map<String, Object>> candidates = new ArrayList<>(fits);
        candidates.addAll(unknown);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("warehouseCode", w.getCode());
        out.put("handlingClass", handling);
        out.put("temperatureProfileCode", temperature);
        out.put("weightKg", Rules.num(weightKg));
        out.put("volumeM3", Rules.num(volumeM3));
        out.put("pallets", pallets);
        out.put("candidateCount", candidates.size());
        out.put("candidates", candidates.subList(0, Math.min(max, candidates.size())));
        out.put("skipped", skipped);
        return out;
    }

    private static String exceeds(LocationCapacity c, BigDecimal weightKg, BigDecimal volumeM3, Integer pallets) {
        if (weightKg != null && c.getMaxWeightKg() != null && weightKg.compareTo(c.getMaxWeightKg()) > 0) {
            return "TOO_HEAVY";
        }
        if (volumeM3 != null && c.getMaxVolumeM3() != null && volumeM3.compareTo(c.getMaxVolumeM3()) > 0) {
            return "TOO_LARGE";
        }
        if (pallets != null && c.getMaxPallets() != null && pallets > c.getMaxPallets()) {
            return "TOO_MANY_PALLETS";
        }
        return null;
    }

    // ------------------------------------------------------------------ strategies in force

    public Map<String, Object> effectiveStrategies(String tenant, String code, String type, Instant at) {
        String t = tenants.read(tenant).tenantId();
        Warehouse w = warehouse(t, code);
        WarehouseStrategy.StrategyType st = Rules.oneOf(type, WarehouseStrategy.StrategyType.class, "type");
        Instant when = at == null ? clock.instant() : at;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("warehouseCode", w.getCode());
        out.put("strategyType", st.name());
        out.put("at", when);
        out.put("strategies", strategies.findByTenantIdAndWarehouseIdAndStrategyType(t, w.getId(), st).stream()
                .filter(s -> s.isActive() && Rules.covers(s.getEffectiveFrom(), s.getEffectiveTo(), when))
                .sorted(Comparator.comparing(WarehouseStrategy::getPriority))
                .map(s -> view(MasterType.WAREHOUSE_STRATEGY, s)).toList());
        return out;
    }

    // ------------------------------------------------------------------ pick route

    public Map<String, Object> route(String tenant, String code, String pathCode) {
        String t = tenants.read(tenant).tenantId();
        Warehouse w = warehouse(t, code);
        PickPath p = pickPaths.findByTenantIdAndWarehouseIdAndCode(t, w.getId(), WarehouseRefs.norm(pathCode))
                .orElseThrow(() -> new ApiException.NotFound("Pick path", w.getCode() + "/" + pathCode));
        List<Map<String, Object>> stops = new ArrayList<>();
        for (PickPathStep s : steps.findByTenantIdAndPickPathIdOrderBySequenceNo(t, p.getId())) {
            if (!s.isActive()) {
                continue;
            }
            Location l = refs.locationById(s.getLocationId());
            Zone z = refs.zoneById(l.getZoneId());
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("sequenceNo", s.getSequenceNo());
            v.put("address", refs.locationAddress(l));
            v.put("barcode", l.getBarcode());
            v.put("visitable", usable(l, z));
            v.put("operationalState", l.getOperationalState().name());
            stops.add(v);
        }
        Map<String, Object> out = new LinkedHashMap<>(view(MasterType.PICK_PATH, p));
        out.put("pathActive", p.isActive());
        out.put("stops", stops);
        out.put("visitableStops", stops.stream().filter(v -> Boolean.TRUE.equals(v.get("visitable"))).count());
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private Warehouse warehouse(String tenantId, String code) {
        return warehouses.findByTenantIdAndCode(tenantId, WarehouseRefs.norm(code))
                .orElseThrow(() -> new ApiException.NotFound("Warehouse", code));
    }

    private static boolean usable(Location l, Zone z) {
        return l.isActive() && z.isActive() && l.getOperationalState() == Location.OperationalState.OPEN;
    }

    private Map<Long, LocationCapacity> capacityByLocation(String tenantId, List<Location> locs) {
        if (locs.isEmpty()) {
            return Map.of();
        }
        return capacities.findByTenantIdAndLocationIdIn(tenantId, locs.stream().map(Location::getId).toList()).stream()
                .collect(Collectors.toMap(LocationCapacity::getLocationId, Function.identity(), (a, b) -> a));
    }

    private static Map<String, Object> capacityTotals(List<LocationCapacity> list) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("locationsWithCapacity", list.size());
        m.put("maxWeightKg", Rules.num(list.stream().map(LocationCapacity::getMaxWeightKg).filter(x -> x != null).reduce(BigDecimal.ZERO, BigDecimal::add)));
        m.put("maxVolumeM3", Rules.num(list.stream().map(LocationCapacity::getMaxVolumeM3).filter(x -> x != null).reduce(BigDecimal.ZERO, BigDecimal::add)));
        m.put("palletPositions", list.stream().map(LocationCapacity::getMaxPallets).filter(x -> x != null).mapToInt(Integer::intValue).sum());
        return m;
    }

    private static <T> Map<String, Long> countBy(List<T> list, Function<T, String> key) {
        return list.stream().collect(Collectors.groupingBy(key, TreeMap::new, Collectors.counting()));
    }

    private static String code(com.rollingstone.scm.warehouse.model.CodedRepository<? extends CodedEntity> repo, Long id) {
        return id == null ? null : repo.findById(id).map(CodedEntity::getCode).orElse("#" + id);
    }

    private static String blankToUpper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return new LinkedHashMap<>(h.view(e));
    }

    private <E extends GovernedEntity> List<Map<String, Object>> live(List<E> list, MasterType type) {
        return list.stream().filter(Rules::live).map(e -> view(type, e)).toList();
    }
}
