package com.rollingstone.scm.gateway.management;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.gateway.audit.AuditEvents;
import com.rollingstone.scm.gateway.common.error.ApiException;
import com.rollingstone.scm.gateway.management.ManagementDtos.UpstreamRequest;
import com.rollingstone.scm.gateway.management.ManagementDtos.UpstreamView;
import com.rollingstone.scm.gateway.model.UpstreamService;

/**
 * The global upstream registry (where each backend service lives). Unlike tenant configuration it is not revisioned:
 * moving a service is an operations task by a platform admin, effective within one refresh interval, and audited.
 */
@Service
public class UpstreamAdminService {

    private final UpstreamService.Repository upstreams;
    private final AuditEvents audit;

    public UpstreamAdminService(UpstreamService.Repository upstreams, AuditEvents audit) {
        this.upstreams = upstreams;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<UpstreamView> list() {
        return upstreams.findAllByOrderByServiceCodeAsc().stream().map(UpstreamAdminService::view).toList();
    }

    @Transactional(readOnly = true)
    public UpstreamView get(String code) {
        return view(find(code));
    }

    /** @return true if created */
    @Transactional
    public boolean put(String code, UpstreamRequest req, Long expectedVersion) {
        if (code == null || !code.matches(ManagementDtos.CODE)) {
            throw new ApiException.BadRequest("INVALID_CODE", "Service codes are 3-64 lower-case letters, digits and '-'");
        }
        String target = req.targetUri().replaceAll("/$", "");
        var existing = upstreams.findByServiceCode(code);
        if (existing.isPresent() && expectedVersion != null && existing.get().version() != expectedVersion) {
            throw new ApiException.PreconditionFailed("Upstream service", expectedVersion, existing.get().version());
        }
        UpstreamService u = existing.orElseGet(() -> new UpstreamService(code, req.name(), target, req.connectTimeoutMs(),
                req.responseTimeoutMs()));
        u.update(req.name(), target, req.connectTimeoutMs(), req.responseTimeoutMs(), req.enabled());
        upstreams.save(u);
        audit.configuration(null, existing.isPresent() ? "GatewayUpstreamUpdated" : "GatewayUpstreamRegistered",
                "gateway.upstream.put", "UpstreamService", code, Map.of("targetUri", target, "enabled", req.enabled(),
                        "connectTimeoutMs", req.connectTimeoutMs(), "responseTimeoutMs", req.responseTimeoutMs()));
        return existing.isEmpty();
    }

    private UpstreamService find(String code) {
        return upstreams.findByServiceCode(code).orElseThrow(() -> new ApiException.NotFound("Upstream service", code));
    }

    static UpstreamView view(UpstreamService u) {
        return new UpstreamView(u.getServiceId(), u.getServiceCode(), u.getServiceName(), u.getTargetUri(),
                u.getConnectTimeoutMs(), u.getResponseTimeoutMs(), u.isEnabled(), u.version());
    }
}
