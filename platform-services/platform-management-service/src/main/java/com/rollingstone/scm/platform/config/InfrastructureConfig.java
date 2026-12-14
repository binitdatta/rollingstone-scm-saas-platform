package com.rollingstone.scm.platform.config;

import java.time.Clock;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

@Configuration
public class InfrastructureConfig {

    /** Injected everywhere time matters, so tests can control "now". Always UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** The topic is owned and declared by this service; the broker forbids auto-creation. */
    @Bean
    NewTopic platformEventsTopic(ScmPlatformProperties properties) {
        var outbox = properties.outbox();
        return TopicBuilder.name(outbox.topic())
                .partitions(outbox.topicPartitions())
                .replicas(outbox.topicReplicas())
                .config("retention.ms", String.valueOf(7L * 24 * 3600 * 1000))
                .build();
    }

    @Bean
    OpenAPI platformOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Platform Management API").version("v1")
                        .description("Tenants, organizations, subscriptions, entitlements, configuration, feature flags, "
                                + "identity providers, data placement and tenant provisioning. All endpoints require a "
                                + "Keycloak access token whose aud contains scm-platform-service."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
