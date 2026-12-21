package com.rollingstone.scm.warehouseoutbound.model;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

/** Queries every reference table supports. Every finder takes the tenant first: there is no cross-tenant query. */
@NoRepositoryBean
public interface GovernedRepository<E extends GovernedEntity> extends JpaRepository<E, Long> {

    Optional<E> findByTenantIdAndId(String tenantId, Long id);

    long countByTenantIdAndLifecycleStatus(String tenantId, GovernedEntity.Lifecycle status);

    long countByTenantId(String tenantId);

    List<E> findByTenantIdAndLifecycleStatus(String tenantId, GovernedEntity.Lifecycle status);

    Page<E> findByTenantId(String tenantId, Pageable pageable);

    Page<E> findByTenantIdAndLifecycleStatus(String tenantId, GovernedEntity.Lifecycle status, Pageable pageable);
}
