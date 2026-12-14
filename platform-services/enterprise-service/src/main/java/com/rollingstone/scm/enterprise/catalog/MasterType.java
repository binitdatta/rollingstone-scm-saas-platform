package com.rollingstone.scm.enterprise.catalog;

import java.util.Arrays;
import java.util.Optional;

/**
 * The enterprise data types this service owns. {@code path} is the REST collection (/api/v1/{path}), {@code aggregate}
 * the event aggregate type (FacilityApproved, ...). Coded types are addressed by code, the others by numeric id.
 */
public enum MasterType {

    ENTERPRISE("enterprises", "Enterprise", "Enterprises", "Corporate structure", "bi-building", true),
    LEGAL_ENTITY("legal-entities", "LegalEntity", "Legal entities", "Corporate structure", "bi-bank", true),
    ORGANIZATION_TYPE("organization-types", "OrganizationType", "Organization types", "Corporate structure", "bi-tags", true),
    ORGANIZATION("organizations", "Organization", "Organizations", "Corporate structure", "bi-diagram-3", true),
    BUSINESS_UNIT("business-units", "BusinessUnit", "Business units", "Corporate structure", "bi-briefcase", true),
    COST_CENTER("cost-centers", "CostCenter", "Cost centers", "Corporate structure", "bi-cash-coin", true),
    GEOGRAPHIC_REGION("geographic-regions", "GeographicRegion", "Geographic regions", "Facilities", "bi-globe-americas", true),
    FACILITY_TYPE("facility-types", "FacilityType", "Facility types", "Facilities", "bi-tag", true),
    CAPABILITY("capabilities", "Capability", "Capabilities", "Facilities", "bi-stars", true),
    FACILITY("facilities", "Facility", "Facilities", "Facilities", "bi-buildings", true),
    FACILITY_ADDRESS("facility-addresses", "FacilityAddress", "Facility addresses", "Facility details", "bi-geo-alt", false),
    FACILITY_CONTACT("facility-contacts", "FacilityContact", "Facility contacts", "Facility details", "bi-person-lines-fill", false),
    FACILITY_OPERATING_HOURS("facility-operating-hours", "FacilityOperatingHours", "Operating hours", "Facility details", "bi-clock", false),
    FACILITY_CAPABILITY("facility-capabilities", "FacilityCapability", "Facility capabilities", "Facility details", "bi-check2-circle", false),
    FACILITY_RELATIONSHIP("facility-relationships", "FacilityRelationship", "Facility relationships", "Network", "bi-arrow-left-right", false),
    DISTRIBUTION_NETWORK("distribution-networks", "DistributionNetwork", "Distribution networks", "Network", "bi-share", true),
    NETWORK_FACILITY("network-facilities", "NetworkFacility", "Network members", "Network", "bi-node-plus", false),
    ORGANIZATION_FACILITY("organization-facilities", "OrganizationFacility", "Organization responsibilities", "Network", "bi-person-workspace", false);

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
     * Types the platform template holds (pseudo-tenant PLATFORM) and copies into every new tenant: the vocabularies.
     * A tenant's own structure (enterprise, facilities ...) never lives in the template.
     */
    public boolean templated() {
        return this == ORGANIZATION_TYPE || this == FACILITY_TYPE || this == CAPABILITY;
    }

    public static Optional<MasterType> byPath(String path) {
        return Arrays.stream(values()).filter(t -> t.path.equals(path)).findFirst();
    }
}
