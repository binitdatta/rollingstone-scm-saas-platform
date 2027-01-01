package com.rollingstone.scm.shipping.common.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What a tenant user may do with shipments and manifests, by realm role. Every one also needs a {@code tenant_id} claim:
 * shipping work belongs to a tenant, and platform users (no tenant) only read it. tenant-admin may do everything.
 *
 * <table>
 *   <caption>Permission -> roles</caption>
 *   <tr><td>SHIP</td><td>choose the carrier service, weigh packages, book (carrier simulator: booking + labels), put a
 *       booked shipment on the carrier's manifest</td><td>warehouse-associate, -supervisor, -manager</td></tr>
 *   <tr><td>SUPERVISE</td><td>void a booking (labels voided), close a manifest (every shipment on it ships), resolve
 *       shipping exceptions</td><td>warehouse-supervisor, warehouse-manager</td></tr>
 *   <tr><td>PLAN_TRANSPORT</td><td>plan truck loads, offer them to carriers, record the answer, cancel</td><td>transport-planner,
 *       warehouse-manager</td></tr>
 *   <tr><td>FOLLOW_TRANSPORT</td><td>record progress, delays and deliveries, settle delivery problems</td><td>transport-planner,
 *       warehouse-supervisor, -manager</td></tr>
 *   <tr><td>ENTER_FREIGHT_INVOICE</td><td>enter a carrier's invoice</td><td>transport-planner, warehouse-manager, finance-analyst</td></tr>
 *   <tr><td>DECIDE_FREIGHT_INVOICE</td><td>approve or dispute it; never who made the deal or entered it</td><td>finance-analyst</td></tr>
 * </table>
 */
public enum Permission {
    SHIP(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    SUPERVISE(Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    PLAN_TRANSPORT(Roles.TRANSPORT_PLANNER, Roles.WAREHOUSE_MANAGER),
    FOLLOW_TRANSPORT(Roles.TRANSPORT_PLANNER, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    ENTER_FREIGHT_INVOICE(Roles.TRANSPORT_PLANNER, Roles.WAREHOUSE_MANAGER, Roles.FINANCE_ANALYST),
    DECIDE_FREIGHT_INVOICE(Roles.FINANCE_ANALYST);

    private final List<String> roles;

    Permission(String... roles) {
        this.roles = Arrays.asList(roles);
    }

    /** True for tenant-admin and for the roles listed; the tenant itself is checked by TenantContext. */
    public boolean allows(Actor a) {
        return a.hasRole(Roles.TENANT_ADMIN) || roles.stream().anyMatch(a::hasRole);
    }

    /** "warehouse-manager or tenant-admin" for error messages. */
    public String roleNames() {
        List<String> names = new java.util.ArrayList<>(roles.stream().map(r -> r.toLowerCase(Locale.ROOT).replace('_', '-')).toList());
        names.add("tenant-admin");
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }
}
