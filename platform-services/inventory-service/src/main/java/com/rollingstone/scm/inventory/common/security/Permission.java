package com.rollingstone.scm.inventory.common.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What a tenant user may do with stock, by realm role. Every one also needs a {@code tenant_id} claim: stock belongs
 * to a tenant, and platform users (no tenant) only read it. tenant-admin may do everything, so a tenant with two
 * admins can still run every four-eyes flow.
 *
 * <table>
 *   <caption>Permission -> roles</caption>
 *   <tr><td>SETUP_EDIT</td><td>owners and stock statuses: create, edit, deactivate</td><td>inventory-controller, mdm-data-steward</td></tr>
 *   <tr><td>SETUP_APPROVE</td><td>approve / reject / reactivate them (not your own edit)</td><td>warehouse-manager, inventory-controller, mdm-approver</td></tr>
 *   <tr><td>HANDLE_STOCK</td><td>receive, move, issue, lots, handling units, count results</td><td>warehouse-associate, -supervisor, -manager, inventory-controller</td></tr>
 *   <tr><td>ALLOCATE</td><td>reserve stock for demand and release it</td><td>order-manager, warehouse-supervisor, -manager, inventory-controller</td></tr>
 *   <tr><td>HOLD</td><td>place and release holds, change stock status</td><td>quality-inspector, warehouse-supervisor, -manager, inventory-controller</td></tr>
 *   <tr><td>SUPERVISE</td><td>request adjustments, plan counts, resolve variances</td><td>warehouse-supervisor, -manager, inventory-controller</td></tr>
 *   <tr><td>APPROVE_ADJUSTMENT</td><td>approve / reject an adjustment (not your own request)</td><td>warehouse-manager, inventory-controller</td></tr>
 *   <tr><td>RECALL</td><td>open, lift and close recalls</td><td>quality-inspector, inventory-controller</td></tr>
 *   <tr><td>CONTROL</td><td>reverse transactions, snapshots, reconciliation</td><td>inventory-controller</td></tr>
 * </table>
 */
public enum Permission {
    SETUP_EDIT(Roles.INVENTORY_CONTROLLER, Roles.MDM_DATA_STEWARD),
    SETUP_APPROVE(Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER, Roles.MDM_APPROVER),
    HANDLE_STOCK(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER),
    ALLOCATE(Roles.ORDER_MANAGER, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER),
    HOLD(Roles.QUALITY_INSPECTOR, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER),
    SUPERVISE(Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER),
    APPROVE_ADJUSTMENT(Roles.WAREHOUSE_MANAGER, Roles.INVENTORY_CONTROLLER),
    RECALL(Roles.QUALITY_INSPECTOR, Roles.INVENTORY_CONTROLLER),
    CONTROL(Roles.INVENTORY_CONTROLLER);

    private final List<String> roles;

    Permission(String... roles) {
        this.roles = Arrays.asList(roles);
    }

    /** True for tenant-admin and for the roles listed; the tenant itself is checked by TenantContext. */
    public boolean allows(Actor a) {
        return a.hasRole(Roles.TENANT_ADMIN) || roles.stream().anyMatch(a::hasRole);
    }

    /** "inventory-controller or tenant-admin" for error messages. */
    public String roleNames() {
        List<String> names = new java.util.ArrayList<>(roles.stream().map(r -> r.toLowerCase(Locale.ROOT).replace('_', '-')).toList());
        names.add("tenant-admin");
        return String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast();
    }
}
