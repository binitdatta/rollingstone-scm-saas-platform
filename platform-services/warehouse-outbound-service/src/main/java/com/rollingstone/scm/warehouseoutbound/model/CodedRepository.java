package com.rollingstone.scm.warehouseoutbound.model;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.NoRepositoryBean;
import org.springframework.data.repository.query.Param;

@NoRepositoryBean
public interface CodedRepository<E extends CodedEntity> extends GovernedRepository<E> {

    Optional<E> findByTenantIdAndCode(String tenantId, String code);

    boolean existsByTenantIdAndCode(String tenantId, String code);

    /** Optional status filter and a case-insensitive "contains" search on code and name ({@code q} = "%usd%"). */
    @Query("select e from #{#entityName} e where e.tenantId = :tenantId"
            + " and (:status is null or e.lifecycleStatus = :status)"
            + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
    Page<E> search(@Param("tenantId") String tenantId, @Param("status") GovernedEntity.Lifecycle status,
                   @Param("q") String q, Pageable pageable);
}
