package com.rollingstone.scm.warehouseoutbound.functions;

import java.util.ArrayList;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.warehouseoutbound.catalog.HandlerRegistry;
import com.rollingstone.scm.warehouseoutbound.catalog.MasterType;
import com.rollingstone.scm.warehouseoutbound.catalog.TypeHandler;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

/**
 * Bulk check for other services before they store references: "is purchase order type STANDARD usable for this tenant?".
 * A reference is valid only when the record exists and is ACTIVE. One call instead of one GET per code.
 */
@Service
public class ValidationService {

    public record Item(@NotBlank @Size(max = 64) String type, @NotBlank @Size(max = 64) String code) {
    }

    public record Request(@NotEmpty @Size(max = 500) List<@Valid Item> references) {
    }

    public record Verdict(String type, String code, boolean valid, String status, String reason, String name) {
    }

    public record Response(String tenantId, boolean allValid, int invalidCount, List<Verdict> results) {
    }

    private final TenantContext tenants;
    private final HandlerRegistry handlers;

    public ValidationService(TenantContext tenants, HandlerRegistry handlers) {
        this.tenants = tenants;
        this.handlers = handlers;
    }

    /** Coded types only: PICK_STRATEGY (other services store codes, never ids). */
    @Transactional(readOnly = true)
    public Response validate(String tenant, Request request) {
        TenantContext.Scope scope = tenants.read(tenant);
        List<Verdict> results = new ArrayList<>();
        for (Item item : request.references()) {
            MasterType type = handlers.byName(item.type());
            if (type == null) {
                results.add(new Verdict(item.type(), item.code(), false, null, "UNKNOWN_TYPE", null));
                continue;
            }
            if (!type.coded()) {
                results.add(new Verdict(type.name(), item.code(), false, null, "TYPE_HAS_NO_CODE", null));
                continue;
            }
            TypeHandler<GovernedEntity, Object> h = handlers.get(type);
            GovernedEntity e = h.find(scope.tenantId(), item.code()).orElse(null);
            if (e == null) {
                results.add(new Verdict(type.name(), item.code(), false, null, "NOT_FOUND", null));
            } else {
                String name = h.summary(e);
                results.add(e.isActive()
                        ? new Verdict(type.name(), h.key(e), true, e.getLifecycleStatus().name(), null, name)
                        : new Verdict(type.name(), h.key(e), false, e.getLifecycleStatus().name(), "NOT_ACTIVE", name));
            }
        }
        long invalid = results.stream().filter(v -> !v.valid()).count();
        return new Response(scope.tenantId(), invalid == 0, (int) invalid, results);
    }
}
