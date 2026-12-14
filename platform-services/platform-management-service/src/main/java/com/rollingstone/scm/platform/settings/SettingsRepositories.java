package com.rollingstone.scm.platform.settings;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public final class SettingsRepositories {

    private SettingsRepositories() {
    }

    public interface TenantConfigurationRepository extends JpaRepository<TenantConfiguration, TenantConfiguration.Key> {
        List<TenantConfiguration> findByTenantIdOrderByConfigurationKey(Long tenantId);

        Optional<TenantConfiguration> findByTenantIdAndConfigurationKey(Long tenantId, String configurationKey);
    }

    public interface TenantFeatureFlagRepository extends JpaRepository<TenantFeatureFlag, TenantFeatureFlag.Key> {
        List<TenantFeatureFlag> findByTenantIdOrderByFeatureCode(Long tenantId);

        Optional<TenantFeatureFlag> findByTenantIdAndFeatureCode(Long tenantId, String featureCode);
    }
}
