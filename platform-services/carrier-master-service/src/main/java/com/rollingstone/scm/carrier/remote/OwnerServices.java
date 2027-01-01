package com.rollingstone.scm.carrier.remote;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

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

import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.common.web.CorrelationIdFilter;
import com.rollingstone.scm.carrier.config.ScmCarrierProperties;

/**
 * Asks the services that own a code whether it exists and is ACTIVE in the tenant, before a carrier record stores it:
 * <ul>
 *   <li>reference-data-service: countries (carrier registration, sites, zones) and currencies (contracts, insurance);</li>
 *   <li>enterprise-service: facilities (the site of ours a carrier terminal serves).</li>
 * </ul>
 * All answer {@code POST /api/v1/validate} with {@code X-Tenant-Id}. The call is made as this service (OAuth2 client
 * credentials of {@code scm-carrier-master-service}; one token carries both audiences and the role platform-support,
 * which lets it read any tenant there). The user's own token is never forwarded.
 *
 * <p>Fail closed: when an owner cannot answer, the change is refused with 503 (REFERENCE_SERVICE_UNAVAILABLE or
 * ENTERPRISE_SERVICE_UNAVAILABLE) instead of storing a code nobody checked. Locally the checks can be switched off
 * with {@code scm.remote.validation-enabled=false}.
 */
@Component
public class OwnerServices {

    private static final Logger log = LoggerFactory.getLogger(OwnerServices.class);

    /** Which service owns a type of code. */
    public enum Owner {
        REFERENCE("reference-data-service", "reference data"),
        ENTERPRISE("enterprise-service", "enterprise data");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** One code to check, its type in the owner's catalog (UNIT_OF_MEASURE, FACILITY ...) and the request field it came from. */
    public record Ref(Owner owner, String type, String code, String field) {

        public static Ref uom(String code, String field) { return new Ref(Owner.REFERENCE, "UNIT_OF_MEASURE", code, field); }
        public static Ref country(String code, String field) { return new Ref(Owner.REFERENCE, "COUNTRY", code, field); }
        public static Ref subdivision(String code, String field) { return new Ref(Owner.REFERENCE, "SUBDIVISION", code, field); }
        public static Ref currency(String code, String field) { return new Ref(Owner.REFERENCE, "CURRENCY", code, field); }
        public static Ref paymentTerm(String code, String field) { return new Ref(Owner.REFERENCE, "PAYMENT_TERM", code, field); }
        public static Ref incoterm(String code, String field) { return new Ref(Owner.REFERENCE, "INCOTERM", code, field); }
        public static Ref taxClassification(String code, String field) { return new Ref(Owner.REFERENCE, "TAX_CLASSIFICATION", code, field); }
        public static Ref reasonCode(String code, String field) { return new Ref(Owner.REFERENCE, "REASON_CODE", code, field); }
        public static Ref facility(String code, String field) { return new Ref(Owner.ENTERPRISE, "FACILITY", code, field); }
        public static Ref legalEntity(String code, String field) { return new Ref(Owner.ENTERPRISE, "LEGAL_ENTITY", code, field); }
    }

    private final ScmCarrierProperties.Remote config;
    private final RestClient http;
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public OwnerServices(ScmCarrierProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): countries, currencies and facilities are stored unchecked");
        }
    }

    public boolean enabled() {
        return config.validationEnabled();
    }

    /** Throws 422 INVALID_REFERENCE naming every bad code, or 503 when an owner cannot answer. */
    public void requireActive(String tenantId, List<Ref> refs) {
        if (!config.validationEnabled()) {
            return;
        }
        List<String> problems = new ArrayList<>();
        for (Owner owner : Owner.values()) {
            List<Ref> todo = refs.stream().filter(r -> r.owner() == owner && r.code() != null && !r.code().isBlank()).toList();
            if (!todo.isEmpty()) {
                problems.addAll(check(owner, tenantId, todo));
            }
        }
        if (!problems.isEmpty()) {
            throw new ApiException.BusinessRule("INVALID_REFERENCE", String.join("; ", problems));
        }
    }

    /** Where a facility of the tenant is, as COUNTRY:POSTALCODE of its PHYSICAL address; 422 when it is unknown, not ACTIVE or has none, 503 when nobody can say. */
    public String facilityLocation(String tenantId, String code, String field) {
        if (code.isEmpty() || !code.matches("[A-Z0-9][A-Z0-9._-]{0,63}")) {
            throw new ApiException.BadRequest("INVALID_LOCATION", field + " must be FACILITY:CODE, e.g. FACILITY:DC-CHI");
        }
        if (!config.validationEnabled()) {
            throw unavailable(Owner.ENTERPRISE, "remote calls are switched off (scm.remote.validation-enabled=false)");
        }
        requireActive(tenantId, List.of(Ref.facility(code, field)));
        JsonNode f;
        try {
            f = profile(tenantId, code, false);
        } catch (RestClientResponseException e) {
            throw unavailable(Owner.ENTERPRISE, "enterprise-service answered " + e.getStatusCode().value());
        } catch (RestClientException e) {
            throw unavailable(Owner.ENTERPRISE, "enterprise-service cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
        }
        for (JsonNode a : f.path("addresses")) {
            if ("PHYSICAL".equals(a.path("addressType").asString("")) && "ACTIVE".equals(a.path("status").asString("")) && !a.path("postalCode").asString("").isBlank()) {
                return a.path("countryCode").asString("") + ":" + a.path("postalCode").asString("");
            }
        }
        throw new ApiException.BusinessRule("FACILITY_WITHOUT_ADDRESS", field + ": facility " + code + " has no ACTIVE physical address with a postal code in enterprise data");
    }

    private JsonNode profile(String tenantId, String code, boolean freshToken) {
        try {
            return http.get().uri(URI.create(base(Owner.ENTERPRISE) + "/api/v1/facilities/" + code + "/profile"))
                    .header("Authorization", "Bearer " + token(Owner.ENTERPRISE, freshToken)).header("X-Tenant-Id", tenantId)
                    .header(CorrelationIdFilter.HEADER, Objects.requireNonNullElseGet(CorrelationIdFilter.current(), () -> UUID.randomUUID().toString()))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 401 && !freshToken) {
                return profile(tenantId, code, true);
            }
            throw e;
        }
    }

    /** Names of ACTIVE codes, for display (empty map when a code is unknown or the owner is down: display only). */
    public Map<String, String> names(String tenantId, List<Ref> refs) {
        Map<String, String> names = new LinkedHashMap<>();
        if (!config.validationEnabled()) {
            return names;
        }
        for (Owner owner : Owner.values()) {
            List<Ref> todo = refs.stream().filter(r -> r.owner() == owner && r.code() != null && !r.code().isBlank()).distinct().toList();
            if (todo.isEmpty()) {
                continue;
            }
            try {
                JsonNode results = validate(owner, tenantId, todo).path("results");
                for (int i = 0; i < todo.size() && i < results.size(); i++) {
                    if (results.get(i).path("valid").asBoolean(false)) {
                        names.put(todo.get(i).type() + ":" + todo.get(i).code(), results.get(i).path("name").asString(null));
                    }
                }
            } catch (ApiException e) {
                log.debug("Names from {} not available: {}", owner.service, e.getMessage());
            }
        }
        return names;
    }

    private List<String> check(Owner owner, String tenantId, List<Ref> todo) {
        JsonNode results = validate(owner, tenantId, todo).path("results");
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < todo.size() && i < results.size(); i++) {
            JsonNode v = results.get(i);
            if (!v.path("valid").asBoolean(false)) {
                Ref r = todo.get(i);
                String reason = v.path("reason").asString("INVALID");
                problems.add(r.field() + ": " + r.type().toLowerCase().replace('_', ' ') + " '" + r.code() + "' "
                        + switch (reason) {
                            case "NOT_FOUND" -> "does not exist in " + owner.words;
                            case "NOT_ACTIVE" -> "is " + v.path("status").asString("not active") + " in " + owner.words;
                            default -> "is not valid (" + reason + ")";
                        });
            }
        }
        return problems;
    }

    private JsonNode validate(Owner owner, String tenantId, List<Ref> todo) {
        List<Map<String, String>> items = todo.stream().map(r -> Map.of("type", r.type(), "code", r.code())).toList();
        try {
            return call(owner, tenantId, items, false);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 401) {
                try {
                    return call(owner, tenantId, items, true);
                } catch (RestClientResponseException again) {
                    throw unavailable(owner, owner.service + " answered " + again.getStatusCode().value());
                }
            }
            throw unavailable(owner, owner.service + " answered " + e.getStatusCode().value() + ": " + abbreviate(e.getResponseBodyAsString()));
        }
    }

    private JsonNode call(Owner owner, String tenantId, List<Map<String, String>> items, boolean freshToken) {
        String base = base(owner);
        try {
            return http.post().uri(URI.create(base + "/api/v1/validate"))
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + token(owner, freshToken))
                    .header("X-Tenant-Id", tenantId)
                    .header(CorrelationIdFilter.HEADER, Objects.requireNonNullElseGet(CorrelationIdFilter.current(), () -> UUID.randomUUID().toString()))
                    .body(Map.of("references", items))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw e;
        } catch (RestClientException e) {
            throw unavailable(owner, owner.service + " at " + base + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
        }
    }

    private String base(Owner owner) {
        return switch (owner) {
            case REFERENCE -> config.referenceUrl();
            case ENTERPRISE -> config.enterpriseUrl();
        };
    }


    private synchronized String token(Owner owner, boolean fresh) {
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
            throw unavailable(owner, "no service token from Keycloak for " + config.clientId() + " (" + e.getMessage() + ")");
        }
    }

    private static ApiException unavailable(Owner owner, String why) {
        log.warn("Validation with {} failed: {}", owner.service, why);
        return new ApiException.Unavailable(owner.name() + "_SERVICE_UNAVAILABLE",
                "Codes cannot be checked against " + owner.words + " right now, so nothing was saved: " + why);
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("referenceUrl", config.referenceUrl());
        m.put("enterpriseUrl", config.enterpriseUrl());
        m.put("clientId", config.clientId());
        return m;
    }
}
