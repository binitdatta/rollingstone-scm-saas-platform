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
 *   <tr><td>RETURN_REQUEST</td><td>ask for a return, track it, cancel it</td><td>customer-service-agent, order-manager</td></tr>
 *   <tr><td>RETURN_APPROVE</td><td>decide about a return outside the policy (not your own), close it short</td><td>order-manager</td></tr>
 *   <tr><td>RETURN_RECEIVE</td><td>receive returned goods</td><td>warehouse-associate, -supervisor, -manager</td></tr>
 *   <tr><td>RETURN_GRADE</td><td>grade them and decide what happens (scrap: not what you received)</td>
 *       <td>warehouse-supervisor, warehouse-manager, quality-inspector</td></tr>
 *   <tr><td>RETURN_RESEND</td><td>send what inventory refused again</td><td>order-manager, warehouse-supervisor, -manager</td></tr>
 *   <tr><td>REFUND_APPROVE</td><td>pay or reject a refund (not of a return you asked for)</td><td>order-manager, finance-analyst</td></tr>
 * </table>
 */
public enum Permission {
    SETUP_EDIT(Roles.ORDER_MANAGER, Roles.MDM_DATA_STEWARD),
    SETUP_APPROVE(Roles.ORDER_MANAGER, Roles.MDM_APPROVER),
    TAKE_ORDER(Roles.CUSTOMER_SERVICE_AGENT, Roles.ORDER_MANAGER),
    MANAGE(Roles.ORDER_MANAGER),
    HOLD(Roles.ORDER_MANAGER, Roles.FINANCE_ANALYST),
    RETURN_REQUEST(Roles.CUSTOMER_SERVICE_AGENT, Roles.ORDER_MANAGER),
    RETURN_APPROVE(Roles.ORDER_MANAGER),
    RETURN_RECEIVE(Roles.WAREHOUSE_ASSOCIATE, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    RETURN_GRADE(Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER, Roles.QUALITY_INSPECTOR),
    RETURN_RESEND(Roles.ORDER_MANAGER, Roles.WAREHOUSE_SUPERVISOR, Roles.WAREHOUSE_MANAGER),
    REFUND_APPROVE(Roles.ORDER_MANAGER, Roles.FINANCE_ANALYST);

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
