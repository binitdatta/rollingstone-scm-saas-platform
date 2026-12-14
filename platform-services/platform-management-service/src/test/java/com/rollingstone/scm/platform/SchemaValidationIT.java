package com.rollingstone.scm.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.rollingstone.scm.platform.support.TestInfrastructure;

/**
 * Proves the JPA model matches the DBA-owned schema: the context only starts if Flyway applied
 * V1__baseline_platform_schema.sql and Hibernate's {@code ddl-auto=validate} accepted every entity against it.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
class SchemaValidationIT {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    private static final String COUNTS = """
            SELECT CONCAT_WS(',', (SELECT COUNT(*) FROM platform_module), (SELECT COUNT(*) FROM subscription_plan),
                   (SELECT COUNT(*) FROM plan_module), (SELECT COUNT(*) FROM tenant), (SELECT COUNT(*) FROM tenant_subscription),
                   (SELECT COUNT(*) FROM tenant_entitlement), (SELECT COUNT(*) FROM tenant_database_registry),
                   (SELECT COUNT(*) FROM organization), (SELECT COUNT(*) FROM business_unit),
                   (SELECT COUNT(*) FROM tenant_configuration), (SELECT COUNT(*) FROM tenant_feature_flag),
                   (SELECT COUNT(*) FROM tenant_identity_provider))""";

    @Test
    void flywayAppliedBaselineAndHibernateValidatedAllEntities() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() ORDER BY table_name",
                String.class);
        assertThat(tables).contains("tenant", "organization", "business_unit", "tenant_identity_provider",
                "tenant_principal", "principal_organization_access", "platform_module", "subscription_plan",
                "plan_module", "tenant_subscription", "tenant_entitlement", "tenant_configuration",
                "tenant_feature_flag", "tenant_database_registry", "tenant_provisioning_job",
                "tenant_provisioning_step", "outbox_event", "processed_event", "idempotency_record",
                "flyway_schema_history");
        Integer applied = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1' AND success = 1", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void devSeedLoadsTheDemoTenantsAndIsSafeToReRun() {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_module", Integer.class)).isEqualTo(21);
        assertThat(jdbc.queryForList("SELECT tenant_code FROM tenant ORDER BY tenant_code", String.class))
                .containsExactly("ACME", "GLOBEX", "INITECH");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_entitlement e JOIN tenant t USING (tenant_id) "
                + "WHERE t.tenant_code = 'ACME'", Integer.class)).isEqualTo(21);   // ENTERPRISE = every module
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_entitlement e JOIN tenant t USING (tenant_id) "
                + "WHERE t.tenant_code = 'GLOBEX'", Integer.class)).isEqualTo(15); // PROFESSIONAL
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_subscription s JOIN tenant t USING (tenant_id) "
                + "WHERE t.tenant_code = 'INITECH'", Integer.class)).isZero();      // drives the failed-provisioning demo

        String before = jdbc.queryForObject(COUNTS, String.class);
        jdbc.update("UPDATE tenant SET tenant_name = 'Renamed through the API' WHERE tenant_code = 'GLOBEX'");
        new ResourceDatabasePopulator(new ClassPathResource("db/seed-dev/R__dev_seed_data.sql")).execute(dataSource);
        assertThat(jdbc.queryForObject(COUNTS, String.class)).as("re-running the seed adds nothing").isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT tenant_name FROM tenant WHERE tenant_code = 'GLOBEX'", String.class))
                .as("re-running the seed never overwrites API changes").isEqualTo("Renamed through the API");
        jdbc.update("UPDATE tenant SET tenant_name = 'Globex Distribution' WHERE tenant_code = 'GLOBEX'");
    }
}
