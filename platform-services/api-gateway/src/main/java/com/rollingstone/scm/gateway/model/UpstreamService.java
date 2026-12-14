package com.rollingstone.scm.gateway.model;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import org.springframework.data.jpa.repository.JpaRepository;

/** A backend the gateway forwards to. Global (not per tenant); changes apply immediately, without a revision. */
@Entity
@Table(name = "upstream_service")
public class UpstreamService {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "service_id")
    private Long serviceId;

    @Column(name = "service_code", nullable = false, length = 64)
    private String serviceCode;

    @Column(name = "service_name", nullable = false, length = 150)
    private String serviceName;

    @Column(name = "target_uri", nullable = false, length = 512)
    private String targetUri;

    @Column(name = "connect_timeout_ms", nullable = false, columnDefinition = "int unsigned")
    private Integer connectTimeoutMs;

    @Column(name = "response_timeout_ms", nullable = false, columnDefinition = "int unsigned")
    private Integer responseTimeoutMs;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    protected UpstreamService() {
    }

    public UpstreamService(String serviceCode, String serviceName, String targetUri, int connectTimeoutMs, int responseTimeoutMs) {
        this.serviceCode = serviceCode;
        this.serviceName = serviceName;
        this.targetUri = targetUri;
        this.connectTimeoutMs = connectTimeoutMs;
        this.responseTimeoutMs = responseTimeoutMs;
        this.enabled = true;
    }

    public void update(String serviceName, String targetUri, int connectTimeoutMs, int responseTimeoutMs, boolean enabled) {
        this.serviceName = serviceName;
        this.targetUri = targetUri;
        this.connectTimeoutMs = connectTimeoutMs;
        this.responseTimeoutMs = responseTimeoutMs;
        this.enabled = enabled;
    }

    public Long getServiceId() { return serviceId; }
    public String getServiceCode() { return serviceCode; }
    public String getServiceName() { return serviceName; }
    public String getTargetUri() { return targetUri; }
    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public int getResponseTimeoutMs() { return responseTimeoutMs; }
    public boolean isEnabled() { return enabled; }
    /** Not a bean getter on purpose: Spring Data reads the version field itself to tell new rows (null) from existing ones. */
    public long version() { return rowVersion == null ? 0 : rowVersion; }

    public interface Repository extends JpaRepository<UpstreamService, Long> {
        Optional<UpstreamService> findByServiceCode(String serviceCode);

        List<UpstreamService> findAllByOrderByServiceCodeAsc();
    }
}
