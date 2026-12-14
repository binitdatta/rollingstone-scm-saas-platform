package com.rollingstone.scm.platform.tenant;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TenantRepository extends JpaRepository<Tenant, Long> {

    Optional<Tenant> findByPublicId(String publicId);

    boolean existsByTenantCode(String tenantCode);

    /**
     * Search with optional filters. {@code confinedTenantId} is non-null for tenant users: the tenant filter is part
     * of the query itself, so a forgotten check in Java can never widen the result to other tenants.
     */
    @Query("""
            select t from Tenant t
             where (:confinedTenantId is null or t.publicId = :confinedTenantId)
               and (:status is null or t.status = :status)
               and (:q is null or lower(t.tenantCode) like lower(concat('%', :q, '%'))
                               or lower(t.tenantName) like lower(concat('%', :q, '%')))""")
    Page<Tenant> search(@Param("confinedTenantId") String confinedTenantId, @Param("status") Tenant.Status status,
                        @Param("q") String q, Pageable pageable);

    @Query("select t.status, count(t) from Tenant t group by t.status")
    List<Object[]> countByStatus();
}
