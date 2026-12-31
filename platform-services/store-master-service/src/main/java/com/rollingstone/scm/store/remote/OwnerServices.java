package com.rollingstone.scm.store.remote;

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

import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.common.web.CorrelationIdFilter;
import com.rollingstone.scm.store.config.ScmStoreProperties;

/**
 * Asks the services that own a code whether it exists and is ACTIVE in the tenant, before a store record stores it:
 * <ul>
 *   <li>reference-data-service: countries (the country a store serves postal codes in);</li>
 *   <li>enterprise-service: facilities (the STORE facility a store is, the DCs that supply it) and organizations
 *       (who runs the store); a facility's type and time zone;</li>
 *   <li>item-service: items and assortments (what a store carries), and an item's packaging levels.</li>
 * </ul>
 * All answer {@code POST /api/v1/validate} with {@code X-Tenant-Id}. The call is made as this service (OAuth2 client
 * credentials of {@code scm-store-master-service}; one token carries the three audiences and the role platform-support,
 * which lets it read any tenant there). The user's own token is never forwarded.
 *
 * <p>Fail closed: when an owner cannot answer, the change is refused with 503 (REFERENCE_SERVICE_UNAVAILABLE,
 * ENTERPRISE_SERVICE_UNAVAILABLE or ITEM_SERVICE_UNAVAILABLE) instead of storing a code nobody checked. Locally the checks can be switched off
 * with {@code scm.remote.validation-enabled=false}.
 */
@Component
public class OwnerServices {

    private static final Logger log = LoggerFactory.getLogger(OwnerServices.class);

    /** Which service owns a type of code. */
    public enum Owner {
        REFERENCE("reference-data-service", "reference data"),
        ENTERPRISE("enterprise-service", "enterprise data"),
        ITEM("item-service", "the item master");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** One code to check, its type in the owner's catalog (UNIT_OF_MEASURE, FACILITY ...) and the request field it came from. */
    public record Ref(Owner owner, String type, String code, String field) {

        public static Ref country(String code, String field) { return new Ref(Owner.REFERENCE, "COUNTRY", code, field); }
        public static Ref facility(String code, String field) { return new Ref(Owner.ENTERPRISE, "FACILITY", code, field); }
        public static Ref organization(String code, String field) { return new Ref(Owner.ENTERPRISE, "ORGANIZATION", code, field); }
        public static Ref item(String code, String field) { return new Ref(Owner.ITEM, "ITEM", code, field); }
        public static Ref assortment(String code, String field) { return new Ref(Owner.ITEM, "ASSORTMENT", code, field); }
    }

    private final ScmStoreProperties.Remote config;
    private final RestClient http;
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public OwnerServices(ScmStoreProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): countries, facilities, organizations, items and assortments are stored unchecked");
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
            case ITEM -> config.itemUrl();
        };
    }

    /**
     * An item as item-service describes it: its base unit, the base quantity of each ACTIVE packaging (by package code)
     * and of each level (EACH, INNER, CASE, PALLET; the first ACTIVE packaging of a level).
     */
    public record ItemUnits(String itemCode, String baseUomCode, Map<String, java.math.BigDecimal> activePackaging,
                            Map<String, java.math.BigDecimal> levels) {

        public java.util.Optional<java.math.BigDecimal> casePack() {
            return java.util.Optional.ofNullable(levels.get("CASE"));
        }
    }

    /** A facility as enterprise-service describes it. */
    public record FacilityInfo(String code, String name, String facilityTypeCode, String timeZone, String status) {
    }

    /**
     * The base unit and ACTIVE packaging levels of an item (GET /items/{code}/profile on item-service), so an order
     * multiple can be checked against the case pack. Empty when validation is off. Fail closed like the code checks.
     */
    public java.util.Optional<ItemUnits> itemUnits(String tenantId, String itemCode) {
        if (!config.validationEnabled()) {
            return java.util.Optional.empty();
        }
        JsonNode p = get(Owner.ITEM, tenantId, "/api/v1/items/" + enc(itemCode) + "/profile");
        Map<String, java.math.BigDecimal> packs = new LinkedHashMap<>();
        Map<String, java.math.BigDecimal> levels = new LinkedHashMap<>();
        for (JsonNode pk : p.path("packaging")) {
            if ("ACTIVE".equals(pk.path("status").asString(""))) {
                packs.put(pk.path("packageCode").asString(), pk.path("baseQuantity").decimalValue());
                levels.putIfAbsent(pk.path("packageLevel").asString(""), pk.path("baseQuantity").decimalValue());
            }
        }
        return java.util.Optional.of(new ItemUnits(p.path("code").asString(itemCode), p.path("baseUomCode").asString(null), packs, levels));
    }

    /**
     * A facility's type and time zone (GET /facilities/{code} on enterprise-service), to check that a store stands on a
     * STORE facility in the same time zone. Call after {@link #requireActive} confirmed it exists. Empty when validation
     * is off. Fail closed.
     */
    public java.util.Optional<FacilityInfo> facility(String tenantId, String facilityCode) {
        if (!config.validationEnabled()) {
            return java.util.Optional.empty();
        }
        JsonNode f = get(Owner.ENTERPRISE, tenantId, "/api/v1/facilities/" + enc(facilityCode));
        return java.util.Optional.of(new FacilityInfo(f.path("code").asString(facilityCode), f.path("name").asString(null),
                f.path("facilityTypeCode").asString(null), f.path("timeZone").asString(null), f.path("status").asString(null)));
    }

    private JsonNode get(Owner owner, String tenantId, String path) {
        for (int attempt = 0; ; attempt++) {
            try {
                return http.get().uri(URI.create(base(owner) + path))
                        .header("Authorization", "Bearer " + token(owner, attempt > 0))
                        .header("X-Tenant-Id", tenantId)
                        .header(CorrelationIdFilter.HEADER, Objects.requireNonNullElseGet(CorrelationIdFilter.current(), () -> UUID.randomUUID().toString()))
                        .retrieve().body(JsonNode.class);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == 401 && attempt == 0) {
                    continue;
                }
                throw unavailable(owner, owner.service + " answered " + e.getStatusCode().value() + " to GET " + path);
            } catch (RestClientException e) {
                throw unavailable(owner, owner.service + " at " + base(owner) + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
            }
        }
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
        m.put("itemUrl", config.itemUrl());
        m.put("clientId", config.clientId());
        return m;
    }

    /** A name as part of a path or query: a scanned barcode may hold a space, a slash or an accent. */
    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
