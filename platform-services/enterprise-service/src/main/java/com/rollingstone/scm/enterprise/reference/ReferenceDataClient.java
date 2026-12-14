package com.rollingstone.scm.enterprise.reference;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.enterprise.common.error.ApiException;
import com.rollingstone.scm.enterprise.common.web.CorrelationIdFilter;
import com.rollingstone.scm.enterprise.config.ScmEnterpriseProperties;

/**
 * Asks reference-data-service whether the codes a record stores (base currency, country, subdivision) exist and are
 * ACTIVE in the tenant, before the record is saved: {@code POST /api/v1/validate} with {@code X-Tenant-Id}.
 *
 * <p>The call is made as this service (OAuth2 client credentials of {@code scm-enterprise-service}; its token carries
 * the audience {@code scm-reference-service} and the role platform-support, which lets it read any tenant there).
 * The user's own token is not forwarded: it is meant for this service only.
 *
 * <p>Fail closed: if reference-data-service cannot answer, the change is refused with 503
 * REFERENCE_SERVICE_UNAVAILABLE rather than storing a code nobody checked. Locally the check can be switched off
 * with {@code scm.reference.validation-enabled=false}.
 */
@Component
public class ReferenceDataClient {

    private static final Logger log = LoggerFactory.getLogger(ReferenceDataClient.class);

    /** One code to check, and the request field it came from (for the error message). */
    public record Ref(String type, String code, String field) {
    }

    private final ScmEnterpriseProperties.Reference config;
    private final RestClient http;
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public ReferenceDataClient(ScmEnterpriseProperties properties) {
        this.config = properties.reference();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Reference validation is OFF (scm.reference.validation-enabled=false): currency and country codes are stored unchecked");
        }
    }

    public boolean enabled() {
        return config.validationEnabled();
    }

    /** Throws 422 INVALID_REFERENCE naming every bad code, or 503 when reference-data-service cannot answer. */
    public void requireActive(String tenantId, List<Ref> refs) {
        List<Ref> todo = refs.stream().filter(r -> r.code() != null && !r.code().isBlank()).toList();
        if (todo.isEmpty() || !config.validationEnabled()) {
            return;
        }
        List<Map<String, String>> items = todo.stream().map(r -> Map.of("type", r.type(), "code", r.code())).toList();
        JsonNode response;
        try {
            response = call(tenantId, items, false);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 401) {
                response = call(tenantId, items, true);
            } else {
                throw unavailable("reference-data-service answered " + e.getStatusCode().value() + ": " + abbreviate(e.getResponseBodyAsString()));
            }
        }
        List<String> problems = new ArrayList<>();
        JsonNode results = response.path("results");
        for (int i = 0; i < todo.size() && i < results.size(); i++) {
            JsonNode v = results.get(i);
            if (!v.path("valid").asBoolean(false)) {
                Ref r = todo.get(i);
                String reason = v.path("reason").asString("INVALID");
                problems.add(r.field() + ": " + r.type().toLowerCase().replace('_', ' ') + " '" + r.code() + "' "
                        + switch (reason) {
                            case "NOT_FOUND" -> "does not exist in reference data";
                            case "NOT_ACTIVE" -> "is " + v.path("status").asString("not active") + " in reference data";
                            default -> "is not valid (" + reason + ")";
                        });
            }
        }
        if (!problems.isEmpty()) {
            throw new ApiException.BusinessRule("INVALID_REFERENCE", String.join("; ", problems));
        }
    }

    private JsonNode call(String tenantId, List<Map<String, String>> items, boolean freshToken) {
        try {
            return http.post().uri(URI.create(config.baseUrl() + "/api/v1/validate"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + token(freshToken))
                    .header("X-Tenant-Id", tenantId)
                    .header(CorrelationIdFilter.HEADER, java.util.Objects.requireNonNullElseGet(CorrelationIdFilter.current(), () -> java.util.UUID.randomUUID().toString()))
                    .body(Map.of("references", items))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw e;
        } catch (RestClientException e) {
            throw unavailable("reference-data-service at " + config.baseUrl() + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
        }
    }

    private synchronized String token(boolean fresh) {
        if (!fresh && token != null && Instant.now().isBefore(tokenExpires)) {
            return token;
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", config.clientId());
        form.add("client_secret", config.clientSecret());
        try {
            JsonNode t = http.post().uri(URI.create(config.tokenUri())).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(JsonNode.class);
            token = t.path("access_token").asString();
            tokenExpires = Instant.now().plus(Duration.ofSeconds(Math.max(10, t.path("expires_in").asLong(60) - 30)));
            return token;
        } catch (RestClientException e) {
            throw unavailable("no service token from Keycloak for " + config.clientId() + " (" + e.getMessage() + ")");
        }
    }

    private static ApiException unavailable(String why) {
        log.warn("Reference validation failed: {}", why);
        return new ApiException.Unavailable("REFERENCE_SERVICE_UNAVAILABLE",
                "Codes cannot be checked against reference data right now, so nothing was saved: " + why);
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("baseUrl", config.baseUrl());
        m.put("clientId", config.clientId());
        return m;
    }
}
