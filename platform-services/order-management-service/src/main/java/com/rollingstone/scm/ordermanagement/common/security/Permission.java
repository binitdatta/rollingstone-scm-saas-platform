package com.rollingstone.scm.ordermanagement.common.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What a tenant user may do with customer orders, by realm role. Every one also needs a {@code tenant_id} claim:
 * orders belong to a tenant, and platform users (no tenant) only read them. tenant-admin may do everything, so a
 * tenant with two admins can still run every four-eyes flow.
 *
 * <table>
 *   <caption>Permission -> roles</caption>
 *   <tr><td>SETUP_EDIT</td><td>sales channels: create, edit, deactivate</td><td>order-manager, mdm-data-steward</td></tr>
 *   <tr><td>SETUP_APPROVE</td><td>approve / reject / reactivate them (not your own edit)</td><td>order-manager, mdm-approver</td></tr>
 *   <tr><td>TAKE_ORDER</td><td>create and edit draft orders, place them, cancel a draft</td>
 *       <td>customer-service-agent, order-manager</td></tr>
 *   <tr><td>MANAGE</td><td>cancel placed lines, release fulfillment, reserve backorders again, resend failed commands,
 *       close orders</td><td>order-manager</td></tr>
 *   <tr><td>HOLD</td><td>put orders on hold and release holds</td><td>order-manager, finance-analyst</td></tr>
 *   <tr><td>SHIP</td><td>confirm a shipment of a released fulfillment order (stand-in until warehouse-outbound)</td>
 *       <td>warehouse-associate, -supervisor, -manager</td></tr>
 * </table>
 */
public enum Permission {
    SETUP_EDIT(Roles.ORDER_MANAGER, Roles.MDM_DATA_STEWARD),
    SETUP_APPROVE(Roles.ORDER_MANAGER, Roles.MDM_APPROVER),
    TAKE_ORDER(Roles.CUSTOMER_SERVICE_AGENT, Roles.ORDER_MANAGER),
    MANAGE(Roles.ORDER_MANAGER),
    HOLD(Roles.ORDER_MANAGER, Roles.FINANCE_ANALYST),
    SHIP(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER);

    private final List<String> roles;

    Permission(String... roles) {
        this.roles = Arrays.asList(roles);
    }

    /** True for tenant-admin and for the roles listed; the tenant itself is checked by TenantContext. */
    public boolean allows(Actor a) {
        return a.hasRole(Roles.TENANT_ADMIN) || roles.stream().anyMatch(a::hasRole);
    }

    /** "order-manager or tenant-admin" for error messages. */
    public String roleNames() {
        List<String> names = new java.util.ArrayList<>(roles.stream().map(r -> r.toLowerCase(Locale.ROOT).replace('_', '-')).toList());
        names.add("tenant-admin");
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }
}
