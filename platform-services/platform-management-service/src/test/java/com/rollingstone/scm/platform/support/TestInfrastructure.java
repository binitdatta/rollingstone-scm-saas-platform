package com.rollingstone.scm.platform.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real infrastructure for integration tests: the same MySQL 8.4 and Kafka images as docker-compose. No H2, no
 * embedded fakes - an in-memory database would accept SQL that MySQL rejects and would not run our Flyway scripts,
 * ENUM / JSON / CHECK constraints or {@code FOR UPDATE SKIP LOCKED}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestInfrastructure {

    @Bean
    @ServiceConnection
    MySQLContainer mysql() {
        return new MySQLContainer(DockerImageName.parse("mysql:8.4"))
                .withDatabaseName("scm_platform_db")
                .withUsername("scm_test")
                .withPassword("scm_test_password")
                .withCommand("--character-set-server=utf8mb4", "--collation-server=utf8mb4_0900_ai_ci",
                        "--default-time-zone=+00:00")
                .withReuse(false);
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.1"));
    }

    /** In tests Flyway uses the container account (production splits owner and application accounts). */
    @Bean
    DynamicPropertyRegistrar flywayCredentials(MySQLContainer mysql) {
        return registry -> {
            registry.add("spring.flyway.user", mysql::getUsername);
            registry.add("spring.flyway.password", mysql::getPassword);
        };
    }

    /**
     * Static Keycloak client registration so tests never perform OIDC discovery against a live Keycloak.
     * Production builds the registration from issuer-uri discovery, which also pins the expected ID-token issuer.
     */
    @Bean
    ClientRegistrationRepository clientRegistrationRepository() {
        String realm = "http://localhost:8080/realms/rollingstone-scm";
        return new InMemoryClientRegistrationRepository(ClientRegistration.withRegistrationId("keycloak")
                .clientId("scm-platform-web").clientSecret("test-only-secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile", "email")
                .issuerUri(realm)
                .authorizationUri(realm + "/protocol/openid-connect/auth")
                .tokenUri(realm + "/protocol/openid-connect/token")
                .jwkSetUri(realm + "/protocol/openid-connect/certs")
                .userInfoUri(realm + "/protocol/openid-connect/userinfo")
                .userNameAttributeName("preferred_username")
                .build());
    }
}
