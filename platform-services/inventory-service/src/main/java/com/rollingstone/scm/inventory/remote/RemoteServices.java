package com.rollingstone.scm.inventory.remote;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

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

import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.web.CorrelationIdFilter;
import com.rollingstone.scm.inventory.config.ScmInventoryProperties;

/**
 * Asks the services that own a code before inventory stores it:
 * <ul>
 *   <li>reference-data-service: countries (a lot's country of origin);</li>
 *   <li>enterprise-service: facilities (where stock is) and legal entities (who owns it);</li>
 *   <li>item-service: items - and their base unit and whether they are lot or serial controlled;</li>
 *   <li>warehouse-config-service: locations by barcode - in which warehouse (and so facility) they are, whether they
 *       can be used now, and whether they take mixed items or lots.</li>
 * </ul>
 * Calls are made as this service (OAuth2 client credentials of {@code scm-inventory-service}; one token carries the
 * four audiences and the role platform-support, which lets it read any tenant there). The user's token is never
 * forwarded.
 *
 * <p>Fail closed: when an owner cannot answer, the command is refused with 503 ({OWNER}_SERVICE_UNAVAILABLE) instead
 * of moving stock nobody checked. Item answers are cached for a minute and warehouse-to-facility answers for five
 * (they rarely change); locations are asked every time, because a location can be blocked at any moment. Locally the
 * checks can be switched off with {@code scm.remote.validation-enabled=false}: then items count as neither lot nor
 * serial controlled and locations as usable.</p>
 */
@Component
public class RemoteServices {

    private static final Logger log = LoggerFactory.getLogger(RemoteServices.class);
    private static final Duration ITEM_TTL = Duration.ofSeconds(60);
    private static final Duration WAREHOUSE_TTL = Duration.ofMinutes(5);

    /** Which service owns a type of code. */
    public enum Owner {
        REFERENCE("reference-data-service", "reference data"),
        ENTERPRISE("enterprise-service", "enterprise data"),
        ITEM("item-service", "the item master"),
        WAREHOUSE("warehouse-config-service", "the warehouse configuration");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** One code to check, its type in the owner's catalog and the request field it came from. */
    public record Ref(Owner owner, String type, String code, String field) {

        public static Ref country(String code, String field) { return new Ref(Owner.REFERENCE, "COUNTRY", code, field); }
        public static Ref facility(String code, String field) { return new Ref(Owner.ENTERPRISE, "FACILITY", code, field); }
        public static Ref legalEntity(String code, String field) { return new Ref(Owner.ENTERPRISE, "LEGAL_ENTITY", code, field); }
        public static Ref item(String code, String field) { return new Ref(Owner.ITEM, "ITEM", code, field); }
    }

    /** What inventory needs to know about an item. {@code known} = false when validation is off (nothing checked). */
    public record ItemInfo(String code, String name, String baseUom, boolean lotControlled, boolean serialControlled,
                           String rotationMethod, Integer shelfLifeDays, Integer minRemainingDays, boolean known) {
    }

    /** A location as warehouse-config-service describes it for a scanner. */
    public record LocationInfo(String barcode, String address, String warehouseCode, String facilityCode, boolean usable,
                               String reason, boolean pickable, boolean reservable, boolean mixedItemAllowed, boolean mixedLotAllowed,
                               boolean known) {

        static LocationInfo unchecked(String barcode) {
            return new LocationInfo(barcode, barcode, null, null, true, null, true, true, true, true, false);
        }
    }

    private record Cached<T>(T value, Instant until) {
    }

    private final ScmInventoryProperties.Remote config;
    private final RestClient http;
    private final Map<String, Cached<ItemInfo>> items = new ConcurrentHashMap<>();
    private final Map<String, Cached<String>> warehouseFacility = new ConcurrentHashMap<>();
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public RemoteServices(ScmInventoryProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): facilities, owners, items and locations are used unchecked");
        }
    }

    public boolean enabled() {
        return config.validationEnabled();
    }

    // ------------------------------------------------------------------ codes

    /** Throws 422 INVALID_REFERENCE naming every bad code, or 503 when an owner cannot answer. */
    public void requireActive(String tenantId, List<Ref> refs) {
        if (!config.validationEnabled()) {
            return;
        }
        List<String> problems = new ArrayList<>();
        for (Owner owner : List.of(Owner.REFERENCE, Owner.ENTERPRISE, Owner.ITEM)) {
            List<Ref> todo = refs.stream().filter(r -> r.owner() == owner && r.code() != null && !r.code().isBlank()).distinct().toList();
            if (!todo.isEmpty()) {
                problems.addAll(check(owner, tenantId, todo));
            }
        }
        if (!problems.isEmpty()) {
            throw new ApiException.BusinessRule("INVALID_REFERENCE", String.join("; ", problems));
        }
    }

    private List<String> check(Owner owner, String tenantId, List<Ref> todo) {
        List<Map<String, String>> body = todo.stream().map(r -> Map.of("type", r.type(), "code", r.code())).toList();
        JsonNode results = send(owner, tenantId, "/api/v1/validate", Map.of("references", body)).path("results");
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

    // ------------------------------------------------------------------ items

    /**
     * The item's base unit and controls (GET /items/{code} on item-service). 422 UNKNOWN_ITEM / ITEM_NOT_ACTIVE when
     * it cannot hold stock. When validation is off: an unchecked item that is neither lot nor serial controlled.
     */
    public ItemInfo item(String tenantId, String itemCode) {
        return item(tenantId, itemCode, false);
    }

    /** {@code anyStatus}: also an item that left the range - customers still send back what they bought. */
    public ItemInfo item(String tenantId, String itemCode, boolean anyStatus) {
        if (!config.validationEnabled()) {
            return new ItemInfo(itemCode, null, null, false, false, null, null, null, false);
        }
        String key = tenantId + "|" + itemCode;
        Cached<ItemInfo> c = items.get(key);
        if (c != null && Instant.now().isBefore(c.until())) {
            return c.value();
        }
        JsonNode i = getOrNull(Owner.ITEM, tenantId, "/api/v1/items/" + enc(itemCode));
        if (i == null) {
            throw new ApiException.BusinessRule("UNKNOWN_ITEM", "itemCode: item '" + itemCode + "' does not exist in the item master");
        }
        String status = i.path("status").asString("");
        if (!"ACTIVE".equals(status) && !anyStatus) {
            throw new ApiException.BusinessRule("ITEM_NOT_ACTIVE", "itemCode: item '" + itemCode + "' is " + status + " in the item master");
        }
        ItemInfo info = new ItemInfo(i.path("code").asString(itemCode), i.path("name").asString(null), i.path("baseUomCode").asString(null),
                i.path("lotControlled").asBoolean(false), i.path("serialControlled").asBoolean(false),
                i.path("rotationMethod").asString(null), i.path("shelfLifeDays").isNumber() ? i.path("shelfLifeDays").asInt() : null,
                i.path("minRemainingDays").isNumber() ? i.path("minRemainingDays").asInt() : null, true);
        if (!"ACTIVE".equals(status)) {
            return info; // not remembered: everybody else must still be refused
        }
        items.put(key, new Cached<>(info, Instant.now().plus(ITEM_TTL)));
        return info;
    }

    // ------------------------------------------------------------------ locations

    /**
     * A location by its barcode (GET /locations/by-barcode/{barcode} on warehouse-config-service), checked to be in
     * {@code facilityCode}. With {@code requireUsable} a location that is not ACTIVE and OPEN (blocked, in maintenance)
     * is refused: stock may not be put there. Counting does not require it - blocked locations are counted too.
     */
    public LocationInfo location(String tenantId, String facilityCode, String barcode, boolean requireUsable, String field) {
        if (!config.validationEnabled()) {
            return LocationInfo.unchecked(barcode);
        }
        JsonNode l = getOrNull(Owner.WAREHOUSE, tenantId, "/api/v1/locations/by-barcode/" + enc(barcode));
        if (l == null) {
            throw new ApiException.BusinessRule("UNKNOWN_LOCATION", field + ": there is no location with barcode '" + barcode
                    + "' in the warehouse configuration");
        }
        String address = l.path("address").asString(barcode);
        String warehouse = address.contains("/") ? address.substring(0, address.indexOf('/')) : null;
        String facility = warehouse == null ? null : warehouseFacility(tenantId, warehouse);
        if (facility != null && !facility.equals(facilityCode)) {
            throw new ApiException.BusinessRule("LOCATION_NOT_IN_FACILITY", field + ": location " + barcode + " (" + address
                    + ") is in facility " + facility + ", not " + facilityCode);
        }
        boolean usable = l.path("usable").asBoolean(false);
        String reason = l.path("reason").asString(null);
        if (requireUsable && !usable) {
            throw new ApiException.BusinessRule("LOCATION_NOT_USABLE", field + ": location " + barcode + " cannot take stock now ("
                    + (reason == null ? "not usable" : reason) + ")");
        }
        return new LocationInfo(barcode, address, warehouse, facility, usable, reason, l.path("pickable").asBoolean(true),
                l.path("reservable").asBoolean(true), l.path("mixedItemAllowed").asBoolean(true), l.path("mixedLotAllowed").asBoolean(true), true);
    }

    private String warehouseFacility(String tenantId, String warehouseCode) {
        String key = tenantId + "|" + warehouseCode;
        Cached<String> c = warehouseFacility.get(key);
        if (c != null && Instant.now().isBefore(c.until())) {
            return c.value();
        }
        JsonNode w = getOrNull(Owner.WAREHOUSE, tenantId, "/api/v1/warehouses/" + enc(warehouseCode));
        String facility = w == null ? null : w.path("facilityCode").asString(null);
        if (facility != null) {
            warehouseFacility.put(key, new Cached<>(facility, Instant.now().plus(WAREHOUSE_TTL)));
        }
        return facility;
    }

    // ------------------------------------------------------------------ http

    private JsonNode send(Owner owner, String tenantId, String path, Object body) {
        for (int attempt = 0; ; attempt++) {
            try {
                return http.post().uri(URI.create(base(owner) + path)).contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + token(owner, attempt > 0))
                        .header("X-Tenant-Id", tenantId)
                        .header(CorrelationIdFilter.HEADER, correlation())
                        .body(body).retrieve().body(JsonNode.class);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == 401 && attempt == 0) {
                    continue;
                }
                throw unavailable(owner, owner.service + " answered " + e.getStatusCode().value() + ": " + abbreviate(e.getResponseBodyAsString()));
            } catch (RestClientException e) {
                throw unavailable(owner, owner.service + " at " + base(owner) + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
            }
        }
    }

    /** GET; null for 404 (the code does not exist), 503 for anything else that is not an answer. */
    private JsonNode getOrNull(Owner owner, String tenantId, String path) {
        for (int attempt = 0; ; attempt++) {
            try {
                return http.get().uri(URI.create(base(owner) + path))
                        .header("Authorization", "Bearer " + token(owner, attempt > 0))
                        .header("X-Tenant-Id", tenantId)
                        .header(CorrelationIdFilter.HEADER, correlation())
                        .retrieve().body(JsonNode.class);
            } catch (RestClientResponseException e) {
                int s = e.getStatusCode().value();
                if (s == 404 || s == 400) { // 400: a name the owner cannot even have
                    return null;
                }
                if (s == 401 && attempt == 0) {
                    continue;
                }
                throw unavailable(owner, owner.service + " answered " + s + " to GET " + path);
            } catch (RestClientException e) {
                throw unavailable(owner, owner.service + " at " + base(owner) + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
            }
        }
    }

    private String base(Owner owner) {
        return switch (owner) {
            case REFERENCE -> config.referenceUrl();
            case ENTERPRISE -> config.enterpriseUrl();
            case ITEM -> config.itemUrl();
            case WAREHOUSE -> config.warehouseUrl();
        };
    }

    private static String correlation() {
        return Objects.requireNonNullElseGet(CorrelationIdFilter.current(), () -> UUID.randomUUID().toString());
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
        log.warn("Call to {} failed: {}", owner.service, why);
        return new ApiException.Unavailable(owner.name() + "_SERVICE_UNAVAILABLE",
                "Codes cannot be checked against " + owner.words + " right now, so nothing was changed: " + why);
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    /** Clears the item and warehouse caches (tests, or after a master data fix that must apply at once). */
    public void clearCaches() {
        items.clear();
        warehouseFacility.clear();
    }

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("referenceUrl", config.referenceUrl());
        m.put("enterpriseUrl", config.enterpriseUrl());
        m.put("itemUrl", config.itemUrl());
        m.put("warehouseUrl", config.warehouseUrl());
        m.put("clientId", config.clientId());
        return m;
    }

    /** A name as part of a path or query: a scanned barcode may hold a space, a slash or an accent. */
    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
