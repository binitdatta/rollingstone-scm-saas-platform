package com.rollingstone.scm.warehouseoutbound.common.security;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What a tenant user may do with outbound orders and pick work, by realm role. Every one also needs a {@code tenant_id}
 * claim: warehouse work belongs to a tenant, and platform users (no tenant) only read it. tenant-admin may do
 * everything, so a tenant with two admins can still run every four-eyes flow.
 *
 * <table>
 *   <caption>Permission -> roles</caption>
 *   <tr><td>SETUP_EDIT</td><td>pick strategies: create, edit, deactivate</td><td>warehouse-manager, mdm-data-steward</td></tr>
 *   <tr><td>SETUP_APPROVE</td><td>approve / reject / reactivate them (not your own edit)</td><td>warehouse-manager, mdm-approver</td></tr>
 *   <tr><td>RELEASE</td><td>release outbound orders to picking, put on hold and release holds, cancel lines not yet
 *       released</td><td>warehouse-supervisor, warehouse-manager</td></tr>
 *   <tr><td>PICK</td><td>claim pick work, confirm picks into containers, report short picks, hand containers off</td>
 *       <td>warehouse-associate, -supervisor, -manager</td></tr>
 *   <tr><td>SHIP</td><td>confirm the shipment of a staged outbound order (stand-in until shipping-service)</td>
 *       <td>warehouse-associate, -supervisor, -manager</td></tr>
 *   <tr><td>SUPERVISE</td><td>give pick work to another picker, resend FAILED inventory commands, resolve exceptions</td>
 *       <td>warehouse-supervisor, warehouse-manager</td></tr>
 * </table>
 */
public enum Permission {
    SETUP_EDIT(Roles.WAREHOUSE_MANAGER, Roles.MDM_DATA_STEWARD),
    SETUP_APPROVE(Roles.WAREHOUSE_MANAGER, Roles.MDM_APPROVER),
    RELEASE(Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    PICK(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    SHIP(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    SUPERVISE(Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER);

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
