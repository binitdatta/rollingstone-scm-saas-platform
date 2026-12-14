package com.rollingstone.scm.platform.subscription;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public final class SubscriptionRepositories {

    private SubscriptionRepositories() {
    }

    public interface TenantSubscriptionRepository extends JpaRepository<TenantSubscription, Long> {
        List<TenantSubscription> findByTenantIdOrderByStartsAtDesc(Long tenantId);

        Optional<TenantSubscription> findByTenantIdAndId(Long tenantId, Long id);
    }

    public interface TenantEntitlementRepository extends JpaRepository<TenantEntitlement, TenantEntitlement.Key> {
        List<TenantEntitlement> findByTenantIdOrderByModuleCode(Long tenantId);

        Optional<TenantEntitlement> findByTenantIdAndModuleCode(Long tenantId, String moduleCode);

        long countByTenantIdAndEnabledTrue(Long tenantId);
    }
}
