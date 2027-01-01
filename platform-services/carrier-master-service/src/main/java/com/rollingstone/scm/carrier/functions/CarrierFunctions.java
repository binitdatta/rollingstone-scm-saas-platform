package com.rollingstone.scm.carrier.functions;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.carrier.catalog.HandlerRegistry;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.TypeHandler;
import com.rollingstone.scm.carrier.catalog.handlers.CarrierQualification;
import com.rollingstone.scm.carrier.catalog.handlers.Rules;
import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.AccessorialType;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierAccessorialRate;
import com.rollingstone.scm.carrier.model.CarrierComplianceDocument;
import com.rollingstone.scm.carrier.model.CarrierContact;
import com.rollingstone.scm.carrier.model.CarrierContract;
import com.rollingstone.scm.carrier.model.CarrierEquipment;
import com.rollingstone.scm.carrier.model.CarrierInsurance;
import com.rollingstone.scm.carrier.model.CarrierIntegrationProfile;
import com.rollingstone.scm.carrier.model.CarrierLane;
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.CarrierServiceConstraint;
import com.rollingstone.scm.carrier.model.CarrierSite;
import com.rollingstone.scm.carrier.model.FreightRateCard;
import com.rollingstone.scm.carrier.model.FreightRateCard.RateBasis;
import com.rollingstone.scm.carrier.model.FreightRateTier;
import com.rollingstone.scm.carrier.model.FuelSurchargeSchedule;
import com.rollingstone.scm.carrier.model.FuelSurchargeTier;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.TransportLane;
import com.rollingstone.scm.carrier.model.TransportZone;
import com.rollingstone.scm.carrier.model.TransportZoneMember;
import com.rollingstone.scm.carrier.remote.OwnerServices;
import com.rollingstone.scm.carrier.tenant.TenantContext;

/**
 * Read models other services and the UI ask for: a carrier's whole profile, whether freight may be tendered to it on a
 * day (and why not), which zone a postal code lies in, what shipping a consignment would cost with whom and arrive when
 * (rate shopping), which policies and permits run out soon, and which carriers are not qualified.
 */
@Service
@Transactional(readOnly = true)
public class CarrierFunctions {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /** What a consignment is, for {@link #shippingOptions}. */
    public record Shipment(String from, String to, BigDecimal weightKg, Integer pallets, LocalDate shipDate, boolean hazmat,
                           boolean coldChain, BigDecimal lengthCm, BigDecimal girthCm, BigDecimal fuelIndex, List<String> accessorials,
                           String carrier) {
    }

    private final TenantContext tenants;
    private final HandlerRegistry handlers;
    private final Carrier.Repository carriers;
    private final CarrierSite.Repository sites;
    private final CarrierContact.Repository contacts;
    private final CarrierEquipment.Repository equipment;
    private final CarrierIntegrationProfile.Repository integrations;
    private final CarrierService.Repository services;
    private final CarrierServiceConstraint.Repository constraints;
    private final TransportZone.Repository zones;
    private final TransportZoneMember.Repository members;
    private final TransportLane.Repository lanes;
    private final CarrierLane.Repository carrierLanes;
    private final CarrierContract.Repository contracts;
    private final FreightRateCard.Repository rateCards;
    private final FreightRateTier.Repository rateTiers;
    private final AccessorialType.Repository accessorialTypes;
    private final CarrierAccessorialRate.Repository accessorialRates;
    private final FuelSurchargeSchedule.Repository fuelSchedules;
    private final FuelSurchargeTier.Repository fuelTiers;
    private final CarrierInsurance.Repository insurance;
    private final CarrierComplianceDocument.Repository documents;
    private final CarrierQualification qualification;
    private final Clock clock;
    private final OwnerServices owners;

    public CarrierFunctions(TenantContext tenants, HandlerRegistry handlers, Carrier.Repository carriers, CarrierSite.Repository sites,
                            CarrierContact.Repository contacts, CarrierEquipment.Repository equipment,
                            CarrierIntegrationProfile.Repository integrations, CarrierService.Repository services,
                            CarrierServiceConstraint.Repository constraints, TransportZone.Repository zones,
                            TransportZoneMember.Repository members, TransportLane.Repository lanes, CarrierLane.Repository carrierLanes,
                            CarrierContract.Repository contracts, FreightRateCard.Repository rateCards, FreightRateTier.Repository rateTiers,
                            AccessorialType.Repository accessorialTypes, CarrierAccessorialRate.Repository accessorialRates,
                            FuelSurchargeSchedule.Repository fuelSchedules, FuelSurchargeTier.Repository fuelTiers,
                            CarrierInsurance.Repository insurance, CarrierComplianceDocument.Repository documents,
                            CarrierQualification qualification, Clock clock, OwnerServices owners) {
        this.owners = owners;
        this.tenants = tenants;
        this.handlers = handlers;
        this.carriers = carriers;
        this.sites = sites;
        this.contacts = contacts;
        this.equipment = equipment;
        this.integrations = integrations;
        this.services = services;
        this.constraints = constraints;
        this.zones = zones;
        this.members = members;
        this.lanes = lanes;
        this.carrierLanes = carrierLanes;
        this.contracts = contracts;
        this.rateCards = rateCards;
        this.rateTiers = rateTiers;
        this.accessorialTypes = accessorialTypes;
        this.accessorialRates = accessorialRates;
        this.fuelSchedules = fuelSchedules;
        this.fuelTiers = fuelTiers;
        this.insurance = insurance;
        this.documents = documents;
        this.qualification = qualification;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ profile

    public Map<String, Object> profile(String tenant, String code) {
        String t = tenants.read(tenant).tenantId();
        Carrier c = carrier(t, code);
        LocalDate today = LocalDate.now(clock);
        Map<String, Object> p = new LinkedHashMap<>(view(MasterType.CARRIER, c));
        p.put("qualificationGaps", c.isActive() ? qualification.missing(c, today) : List.of("the carrier record is " + c.getLifecycleStatus()));
        p.put("sites", live(sites.findByTenantIdAndCarrierId(t, c.getId()), MasterType.CARRIER_SITE));
        p.put("contacts", live(contacts.findByTenantIdAndCarrierId(t, c.getId()), MasterType.CARRIER_CONTACT));
        p.put("equipment", live(equipment.findByTenantIdAndCarrierId(t, c.getId()), MasterType.CARRIER_EQUIPMENT));
        p.put("integrations", live(integrations.findByTenantIdAndCarrierId(t, c.getId()), MasterType.INTEGRATION_PROFILE));

        List<Map<String, Object>> svcs = new ArrayList<>();
        for (CarrierService s : services.findByTenantIdAndCarrierId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CarrierService::getServiceCode)).toList()) {
            Map<String, Object> v = view(MasterType.CARRIER_SERVICE, s);
            v.put("limits", constraints.findByTenantIdAndServiceId(t, s.getId()).filter(Rules::live)
                    .map(x -> view(MasterType.SERVICE_CONSTRAINT, x)).orElse(null));
            svcs.add(v);
        }
        p.put("services", svcs);

        p.put("lanes", carrierLanes.findByTenantIdAndCarrierId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CarrierLane::getPriority).thenComparing(CarrierLane::getValidFrom)).map(l -> {
                    Map<String, Object> v = view(MasterType.CARRIER_LANE, l);
                    v.put("validToday", l.isActive() && Rules.covers(l.getValidFrom(), l.getValidTo(), today));
                    v.put("rateCards", live(rateCards.findByTenantIdAndCarrierLaneId(t, l.getId()), MasterType.RATE_CARD));
                    return v;
                }).toList());

        p.put("contracts", contracts.findByTenantIdAndCarrierId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CarrierContract::getValidFrom).reversed()).map(k -> {
                    Map<String, Object> v = view(MasterType.CARRIER_CONTRACT, k);
                    v.put("rateCards", live(rateCards.findByTenantIdAndContractId(t, k.getId()), MasterType.RATE_CARD));
                    v.put("accessorialRates", live(accessorialRates.findByTenantIdAndContractId(t, k.getId()), MasterType.ACCESSORIAL_RATE));
                    v.put("fuelSchedules", fuelSchedules.findByTenantIdAndContractId(t, k.getId()).stream().filter(Rules::live).map(f -> {
                        Map<String, Object> fv = view(MasterType.FUEL_SCHEDULE, f);
                        fv.put("tiers", fuelTiers.findByTenantIdAndScheduleId(t, f.getId()).stream().filter(Rules::live)
                                .sorted(Comparator.comparing(FuelSurchargeTier::getIndexLower)).map(x -> view(MasterType.FUEL_TIER, x)).toList());
                        return fv;
                    }).toList());
                    return v;
                }).toList());

        p.put("insurance", insurance.findByTenantIdAndCarrierId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CarrierInsurance::getValidTo).reversed()).map(i -> {
                    Map<String, Object> v = view(MasterType.INSURANCE, i);
                    v.put("daysLeft", ChronoUnit.DAYS.between(today, i.getValidTo()));
                    return v;
                }).toList());
        p.put("documents", documents.findByTenantIdAndCarrierId(t, c.getId()).stream().filter(Rules::live)
                .sorted(Comparator.comparing(CarrierComplianceDocument::getDocumentType)).map(d -> {
                    Map<String, Object> v = view(MasterType.COMPLIANCE_DOCUMENT, d);
                    v.put("daysLeft", d.getExpiresOn() == null ? null : ChronoUnit.DAYS.between(today, d.getExpiresOn()));
                    return v;
                }).toList());
        p.put("readinessToday", readiness(t, c, today));
        return p;
    }

    // ------------------------------------------------------------------ readiness

    /** Whether freight may be tendered to the carrier on a day: blockers (no) and warnings (yes, but). */
    public Map<String, Object> readiness(String tenant, String code, LocalDate on) {
        String t = tenants.read(tenant).tenantId();
        return readiness(t, carrier(t, code), on == null ? LocalDate.now(clock) : on);
    }

    private Map<String, Object> readiness(String t, Carrier c, LocalDate day) {
        List<String> blockers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (!c.isActive()) {
            blockers.add("CARRIER_NOT_ACTIVE: the carrier record is " + c.getLifecycleStatus());
        }
        if (c.getQualificationStatus() != Carrier.QualificationStatus.APPROVED) {
            blockers.add("CARRIER_NOT_QUALIFIED: qualification is " + c.getQualificationStatus());
        }
        qualification.missing(c, day).forEach(m -> blockers.add("QUALIFICATION_GAP: " + m));

        List<CarrierContract> inForce = contracts.findByTenantIdAndCarrierId(t, c.getId()).stream()
                .filter(k -> k.isActive() && Rules.covers(k.getValidFrom(), k.getValidTo(), day)).toList();
        if (inForce.isEmpty()) {
            blockers.add("NO_CONTRACT: no ACTIVE contract covers " + day);
        }
        List<Map<String, Object>> priced = new ArrayList<>();
        for (CarrierLane l : carrierLanes.findByTenantIdAndCarrierId(t, c.getId())) {
            if (!l.isActive() || !Rules.covers(l.getValidFrom(), l.getValidTo(), day)) {
                continue;
            }
            Optional<FreightRateCard> card = rateCard(t, l, day);
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("carrierLaneId", l.getId());
            v.put("serviceCode", code(services, l.getServiceId(), CarrierService::getServiceCode));
            v.put("laneCode", code(lanes, l.getLaneId(), TransportLane::getLaneCode));
            v.put("transitDays", l.getTransitDays());
            v.put("rateCode", card.map(FreightRateCard::getRateCode).orElse(null));
            priced.add(v);
        }
        if (priced.isEmpty()) {
            blockers.add("NO_LANE: no ACTIVE carrier lane is valid on " + day);
        } else if (priced.stream().allMatch(v -> v.get("rateCode") == null)) {
            blockers.add("NO_RATE: none of its lanes has an ACTIVE rate card (with an ACTIVE contract) on " + day);
        } else {
            priced.stream().filter(v -> v.get("rateCode") == null)
                    .forEach(v -> warnings.add("UNPRICED_LANE: " + v.get("serviceCode") + " " + v.get("laneCode") + " has no rate card on " + day));
        }
        if (integrations.findByTenantIdAndCarrierId(t, c.getId()).stream().noneMatch(GovernedEntity::isActive)) {
            warnings.add("NO_INTEGRATION: tenders go by phone or e-mail (no ACTIVE integration profile)");
        }
        if (contacts.findByTenantIdAndCarrierId(t, c.getId()).stream().noneMatch(x -> x.isActive() && "DISPATCH".equals(x.getContactRole()))) {
            warnings.add("NO_DISPATCH_CONTACT: nobody to call about a tender");
        }
        for (CarrierInsurance i : insurance.findByTenantIdAndCarrierId(t, c.getId())) {
            if (i.isActive() && Rules.covers(i.getValidFrom(), i.getValidTo(), day) && ChronoUnit.DAYS.between(day, i.getValidTo()) <= 30) {
                warnings.add("INSURANCE_EXPIRING: " + i.getCoverageType() + " policy " + i.getPolicyNumber() + " ends on " + i.getValidTo());
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("carrierCode", c.getCarrierCode());
        r.put("legalName", c.getLegalName());
        r.put("on", day);
        r.put("canTender", blockers.isEmpty());
        r.put("qualificationStatus", c.getQualificationStatus().name());
        r.put("blockers", blockers);
        r.put("warnings", warnings);
        r.put("lanes", priced);
        return r;
    }

    // ------------------------------------------------------------------ zones

    /** The zone a postal code lies in: the ACTIVE zone of the country with the longest matching ACTIVE prefix. */
    public Map<String, Object> resolveZone(String tenant, String country, String postalCode) {
        String t = tenants.read(tenant).tenantId();
        String cc = country == null ? "" : country.trim().toUpperCase(Locale.ROOT);
        String postal = Rules.postal(postalCode == null ? "" : postalCode);
        Optional<Match> m = zoneOf(t, cc, postal);
        if (m.isEmpty()) {
            throw new ApiException.NotFound("TransportZone", cc + ":" + postal);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("countryCode", cc);
        r.put("postalCode", postal);
        r.put("zoneCode", m.get().zone().getZoneCode());
        r.put("zoneName", m.get().zone().getName());
        r.put("matchedPrefix", m.get().prefix());
        return r;
    }

    private record Match(TransportZone zone, String prefix) {
    }

    private Optional<Match> zoneOf(String t, String country, String postal) {
        for (int n = postal.length(); n > 0; n--) {
            String prefix = postal.substring(0, n);
            for (TransportZoneMember m : members.findByTenantIdAndPostalPrefix(t, prefix)) {
                if (!m.isActive()) {
                    continue;
                }
                TransportZone z = zones.findById(m.getZoneId()).orElse(null);
                if (z != null && z.isActive() && z.getCountryCode().equals(country)) {
                    return Optional.of(new Match(z, prefix));
                }
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ shipping options

    /**
     * Rate shopping: every carrier lane from the origin's zone to the destination's zone valid on the ship date, priced
     * from its rate card (line haul by basis and tier, at least the minimum charge), the fuel surcharge for the given
     * index, and the accessorials asked for; delivery date by working days. Options a carrier cannot take (not qualified,
     * limits, hazmat, no rate ...) are listed with the reasons, after the eligible ones.
     */
    public Map<String, Object> shippingOptions(String tenant, Shipment s) {
        String t = tenants.read(tenant).tenantId();
        LocalDate day = s.shipDate() == null ? LocalDate.now(clock) : s.shipDate();
        TransportZone fromZone = endpoint(t, origin(t, s.from()), "from");
        TransportZone toZone = endpoint(t, s.to(), "to");
        Set<String> wanted = new LinkedHashSet<>();
        for (String a : s.accessorials() == null ? List.<String>of() : s.accessorials()) {
            if (a != null && !a.isBlank()) {
                wanted.add(a.trim().toUpperCase(Locale.ROOT));
            }
        }
        Map<String, AccessorialType> accessorials = new LinkedHashMap<>();
        for (String a : wanted) {
            accessorials.put(a, accessorialTypes.findByTenantIdAndCode(t, a).filter(GovernedEntity::isActive)
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_REFERENCE", "accessorials: no ACTIVE accessorial type " + a)));
        }
        String only = s.carrier() == null || s.carrier().isBlank() ? null : s.carrier().trim().toUpperCase(Locale.ROOT);

        List<Map<String, Object>> options = new ArrayList<>();
        List<String> laneCodes = new ArrayList<>();
        for (TransportLane lane : lanes.findByTenantIdAndOriginZoneIdAndDestinationZoneId(t, fromZone.getId(), toZone.getId())) {
            if (!lane.isActive()) {
                continue;
            }
            laneCodes.add(lane.getLaneCode());
            for (CarrierLane cl : carrierLanes.findByTenantIdAndLaneId(t, lane.getId())) {
                if (!cl.isActive() || !Rules.covers(cl.getValidFrom(), cl.getValidTo(), day)) {
                    continue;
                }
                Carrier c = carriers.findById(cl.getCarrierId()).orElseThrow();
                if (only != null && !c.getCarrierCode().equals(only)) {
                    continue;
                }
                options.add(option(t, s, day, lane, cl, c, accessorials));
            }
        }
        Comparator<Map<String, Object>> byCost = Comparator.comparing((Map<String, Object> o) -> !(Boolean) o.get("eligible"))
                .thenComparing(o -> (BigDecimal) o.getOrDefault("total", null), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(o -> (Integer) o.get("transitDays"))
                .thenComparing(o -> (Integer) o.get("priority"));
        options.sort(byCost);
        List<Map<String, Object>> eligible = options.stream().filter(o -> (Boolean) o.get("eligible")).toList();

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("from", fromZone.getZoneCode());
        r.put("to", toZone.getZoneCode());
        r.put("lanes", laneCodes);
        r.put("shipDate", day);
        r.put("weightKg", Rules.num(s.weightKg()));
        r.put("pallets", s.pallets());
        r.put("hazmat", s.hazmat());
        r.put("coldChain", s.coldChain());
        r.put("fuelIndex", Rules.num(s.fuelIndex()));
        r.put("accessorials", List.copyOf(wanted));
        r.put("best", eligible.isEmpty() ? null : summary(eligible.get(0)));
        r.put("fastest", eligible.stream().min(Comparator.comparing((Map<String, Object> o) -> (Integer) o.get("transitDays"))
                .thenComparing(o -> (BigDecimal) o.get("total"))).map(this::summary).orElse(null));
        List<String> notes = new ArrayList<>();
        if (laneCodes.isEmpty()) {
            notes.add("No ACTIVE lane runs from " + fromZone.getZoneCode() + " to " + toZone.getZoneCode());
        }
        if (s.fuelIndex() == null) {
            notes.add("fuelIndex not given: totals exclude the fuel surcharge");
        }
        if (eligible.stream().map(o -> o.get("currencyCode")).distinct().count() > 1) {
            notes.add("Options are in several currencies; amounts are not converted");
        }
        r.put("notes", notes);
        r.put("options", options);
        return r;
    }

    private Map<String, Object> summary(Map<String, Object> o) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("carrierCode", "serviceCode", "total", "currencyCode", "transitDays", "deliveryDate")) {
            m.put(k, o.get(k));
        }
        return m;
    }

    private Map<String, Object> option(String t, Shipment s, LocalDate day, TransportLane lane, CarrierLane cl, Carrier c,
                                       Map<String, AccessorialType> accessorials) {
        CarrierService svc = services.findById(cl.getServiceId()).orElseThrow();
        List<String> reasons = new ArrayList<>();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("carrierCode", c.getCarrierCode());
        o.put("carrierName", c.getLegalName());
        o.put("qualificationStatus", c.getQualificationStatus().name());
        o.put("serviceCode", svc.getServiceCode());
        o.put("mode", svc.getMode().name());
        o.put("laneCode", lane.getLaneCode());
        o.put("carrierLaneId", cl.getId());
        o.put("priority", cl.getPriority());
        o.put("transitDays", cl.getTransitDays());
        o.put("deliveryDate", Promise.addWorkingDays(day, cl.getTransitDays()));

        // who
        if (!c.isActive()) {
            reasons.add("CARRIER_NOT_ACTIVE");
        }
        if (c.getQualificationStatus() != Carrier.QualificationStatus.APPROVED) {
            reasons.add("CARRIER_NOT_QUALIFIED: " + c.getQualificationStatus());
        } else {
            qualification.missing(c, day).forEach(m -> reasons.add("QUALIFICATION_GAP: " + m));
        }
        if (!svc.isActive()) {
            reasons.add("SERVICE_NOT_ACTIVE");
        }
        // what
        Optional<CarrierServiceConstraint> limits = constraints.findByTenantIdAndServiceId(t, svc.getId()).filter(GovernedEntity::isActive);
        limits.ifPresent(x -> {
            if (x.getMaxWeightKg() != null && s.weightKg() != null && s.weightKg().compareTo(x.getMaxWeightKg()) > 0) {
                reasons.add("EXCEEDS_WEIGHT: at most " + Rules.plain(x.getMaxWeightKg()) + " kg");
            }
            if (x.getMaxLengthCm() != null && s.lengthCm() != null && s.lengthCm().compareTo(x.getMaxLengthCm()) > 0) {
                reasons.add("EXCEEDS_LENGTH: at most " + Rules.plain(x.getMaxLengthCm()) + " cm");
            }
            if (x.getMaxGirthCm() != null && s.girthCm() != null && s.girthCm().compareTo(x.getMaxGirthCm()) > 0) {
                reasons.add("EXCEEDS_GIRTH: length + girth at most " + Rules.plain(x.getMaxGirthCm()) + " cm");
            }
        });
        if (s.hazmat()) {
            if (limits.map(x -> !x.isHazmatAllowed()).orElse(true)) {
                reasons.add("HAZMAT_NOT_ALLOWED");
            } else if (!qualification.hasDocument(c, Rules.HAZMAT_PERMIT, day)) {
                reasons.add("HAZMAT_PERMIT_MISSING: no valid permit on " + day);
            }
        }
        if (s.coldChain() && limits.map(x -> !x.isColdChainAllowed()).orElse(true)) {
            reasons.add("COLD_CHAIN_NOT_OFFERED");
        }

        // price
        Optional<FreightRateCard> found = rateCard(t, cl, day);
        if (found.isEmpty()) {
            reasons.add("NO_RATE: no ACTIVE rate card under an ACTIVE contract on " + day);
        } else {
            FreightRateCard card = found.get();
            CarrierContract contract = contracts.findById(card.getContractId()).orElseThrow();
            o.put("contractNumber", contract.getContractNumber());
            o.put("rateCode", card.getRateCode());
            o.put("rateBasis", card.getRateBasis().name());
            o.put("currencyCode", card.getCurrencyCode());
            BigDecimal quantity = switch (card.getRateBasis()) {
                case WEIGHT, ZONE -> s.weightKg();
                case FLAT -> s.weightKg() == null ? BigDecimal.ZERO : s.weightKg();
                case DISTANCE -> lane.getDistanceKm();
                case PALLET -> s.pallets() == null ? null : BigDecimal.valueOf(s.pallets());
            };
            if (quantity == null) {
                reasons.add("MISSING_QUANTITY: a " + card.getRateBasis() + " rate needs "
                        + (card.getRateBasis() == RateBasis.PALLET ? "pallets" : card.getRateBasis() == RateBasis.DISTANCE ? "the lane's distance" : "weightKg"));
            } else {
                Optional<FreightRateTier> tier = rateTiers.findByTenantIdAndRateCardId(t, card.getId()).stream()
                        .filter(x -> x.isActive() && Rules.inBand(x.getLowerBound(), x.getUpperBound(), quantity)).findFirst();
                if (tier.isEmpty()) {
                    reasons.add("NO_TIER: rate card " + card.getRateCode() + " has no band for " + Rules.plain(quantity));
                } else {
                    price(t, s, o, reasons, card, contract, tier.get(), quantity, day, accessorials);
                }
            }
        }
        o.put("eligible", reasons.isEmpty());
        o.put("reasons", reasons);
        return o;
    }

    private void price(String t, Shipment s, Map<String, Object> o, List<String> reasons, FreightRateCard card, CarrierContract contract,
                       FreightRateTier tier, BigDecimal quantity, LocalDate day, Map<String, AccessorialType> accessorials) {
        BigDecimal raw = switch (card.getRateBasis()) {
            case FLAT, ZONE -> tier.getUnitRate();
            case WEIGHT, DISTANCE, PALLET -> tier.getUnitRate().multiply(quantity);
        };
        boolean minimum = raw.compareTo(tier.getMinimumCharge()) < 0;
        BigDecimal lineHaul = money(minimum ? tier.getMinimumCharge() : raw);
        o.put("tier", Rules.plain(tier.getLowerBound()) + "-" + (tier.getUpperBound() == null ? "open" : Rules.plain(tier.getUpperBound())));
        o.put("unitRate", Rules.num(tier.getUnitRate()));
        o.put("minimumApplied", minimum);
        o.put("lineHaul", lineHaul);

        BigDecimal fuel = BigDecimal.ZERO;
        Optional<FuelSurchargeSchedule> schedule = fuelSchedules.findByTenantIdAndContractId(t, contract.getId()).stream()
                .filter(f -> f.isActive() && Rules.covers(f.getValidFrom(), f.getValidTo(), day)).findFirst();
        if (schedule.isPresent() && s.fuelIndex() != null) {
            Optional<FuelSurchargeTier> ft = fuelTiers.findByTenantIdAndScheduleId(t, schedule.get().getId()).stream()
                    .filter(x -> x.isActive() && Rules.inBand(x.getIndexLower(), x.getIndexUpper(), s.fuelIndex())).findFirst();
            if (ft.isPresent()) {
                fuel = money(lineHaul.multiply(ft.get().getSurchargePercent()).divide(HUNDRED));
                o.put("fuelPercent", Rules.num(ft.get().getSurchargePercent()));
            } else {
                o.put("fuelPercent", null);
                o.put("fuelNote", "index " + Rules.plain(s.fuelIndex()) + " is outside every band of " + schedule.get().getIndexCode());
            }
            o.put("fuelIndexCode", schedule.get().getIndexCode());
        }
        o.put("fuel", fuel);

        List<Map<String, Object>> extras = new ArrayList<>();
        BigDecimal extraTotal = BigDecimal.ZERO;
        for (AccessorialType a : accessorials.values()) {
            Optional<CarrierAccessorialRate> rate = accessorialRates.findByTenantIdAndContractId(t, contract.getId()).stream()
                    .filter(x -> x.isActive() && x.getAccessorialId().equals(a.getId()) && Rules.covers(x.getValidFrom(), x.getValidTo(), day))
                    .findFirst();
            if (rate.isEmpty()) {
                reasons.add("ACCESSORIAL_NOT_OFFERED: " + a.getCode());
                continue;
            }
            CarrierAccessorialRate x = rate.get();
            int units = s.pallets() == null ? 1 : s.pallets();
            BigDecimal amount = money(switch (x.getRateBasis()) {
                case FLAT -> x.getRateValue();
                case PERCENT -> lineHaul.multiply(x.getRateValue()).divide(HUNDRED);
                case PER_UNIT -> x.getRateValue().multiply(BigDecimal.valueOf(units));
            });
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("code", a.getCode());
            e.put("rateBasis", x.getRateBasis().name());
            e.put("rateValue", Rules.num(x.getRateValue()));
            e.put("amount", amount);
            extras.add(e);
            extraTotal = extraTotal.add(amount);
        }
        o.put("accessorials", extras);
        o.put("total", money(lineHaul.add(fuel).add(extraTotal)));
    }

    /** The ACTIVE rate card of a carrier lane on a day whose contract is ACTIVE and in force. */
    private Optional<FreightRateCard> rateCard(String t, CarrierLane cl, LocalDate day) {
        return rateCards.findByTenantIdAndCarrierLaneId(t, cl.getId()).stream()
                .filter(r -> r.isActive() && Rules.covers(r.getValidFrom(), r.getValidTo(), day))
                .filter(r -> contracts.findById(r.getContractId()).map(k -> k.isActive() && Rules.covers(k.getValidFrom(), k.getValidTo(), day)).orElse(false))
                .findFirst();
    }

    /** "FACILITY:DC-CHI" -> where enterprise-service says that facility is, as COUNTRY:POSTALCODE; anything else unchanged. */
    private String origin(String t, String from) {
        String v = from == null ? "" : from.trim();
        return v.toUpperCase(Locale.ROOT).startsWith("FACILITY:") ? owners.facilityLocation(t, v.substring(9).trim().toUpperCase(Locale.ROOT), "from") : from;
    }

    /** "US:60601" -> the zone of that postal code. */
    private TransportZone endpoint(String t, String value, String field) {
        String v = value == null ? "" : value.trim();
        int colon = v.indexOf(':');
        if (colon != 2 || v.length() < 4) {
            throw new ApiException.BadRequest("INVALID_LOCATION", field + " must be COUNTRY:POSTALCODE, e.g. US:60601 or GB:M1 1AE");
        }
        String country = v.substring(0, 2).toUpperCase(Locale.ROOT);
        String postal = Rules.postal(v.substring(3));
        return zoneOf(t, country, postal).map(Match::zone)
                .orElseThrow(() -> new ApiException.BusinessRule("NO_ZONE", field + ": no ACTIVE transport zone covers " + country + " " + postal));
    }

    // ------------------------------------------------------------------ compliance

    /** ACTIVE policies and documents that end within the given days (or already ended while still ACTIVE), soonest first. */
    public List<Map<String, Object>> expiring(String tenant, int days) {
        String t = tenants.read(tenant).tenantId();
        LocalDate today = LocalDate.now(clock);
        LocalDate until = today.plusDays(Math.max(0, Math.min(days, 366)));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Carrier c : carriers.findByTenantIdOrderByCarrierCode(t)) {
            if (!Rules.live(c)) {
                continue;
            }
            for (CarrierInsurance i : insurance.findByTenantIdAndCarrierId(t, c.getId())) {
                if (i.isActive() && !i.getValidTo().isAfter(until)) {
                    out.add(due(c, "INSURANCE", i.getCoverageType(), i.getPolicyNumber(), i.getValidTo(), today,
                            Rules.REQUIRED_COVERAGE.contains(i.getCoverageType()), i.getId(), MasterType.INSURANCE));
                }
            }
            for (CarrierComplianceDocument d : documents.findByTenantIdAndCarrierId(t, c.getId())) {
                if (d.isActive() && d.getExpiresOn() != null && !d.getExpiresOn().isAfter(until)) {
                    out.add(due(c, "DOCUMENT", d.getDocumentType(), d.getDocumentNumber(), d.getExpiresOn(), today,
                            Rules.OPERATING_AUTHORITY.equals(d.getDocumentType()), d.getId(), MasterType.COMPLIANCE_DOCUMENT));
                }
            }
        }
        out.sort(Comparator.comparing(m -> (LocalDate) m.get("expiresOn")));
        return out;
    }

    private static Map<String, Object> due(Carrier c, String kind, String type, String number, LocalDate end, LocalDate today,
                                           boolean qualifying, Long id, MasterType masterType) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("carrierCode", c.getCarrierCode());
        m.put("carrierName", c.getLegalName());
        m.put("kind", kind);
        m.put("type", type);
        m.put("number", number);
        m.put("expiresOn", end);
        m.put("daysLeft", ChronoUnit.DAYS.between(today, end));
        m.put("expired", end.isBefore(today));
        m.put("affectsQualification", qualifying);
        m.put("path", masterType.path());
        m.put("id", id);
        return m;
    }

    /** Every live carrier with its qualification and, when it is not APPROVED or has gaps today, why. */
    public List<Map<String, Object>> qualificationOverview(String tenant) {
        String t = tenants.read(tenant).tenantId();
        LocalDate today = LocalDate.now(clock);
        return carriers.findByTenantIdOrderByCarrierCode(t).stream().filter(Rules::live).sorted(Comparator.comparing(Carrier::getCarrierCode)).map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("carrierCode", c.getCarrierCode());
            m.put("legalName", c.getLegalName());
            m.put("carrierType", c.getCarrierType().name());
            m.put("status", c.getLifecycleStatus().name());
            m.put("qualificationStatus", c.getQualificationStatus().name());
            List<String> gaps = c.isActive() ? qualification.missing(c, today) : List.of("the carrier record is " + c.getLifecycleStatus());
            m.put("gaps", gaps);
            m.put("tenderable", c.isActive() && c.getQualificationStatus() == Carrier.QualificationStatus.APPROVED && gaps.isEmpty());
            return m;
        }).toList();
    }

    // ------------------------------------------------------------------ helpers

    private Carrier carrier(String t, String code) {
        return carriers.findByTenantIdAndCarrierCode(t, code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.NotFound("Carrier", code));
    }

    private static <E> String code(org.springframework.data.repository.CrudRepository<E, Long> repo, Long id, java.util.function.Function<E, String> f) {
        return repo.findById(id).map(f).orElse("#" + id);
    }

    private static BigDecimal money(BigDecimal d) {
        return d.setScale(2, RoundingMode.HALF_UP);
    }

    private Map<String, Object> view(MasterType type, GovernedEntity e) {
        TypeHandler<GovernedEntity, Object> h = handlers.get(type);
        return new LinkedHashMap<>(h.view(e));
    }

    private <E extends GovernedEntity> List<Map<String, Object>> live(List<E> list, MasterType type) {
        return list.stream().filter(Rules::live).map(e -> view(type, e)).toList();
    }
}
