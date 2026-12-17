package com.rollingstone.scm.carrier.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The carrier data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (CarrierApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum MasterType {
    CARRIER("carriers", "Carrier", "Carriers", "Carriers", "bi-truck", true),
    CARRIER_SITE("carrier-sites", "CarrierSite", "Sites and terminals", "Carriers", "bi-building", false),
    CARRIER_CONTACT("carrier-contacts", "CarrierContact", "Contacts", "Carriers", "bi-person-lines-fill", false),
    EQUIPMENT_TYPE("equipment-types", "EquipmentType", "Equipment types", "Carriers", "bi-box-seam", true),
    CARRIER_EQUIPMENT("carrier-equipment", "CarrierEquipment", "Fleet", "Carriers", "bi-truck-flatbed", false),
    INTEGRATION_PROFILE("carrier-integration-profiles", "CarrierIntegrationProfile", "Integrations (API / EDI)", "Carriers", "bi-plug", false),
    CARRIER_SERVICE("carrier-services", "CarrierService", "Services", "Services & network", "bi-speedometer2", false),
    SERVICE_CONSTRAINT("carrier-service-constraints", "CarrierServiceConstraint", "Service limits", "Services & network", "bi-rulers", false),
    TRANSPORT_ZONE("transport-zones", "TransportZone", "Transport zones", "Services & network", "bi-map", true),
    ZONE_MEMBER("transport-zone-members", "TransportZoneMember", "Zone postal prefixes", "Services & network", "bi-mailbox", false),
    TRANSPORT_LANE("transport-lanes", "TransportLane", "Transport lanes", "Services & network", "bi-signpost-2", true),
    CARRIER_LANE("carrier-lanes", "CarrierLane", "Carrier lanes", "Services & network", "bi-sign-turn-right", false),
    CAPACITY_COMMITMENT("carrier-capacity-commitments", "CarrierCapacityCommitment", "Capacity commitments", "Services & network", "bi-calendar-check", false),
    CARRIER_CONTRACT("carrier-contracts", "CarrierContract", "Contracts", "Contracts & rates", "bi-file-earmark-text", false),
    RATE_CARD("freight-rate-cards", "FreightRateCard", "Rate cards", "Contracts & rates", "bi-currency-dollar", false),
    RATE_TIER("freight-rate-tiers", "FreightRateTier", "Rate tiers", "Contracts & rates", "bi-bar-chart-steps", false),
    ACCESSORIAL_TYPE("accessorial-types", "AccessorialType", "Accessorial types", "Contracts & rates", "bi-plus-square", true),
    ACCESSORIAL_RATE("carrier-accessorial-rates", "CarrierAccessorialRate", "Accessorial rates", "Contracts & rates", "bi-tags", false),
    FUEL_SCHEDULE("fuel-surcharge-schedules", "FuelSurchargeSchedule", "Fuel surcharge schedules", "Contracts & rates", "bi-fuel-pump", false),
    FUEL_TIER("fuel-surcharge-tiers", "FuelSurchargeTier", "Fuel surcharge tiers", "Contracts & rates", "bi-graph-up", false),
    INSURANCE("carrier-insurance", "CarrierInsurance", "Insurance", "Compliance", "bi-shield-check", false),
    COMPLIANCE_DOCUMENT("carrier-compliance-documents", "CarrierComplianceDocument", "Compliance documents", "Compliance", "bi-file-earmark-lock", false);

    private final String path;
    private final String aggregate;
    private final String label;
    private final String group;
    private final String icon;
    private final boolean coded;

    MasterType(String path, String aggregate, String label, String group, String icon, boolean coded) {
        this.path = path;
        this.aggregate = aggregate;
        this.label = label;
        this.group = group;
        this.icon = icon;
        this.coded = coded;
    }

    public String path() { return path; }
    public String aggregate() { return aggregate; }
    public String label() { return label; }
    public String group() { return group; }
    public String icon() { return icon; }
    public boolean coded() { return coded; }

    /**
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the standard
     * equipment types and accessorial services. A tenant's carriers, lanes, contracts and rates never live in the template.
     */
    public boolean templated() {
        return this == EQUIPMENT_TYPE || this == ACCESSORIAL_TYPE;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
