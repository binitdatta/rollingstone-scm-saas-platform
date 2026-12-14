package com.rollingstone.scm.platform.tenant;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.rollingstone.scm.platform.provisioning.ProvisioningJob.Operation;

/**
 * Which lifecycle command is allowed in which tenant status, and which steps each command runs.
 * Kept in one place so the API, the UI buttons and the worker can never disagree.
 */
public final class LifecycleRules {

    private LifecycleRules() {
    }

    public static Set<Tenant.Status> requiredStatus(Operation operation) {
        return switch (operation) {
            case PROVISION -> EnumSet.of(Tenant.Status.PENDING, Tenant.Status.FAILED);
            case SUSPEND -> EnumSet.of(Tenant.Status.ACTIVE);
            case RESUME -> EnumSet.of(Tenant.Status.SUSPENDED);
            case DECOMMISSION -> EnumSet.of(Tenant.Status.ACTIVE, Tenant.Status.SUSPENDED, Tenant.Status.FAILED);
        };
    }

    public static List<Operation> allowedOperations(Tenant.Status status) {
        return EnumSet.allOf(Operation.class).stream().filter(op -> requiredStatus(op).contains(status)).toList();
    }

    /** Ordered, idempotent steps executed by the provisioning worker. */
    public static List<String> steps(Operation operation) {
        return switch (operation) {
            case PROVISION -> List.of("VALIDATE_TENANT", "APPLY_PLAN_ENTITLEMENTS", "SEED_DEFAULT_CONFIGURATION",
                    "REGISTER_DATA_PLACEMENTS", "ACTIVATE_TENANT");
            case SUSPEND -> List.of("SUSPEND_TENANT");
            case RESUME -> List.of("VALIDATE_SUBSCRIPTION", "RESUME_TENANT");
            case DECOMMISSION -> List.of("DISABLE_ENTITLEMENTS", "RETIRE_DATA_PLACEMENTS", "DECOMMISSION_TENANT");
        };
    }
}
