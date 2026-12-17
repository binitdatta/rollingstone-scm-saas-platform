package com.rollingstone.scm.carrier.functions;

import java.util.ArrayList;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.carrier.catalog.HandlerRegistry;
import com.rollingstone.scm.carrier.catalog.MasterType;
import com.rollingstone.scm.carrier.catalog.TypeHandler;
import com.rollingstone.scm.carrier.model.Carrier;
import com.rollingstone.scm.carrier.model.CarrierService;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.tenant.TenantContext;

/**
 * Bulk check for other services before they store references: "are carrier GLF and its service GLF/LTL-STD usable for this tenant?".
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
    private final Carrier.Repository carriers;
    private final CarrierService.Repository services;

    public ValidationService(TenantContext tenants, HandlerRegistry handlers, Carrier.Repository carriers, CarrierService.Repository services) {
        this.tenants = tenants;
        this.handlers = handlers;
        this.carriers = carriers;
        this.services = services;
    }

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
            boolean service = type == MasterType.CARRIER_SERVICE;   // known elsewhere as CARRIER/SERVICE, e.g. GLF/LTL-STD
            if (!type.coded() && !service) {
                results.add(new Verdict(type.name(), item.code(), false, null, "TYPE_HAS_NO_CODE", null));
                continue;
            }
            TypeHandler<GovernedEntity, Object> h = handlers.get(type);
            GovernedEntity e = service ? service(scope.tenantId(), item.code()) : h.find(scope.tenantId(), item.code()).orElse(null);
            if (e == null) {
                results.add(new Verdict(type.name(), item.code(), false, null, "NOT_FOUND", null));
            } else {
                String name = h.summary(e);
                results.add(e.isActive()
                        ? new Verdict(type.name(), service ? item.code().trim().toUpperCase(java.util.Locale.ROOT) : h.key(e), true, e.getLifecycleStatus().name(), null, name)
                        : new Verdict(type.name(), service ? item.code().trim().toUpperCase(java.util.Locale.ROOT) : h.key(e), false, e.getLifecycleStatus().name(), "NOT_ACTIVE", name));
            }
        }
        long invalid = results.stream().filter(v -> !v.valid()).count();
        return new Response(scope.tenantId(), invalid == 0, (int) invalid, results);
    }

    private GovernedEntity service(String tenantId, String code) {
        String[] parts = code.trim().toUpperCase(java.util.Locale.ROOT).split("/", 2);
        if (parts.length < 2) {
            return null;
        }
        return carriers.findByTenantIdAndCarrierCode(tenantId, parts[0])
                .flatMap(c -> services.findByTenantIdAndCarrierIdAndServiceCode(tenantId, c.getId(), parts[1])).orElse(null);
    }
}
