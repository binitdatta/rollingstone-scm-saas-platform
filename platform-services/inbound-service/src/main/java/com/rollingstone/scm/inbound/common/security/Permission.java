package com.rollingstone.scm.inbound.common.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What a tenant user may do at receiving, by realm role. Every one also needs a {@code tenant_id} claim: ASNs,
 * inbound orders and receipts belong to a tenant, and platform users (no tenant) only read them. tenant-admin may do
 * everything, so a tenant with two admins can still run every four-eyes flow.
 *
 * <table>
 *   <caption>Permission -> roles</caption>
 *   <tr><td>SETUP_EDIT</td><td>inbound order types: create, edit, deactivate</td><td>warehouse-manager, mdm-data-steward</td></tr>
 *   <tr><td>SETUP_APPROVE</td><td>approve / reject / reactivate them (not your own edit)</td><td>warehouse-manager, mdm-approver</td></tr>
 *   <tr><td>ASN</td><td>key, change and cancel ASNs (suppliers send them; buyers and the dock may key them)</td>
 *       <td>procurement-buyer, procurement-manager, warehouse-supervisor, warehouse-manager</td></tr>
 *   <tr><td>RECEIVE</td><td>check ASNs in, create inbound orders, open receipts, count lines, confirm receipts</td>
 *       <td>warehouse-associate, -supervisor, -manager, inventory-controller</td></tr>
 *   <tr><td>PUTAWAY</td><td>confirm putaway tasks</td><td>warehouse-associate, -supervisor, -manager</td></tr>
 *   <tr><td>SUPERVISE</td><td>close and cancel inbound orders, close ASNs short, resend failed commands, resolve
 *       discrepancies</td><td>warehouse-supervisor, -manager, inventory-controller</td></tr>
 * </table>
 */
public enum Permission {
    SETUP_EDIT(Roles.WAREHOUSE_MANAGER, Roles.MDM_DATA_STEWARD),
    SETUP_APPROVE(Roles.WAREHOUSE_MANAGER, Roles.MDM_APPROVER),
    ASN(Roles.PROCUREMENT_BUYER, Roles.PROCUREMENT_MANAGER, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    RECEIVE(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER),
    PUTAWAY(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    SUPERVISE(Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER);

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
