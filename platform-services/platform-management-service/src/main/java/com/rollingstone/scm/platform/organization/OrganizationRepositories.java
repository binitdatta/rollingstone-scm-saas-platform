package com.rollingstone.scm.platform.organization;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/** Repositories of the organization package. Every finder is tenant-scoped by construction. */
public final class OrganizationRepositories {

    private OrganizationRepositories() {
    }

    public interface OrganizationRepository extends JpaRepository<Organization, Long> {
        List<Organization> findByTenantIdOrderByOrganizationCode(Long tenantId);

        Optional<Organization> findByTenantIdAndPublicId(Long tenantId, String publicId);

        Optional<Organization> findByTenantIdAndId(Long tenantId, Long id);

        boolean existsByTenantIdAndOrganizationCode(Long tenantId, String organizationCode);

        long countByTenantId(Long tenantId);
    }

    public interface BusinessUnitRepository extends JpaRepository<BusinessUnit, Long> {
        List<BusinessUnit> findByTenantIdOrderByUnitCode(Long tenantId);

        List<BusinessUnit> findByTenantIdAndOrganizationIdOrderByUnitCode(Long tenantId, Long organizationId);

        Optional<BusinessUnit> findByTenantIdAndPublicId(Long tenantId, String publicId);

        boolean existsByTenantIdAndOrganizationIdAndUnitCode(Long tenantId, Long organizationId, String unitCode);
    }
}
