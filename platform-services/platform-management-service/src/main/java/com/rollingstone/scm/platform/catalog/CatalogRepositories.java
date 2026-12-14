package com.rollingstone.scm.platform.catalog;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public final class CatalogRepositories {

    private CatalogRepositories() {
    }

    public interface PlatformModuleRepository extends JpaRepository<PlatformModule, String> {
        List<PlatformModule> findAllByOrderByModuleCode();
    }

    public interface SubscriptionPlanRepository extends JpaRepository<SubscriptionPlan, Long> {
        Optional<SubscriptionPlan> findByPlanCode(String planCode);

        List<SubscriptionPlan> findAllByOrderByPlanCode();

        boolean existsByPlanCode(String planCode);
    }

    public interface PlanModuleRepository extends JpaRepository<PlanModule, PlanModule.Key> {
        List<PlanModule> findByPlanIdOrderByModuleCode(Long planId);
    }
}
