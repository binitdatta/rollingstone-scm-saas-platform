package com.rollingstone.scm.purchaseorder.common.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What a tenant user may do with purchase orders, by realm role. Every one also needs a {@code tenant_id} claim:
 * orders belong to a tenant, and platform users (no tenant) only read them. tenant-admin may do everything, so a
 * tenant with two admins can still run every four-eyes flow.
 *
 * <table>
 *   <caption>Permission -> roles</caption>
 *   <tr><td>SETUP_EDIT</td><td>purchase order types: create, edit, deactivate</td><td>procurement-manager, mdm-data-steward</td></tr>
 *   <tr><td>SETUP_APPROVE</td><td>approve / reject / reactivate them (not your own edit)</td><td>procurement-manager, mdm-approver</td></tr>
 *   <tr><td>BUY</td><td>create, edit, submit, issue, change and cancel orders; record supplier acknowledgments; ask
 *       for line cancellations; resolve receipt discrepancies; close orders</td><td>procurement-buyer, procurement-manager</td></tr>
 *   <tr><td>APPROVE</td><td>first approval of a submitted order (not the buyer, not the submitter)</td><td>procurement-buyer, procurement-manager</td></tr>
 *   <tr><td>APPROVE_HIGH_VALUE</td><td>second approval above the order type's threshold (not the first approver)</td><td>procurement-manager</td></tr>
 *   <tr><td>APPROVE_CANCELLATION</td><td>approve / reject a line cancellation (not the requester)</td><td>procurement-manager</td></tr>
 *   <tr><td>HOLD</td><td>place and release holds</td><td>procurement-manager, finance-analyst, quality-inspector</td></tr>
 *   <tr><td>RECEIVE</td><td>report receipts, reversals and returns against order lines (until inbound-service does)</td>
 *       <td>warehouse-associate, -supervisor, -manager, inventory-controller</td></tr>
 * </table>
 */
public enum Permission {
    SETUP_EDIT(Roles.PROCUREMENT_MANAGER, Roles.MDM_DATA_STEWARD),
    SETUP_APPROVE(Roles.PROCUREMENT_MANAGER, Roles.MDM_APPROVER),
    BUY(Roles.PROCUREMENT_BUYER, Roles.PROCUREMENT_MANAGER),
    APPROVE(Roles.PROCUREMENT_BUYER, Roles.PROCUREMENT_MANAGER),
    APPROVE_HIGH_VALUE(Roles.PROCUREMENT_MANAGER),
    APPROVE_CANCELLATION(Roles.PROCUREMENT_MANAGER),
    HOLD(Roles.PROCUREMENT_MANAGER, Roles.FINANCE_ANALYST, Roles.QUALITY_INSPECTOR),
    RECEIVE(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER);

    private final List<String> roles;

    Permission(String... roles) {
        this.roles = Arrays.asList(roles);
    }

    /** True for tenant-admin and for the roles listed; the tenant itself is checked by TenantContext. */
    public boolean allows(Actor a) {
        return a.hasRole(Roles.TENANT_ADMIN) || roles.stream().anyMatch(a::hasRole);
    }

    /** "procurement-manager or tenant-admin" for error messages. */
    public String roleNames() {
        List<String> names = new java.util.ArrayList<>(roles.stream().map(r -> r.toLowerCase(Locale.ROOT).replace('_', '-')).toList());
        names.add("tenant-admin");
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }
}
