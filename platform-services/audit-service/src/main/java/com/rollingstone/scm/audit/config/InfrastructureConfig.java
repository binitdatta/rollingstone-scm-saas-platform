package com.rollingstone.scm.audit.config;

import java.time.Clock;

import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.ExponentialBackOff;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

@Configuration
public class InfrastructureConfig {

    private static final Logger log = LoggerFactory.getLogger(InfrastructureConfig.class);

    /** Injected everywhere time matters, so tests can control "now". Always UTC. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /**
     * The audit topic is owned and declared by this service (the broker forbids auto-creation). Producers in every
     * other service publish to it. 30 days of broker retention leaves time to re-read a failed message.
     */
    @Bean
    NewTopic auditEventsTopic(ScmAuditProperties properties) {
        var ingestion = properties.ingestion();
        return TopicBuilder.name(ingestion.auditTopic())
                .partitions(ingestion.auditTopicPartitions())
                .replicas(ingestion.auditTopicReplicas())
                .config("retention.ms", String.valueOf(30L * 24 * 3600 * 1000))
                .build();
    }

    /**
     * Error handler for the ingestion listener. The listener itself parks bad messages, so only infrastructure
     * failures reach this handler (typically: MySQL is down). Spring Kafka's default would give up after 10 quick
     * retries and skip the record - unacceptable for evidence. Instead: back off exponentially up to one minute and
     * redeliver the same record until it can be stored. The partition waits; nothing is lost.
     */
    @Bean
    CommonErrorHandler auditIngestionErrorHandler() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(60_000L);
        backOff.setMaxElapsedTime(Long.MAX_VALUE);
        DefaultErrorHandler handler = new DefaultErrorHandler((record, ex) ->
                log.error("Giving up on audit message {}-{}@{} (should never happen with an unbounded back-off)",
                        record.topic(), record.partition(), record.offset(), ex), backOff);
        handler.setLogLevel(org.springframework.kafka.KafkaException.Level.WARN);
        return handler;
    }

    @Bean
    OpenAPI auditOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Rollingstone SCM - Audit API").version("v1")
                        .description("Append-only audit trail: search, integrity verification, retention policies, legal "
                                + "holds, evidence exports and ingestion operations. All endpoints require a Keycloak "
                                + "access token whose aud contains scm-audit-service."))
                .components(new Components().addSecuritySchemes("bearer-jwt",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("bearer-jwt"));
    }
}
