package com.rollingstone.scm.audit.collector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.rollingstone.scm.audit.config.ScmAuditProperties;
import com.rollingstone.scm.audit.event.AuditRecord;
import com.rollingstone.scm.audit.event.AuditTypes;
import com.rollingstone.scm.audit.event.IpAddresses;
import com.rollingstone.scm.audit.ingestion.IngestionService;
import com.rollingstone.scm.audit.ingestion.Redactor;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * SEC-014 / SEC-016 for the identity provider: pulls Keycloak's user events (logins, login failures, logouts, token
 * exchanges) and admin events (who changed users, clients, roles) into the central audit trail.
 *
 * <p>Keycloak keeps events only for {@code eventsExpiration} (7 days in our realm); the audit trail keeps them for
 * the retention period. The collector authenticates as the confidential client {@code scm-audit-collector}, whose
 * service account holds only realm-management {@code view-events} and {@code view-users}.</p>
 *
 * <p><b>Exactly once without bookkeeping.</b> Each Keycloak event gets a deterministic event id (a name-based UUID of
 * its identifying fields), so reading an event twice stores it once. The starting point of each poll is the newest
 * Keycloak event already stored, so a restart neither loses nor duplicates events.</p>
 */
@Component
@ConditionalOnProperty(prefix = "scm.keycloak-events", name = "enabled", havingValue = "true", matchIfMissing = true)
public class KeycloakEventCollector {

    private static final Logger log = LoggerFactory.getLogger(KeycloakEventCollector.class);
    static final String SOURCE = "keycloak";
    static final String USER_EVENTS = "user-events";
    static final String ADMIN_EVENTS = "admin-events";

    public record PollResult(int userEventsStored, int adminEventsStored, boolean truncated) {
    }

    private final ScmAuditProperties.KeycloakEvents config;
    private final String environment;
    private final IngestionService ingestion;
    private final Redactor redactor;
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;
    private final Clock clock;
    private final RestClient http;
    private final Map<String, Optional<String>> tenantOfUser = new ConcurrentHashMap<>();
    private String accessToken;
    private Instant accessTokenExpiry = Instant.EPOCH;
    private boolean warnedNoSecret;

    public KeycloakEventCollector(ScmAuditProperties properties, IngestionService ingestion, Redactor redactor,
                                  JdbcTemplate jdbc, JsonMapper mapper, Clock clock) {
        this.config = properties.keycloakEvents();
        this.environment = properties.environment();
        this.ingestion = ingestion;
        this.redactor = redactor;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.clock = clock;
        this.http = RestClient.builder().baseUrl(config.baseUrl()).build();
    }

    public boolean configured() {
        return config.clientSecret() != null && !config.clientSecret().isBlank();
    }

    @Scheduled(fixedDelayString = "${scm.keycloak-events.poll-interval:30s}", initialDelayString = "${scm.keycloak-events.initial-delay:10s}")
    public void scheduledPoll() {
        if (!configured()) {
            if (!warnedNoSecret) {
                log.warn("Keycloak event collection is off: SCM_AUDIT_COLLECTOR_CLIENT_SECRET is not set");
                warnedNoSecret = true;
            }
            return;
        }
        try {
            PollResult r = poll();
            if (r.userEventsStored() + r.adminEventsStored() > 0) {
                log.info("Collected {} Keycloak user events and {} admin events", r.userEventsStored(), r.adminEventsStored());
            }
        } catch (RestClientException e) {
            log.warn("Keycloak event collection failed: {}", e.getMessage());
        }
    }

    public synchronized PollResult poll() {
        Instant userWatermark = watermark(USER_EVENTS);
        Instant adminWatermark = watermark(ADMIN_EVENTS);
        Page users = fetch("/admin/realms/{realm}/events", userWatermark);
        Page admins = fetch("/admin/realms/{realm}/admin-events", adminWatermark);
        int u = 0;
        for (JsonNode e : users.events().reversed()) {
            if (store(fromUserEvent(e))) {
                u++;
            }
        }
        int a = 0;
        for (JsonNode e : admins.events().reversed()) {
            if (store(fromAdminEvent(e))) {
                a++;
            }
        }
        if (users.truncated() || admins.truncated()) {
            log.warn("Keycloak event backlog exceeds {} pages of {}; older events in the gap were skipped this poll. "
                    + "Raise scm.keycloak-events.max-pages-per-poll", config.maxPagesPerPoll(), config.pageSize());
        }
        return new PollResult(u, a, users.truncated() || admins.truncated());
    }

    private boolean store(AuditRecord r) {
        boolean known = ingestion.exists(r.eventId());
        if (!known) {
            ingestion.ingestDirect(r);
        }
        return !known;
    }

    /** The newest Keycloak event already stored, or a day ago on first run. One second of overlap is harmless. */
    Instant watermark(String stream) {
        Timestamp t = jdbc.queryForObject("SELECT MAX(occurred_at) FROM audit_event WHERE source_service = ? AND source_instance = ?",
                Timestamp.class, SOURCE, stream);
        return t == null ? clock.instant().minus(Duration.ofDays(1)) : t.toInstant().minusSeconds(1);
    }

    private record Page(List<JsonNode> events, boolean truncated) {
    }

    /** Keycloak returns newest first; page until events are older than the watermark. */
    private Page fetch(String path, Instant watermark) {
        // dateFrom is a calendar date in Keycloak's time zone: start a day early and filter precisely below.
        String dateFrom = LocalDate.ofInstant(watermark, ZoneOffset.UTC).minusDays(1).toString();
        List<JsonNode> collected = new ArrayList<>();
        for (int page = 0; page < config.maxPagesPerPoll(); page++) {
            int first = page * config.pageSize();
            JsonNode batch = http.get()
                    .uri(uri -> uri.path(path).queryParam("dateFrom", dateFrom).queryParam("first", first)
                            .queryParam("max", config.pageSize()).build(config.realm()))
                    .headers(h -> h.setBearerAuth(token()))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve().body(JsonNode.class);
            if (batch == null || batch.isEmpty()) {
                return new Page(collected, false);
            }
            for (JsonNode e : batch) {
                if (Instant.ofEpochMilli(e.path("time").asLong()).isBefore(watermark)) {
                    return new Page(collected, false);
                }
                collected.add(e);
            }
            if (batch.size() < config.pageSize()) {
                return new Page(collected, false);
            }
        }
        return new Page(collected, true);
    }

    AuditRecord fromUserEvent(JsonNode e) {
        String type = e.path("type").asString("UNKNOWN");
        String userId = text(e, "userId");
        String clientId = text(e, "clientId");
        String error = text(e, "error");
        boolean failed = error != null || type.endsWith("_ERROR");
        Instant time = Instant.ofEpochMilli(e.path("time").asLong());
        ObjectNode metadata = mapper.createObjectNode();
        metadata.put("realm", config.realm());
        if (e.path("details").isObject()) {
            metadata.set("details", redactor.redact(e.get("details")));
        }
        String id = text(e, "id") != null ? text(e, "id")
                : String.join("|", type, String.valueOf(e.path("time").asLong()), String.valueOf(userId),
                        String.valueOf(text(e, "sessionId")), String.valueOf(clientId), String.valueOf(text(e, "ipAddress")),
                        String.valueOf(error));
        AuditTypes.ActorType actorType = type.startsWith("CLIENT_") ? AuditTypes.ActorType.SERVICE
                : userId == null ? AuditTypes.ActorType.ANONYMOUS : AuditTypes.ActorType.USER;
        String eventType = "Keycloak" + camel(type);
        return new AuditRecord(eventId("user:" + id), tenantOf(userId), AuditTypes.Category.AUTHENTICATION,
                truncate(eventType, 128), 1, SOURCE, USER_EVENTS, environment, actorType, issuer(), userId, clientId,
                "keycloak." + type.toLowerCase(Locale.ROOT), "UserSession", text(e, "sessionId"),
                failed ? AuditTypes.Outcome.FAILURE : AuditTypes.Outcome.SUCCESS,
                failed ? AuditTypes.Severity.WARNING : AuditTypes.Severity.INFO, error == null ? null : truncate(error, 128),
                null, null, null, time, metadata, AuditTypes.Classification.CONFIDENTIAL,
                new AuditRecord.HttpDetail(null, null, null, ip(text(e, "ipAddress")), null, null, null),
                new AuditRecord.SecurityDetail(truncate(e.path("details").path("auth_method").asString(null), 64), null,
                        failed ? AuditTypes.Decision.DENY : AuditTypes.Decision.ALLOW, null, sha256Hex(text(e, "sessionId")),
                        null, null, error == null ? null : truncate(error, 128)),
                List.of(), null);
    }

    AuditRecord fromAdminEvent(JsonNode e) {
        String operation = e.path("operationType").asString("ACTION");
        String resourceType = e.path("resourceType").asString("UNKNOWN");
        String resourcePath = text(e, "resourcePath");
        String error = text(e, "error");
        JsonNode auth = e.path("authDetails");
        String actor = text(auth, "userId");
        Instant time = Instant.ofEpochMilli(e.path("time").asLong());
        ObjectNode metadata = mapper.createObjectNode();
        metadata.put("realm", config.realm());
        metadata.put("resourcePath", resourcePath);
        metadata.put("operationType", operation);
        // The representation (new state) is deliberately not collected: it can contain credentials and personal data.
        String id = text(e, "id") != null ? text(e, "id")
                : String.join("|", String.valueOf(e.path("time").asLong()), operation, resourceType, String.valueOf(resourcePath),
                        String.valueOf(actor), String.valueOf(error));
        String targetUser = resourcePath != null && resourcePath.startsWith("users/") ? resourcePath.split("/")[1] : null;
        AuditTypes.Category category = switch (resourceType) {
            case "REALM", "CLIENT", "CLIENT_SCOPE", "IDENTITY_PROVIDER", "AUTH_FLOW", "COMPONENT" -> AuditTypes.Category.CONFIGURATION;
            default -> AuditTypes.Category.ADMINISTRATION;
        };
        return new AuditRecord(eventId("admin:" + id), targetUser == null ? null : tenantOf(targetUser), category,
                truncate("KeycloakAdmin" + camel(resourceType) + camel(operation), 128), 1, SOURCE, ADMIN_EVENTS,
                environment, actor == null ? AuditTypes.ActorType.SYSTEM : AuditTypes.ActorType.USER, issuer(), actor,
                text(auth, "clientId"), "keycloak.admin." + operation.toLowerCase(Locale.ROOT), "Keycloak" + camel(resourceType),
                resourcePath == null ? null : truncate(resourcePath, 255),
                error == null ? AuditTypes.Outcome.SUCCESS : AuditTypes.Outcome.FAILURE,
                error == null ? (operation.equals("DELETE") ? AuditTypes.Severity.WARNING : AuditTypes.Severity.INFO) : AuditTypes.Severity.WARNING,
                error == null ? null : truncate(error, 128), null, null, null, time, metadata,
                AuditTypes.Classification.CONFIDENTIAL,
                new AuditRecord.HttpDetail(null, null, null, ip(text(auth, "ipAddress")), null, null, null),
                null, List.of(), null);
    }

    /** The tenant_id attribute of a Keycloak user, cached; null for platform staff and unknown users. */
    String tenantOf(String userId) {
        if (userId == null) {
            return null;
        }
        if (tenantOfUser.size() > 10_000) {
            tenantOfUser.clear();
        }
        return tenantOfUser.computeIfAbsent(userId, id -> {
            try {
                JsonNode user = http.get().uri("/admin/realms/{realm}/users/{id}", config.realm(), id)
                        .headers(h -> h.setBearerAuth(token())).retrieve().body(JsonNode.class);
                String t = user == null ? null : user.path("attributes").path("tenant_id").path(0).asString(null);
                return Optional.ofNullable(t != null && t.matches("^[0-9a-fA-F-]{36}$") ? t.toLowerCase(Locale.ROOT) : null);
            } catch (HttpClientErrorException.NotFound gone) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private synchronized String token() {
        if (accessToken != null && clock.instant().isBefore(accessTokenExpiry)) {
            return accessToken;
        }
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", config.clientId());
        form.add("client_secret", config.clientSecret());
        JsonNode response = http.post().uri("/realms/{realm}/protocol/openid-connect/token", config.realm())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(JsonNode.class);
        accessToken = response.path("access_token").asString();
        accessTokenExpiry = clock.instant().plusSeconds(Math.max(10, response.path("expires_in").asLong(60) - 30));
        return accessToken;
    }

    private String issuer() {
        return config.baseUrl() + "/realms/" + config.realm();
    }

    static String eventId(String key) {
        return UUID.nameUUIDFromBytes(("keycloak:" + key).getBytes(StandardCharsets.UTF_8)).toString();
    }

    static String camel(String upperSnake) {
        StringBuilder b = new StringBuilder();
        for (String part : upperSnake.toLowerCase(Locale.ROOT).split("_")) {
            if (!part.isEmpty()) {
                b.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return b.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isString() && !v.asString().isBlank() ? v.asString() : null;
    }

    private static String ip(String literal) {
        if (literal == null) {
            return null;
        }
        try {
            return IpAddresses.normalize(literal);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String sha256Hex(String value) {
        if (value == null) {
            return null;
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
