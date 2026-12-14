package com.rollingstone.scm.gateway.model;

import java.io.Serializable;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/** Grants one consumer one route, optionally until expires_at. */
@Entity
@Table(name = "consumer_route_access")
public class ConsumerRouteAccess {

    @Embeddable
    public record Key(
            @Column(name = "tenant_id", columnDefinition = "char(36)", length = 36) String tenantId,
            @Column(name = "consumer_id") Long consumerId,
            @Column(name = "route_id") Long routeId) implements Serializable {
    }

    @EmbeddedId
    private Key id;

    @Column(name = "granted_at", nullable = false)
    private Instant grantedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    protected ConsumerRouteAccess() {
    }

    public ConsumerRouteAccess(Key id, Instant grantedAt, Instant expiresAt) {
        this.id = id;
        this.grantedAt = grantedAt;
        this.expiresAt = expiresAt;
    }

    public Key getId() { return id; }
    public Instant getGrantedAt() { return grantedAt; }
    public Instant getExpiresAt() { return expiresAt; }

    public interface Repository extends JpaRepository<ConsumerRouteAccess, Key> {
        List<ConsumerRouteAccess> findByIdTenantId(String tenantId);

        List<ConsumerRouteAccess> findByIdTenantIdAndIdConsumerId(String tenantId, Long consumerId);
    }
}
