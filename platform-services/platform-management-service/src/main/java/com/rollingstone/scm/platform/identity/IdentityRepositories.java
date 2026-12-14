package com.rollingstone.scm.platform.identity;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public final class IdentityRepositories {

    private IdentityRepositories() {
    }

    public interface TenantIdentityProviderRepository extends JpaRepository<TenantIdentityProvider, Long> {
        List<TenantIdentityProvider> findByTenantIdOrderById(Long tenantId);

        Optional<TenantIdentityProvider> findByTenantIdAndId(Long tenantId, Long id);
    }

    public interface TenantPrincipalRepository extends JpaRepository<TenantPrincipal, Long> {
        List<TenantPrincipal> findByTenantIdOrderByDisplayName(Long tenantId);

        Optional<TenantPrincipal> findByTenantIdAndId(Long tenantId, Long id);

        boolean existsByTenantIdAndIssuerUriAndSubjectId(Long tenantId, String issuerUri, String subjectId);
    }

    public interface PrincipalOrganizationAccessRepository
            extends JpaRepository<PrincipalOrganizationAccess, PrincipalOrganizationAccess.Key> {
        List<PrincipalOrganizationAccess> findByTenantIdAndPrincipalId(Long tenantId, Long principalId);
    }
}
