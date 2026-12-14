package com.rollingstone.scm.audit.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "scm")
public record ScmAuditProperties(
        @DefaultValue("audit-service") String serviceName,
        @DefaultValue("local") String environment,
        @DefaultValue Ingestion ingestion,
        @DefaultValue KeycloakEvents keycloakEvents,
        @DefaultValue Query query,
        @DefaultValue Export export,
        @DefaultValue Ui ui) {

    /** Kafka ingestion. */
    public record Ingestion(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("scm.audit.events.v1") String auditTopic,
            @DefaultValue("6") int auditTopicPartitions,
            @DefaultValue("1") short auditTopicReplicas,
            @DefaultValue("scm.platform.events.v1") String platformTopic,
            @DefaultValue("local-kafka") String brokerCluster) {
    }

    /** Pull of Keycloak user (login) and admin events through the admin REST API. */
    public record KeycloakEvents(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("http://localhost:8080") String baseUrl,
            @DefaultValue("rollingstone-scm") String realm,
            @DefaultValue("scm-audit-collector") String clientId,
            @DefaultValue("") String clientSecret,
            @DefaultValue("30s") Duration pollInterval,
            @DefaultValue("100") int pageSize,
            @DefaultValue("20") int maxPagesPerPoll) {
    }

    /** Search limits: every query is time-bounded so it always uses the (tenant, occurred_at) index. */
    public record Query(
            @DefaultValue("24h") Duration defaultWindow,
            @DefaultValue("92d") Duration maxWindow,
            @DefaultValue("200") int maxPageSize) {
    }

    /** Evidence exports written by the background worker. */
    public record Export(
            @DefaultValue("true") boolean workerEnabled,
            @DefaultValue("${user.home}/.rollingstone-scm/audit-exports") String directory,
            @DefaultValue("100000") int maxEvents,
            @DefaultValue("24h") Duration timeToLive) {
    }

    /** Links rendered by the Thymeleaf UI. */
    public record Ui(
            @DefaultValue("http://localhost:8080/admin/rollingstone-scm/console/") String keycloakAdminUrl,
            @DefaultValue("http://localhost:8080/realms/rollingstone-scm/account") String keycloakAccountUrl,
            @DefaultValue("http://localhost:7101/ui/dashboard") String platformUiUrl) {
    }
}
