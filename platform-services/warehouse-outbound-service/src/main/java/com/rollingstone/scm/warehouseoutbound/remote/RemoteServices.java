package com.rollingstone.scm.warehouseoutbound.remote;

import java.math.BigDecimal;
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

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.web.CorrelationIdFilter;
import com.rollingstone.scm.warehouseoutbound.config.ScmOutboundProperties;

/**
 * Every call warehouse-outbound-service makes to another service, with its own client-credentials token (client
 * scm-warehouse-outbound-service; realm roles platform-support to read any tenant, scm-integration to issue and release
 * stock in inventory-service for the tenant named in {@code X-Tenant-Id}).
 *
 * <ul>
 *   <li>Reads (facilities, locations, what an allocation holds) fail closed: 503 when the owner cannot answer, so no
 *       pick list is built on a guess.</li>
 *   <li>Commands (issue, release) are sent by the dispatcher from the command log; {@link #deliver} never throws but
 *       says whether inventory CONFIRMED, REFUSED (a person must look) or should be tried again (RETRY).</li>
 * </ul>
 */
@Component
public class RemoteServices {

    private static final Logger log = LoggerFactory.getLogger(RemoteServices.class);
    private static final Duration WAREHOUSE_TTL = Duration.ofMinutes(5);
    public static final String ON_BEHALF_OF = "X-On-Behalf-Of";

    /** Which service a call goes to. */
    public enum Owner {
        ENTERPRISE("enterprise-service", "enterprise data"),
        WAREHOUSE("warehouse-config-service", "the warehouse configuration"),
        INVENTORY("inventory-service", "inventory");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** A location as warehouse-config-service describes it, and the facility its warehouse belongs to. */
    public record LocationInfo(String barcode, String address, String warehouseCode, String facilityCode, boolean usable, String reason,
                               boolean known) {

        static LocationInfo unchecked(String barcode) {
            return new LocationInfo(barcode, barcode, null, null, true, null, false);
        }
    }

    /** A wave template of a warehouse: how many orders and lines one wave may have (null = no limit set). */
    public record WaveTemplateInfo(String code, String warehouseCode, String fulfillmentType, Integer maxOrders, Integer maxOrderLines) {
    }

    /** One reserved stock balance of an allocation: where it is, which lot / LPN, how much is still reserved there, and whether it is kept by serial number. */
    public record Reserved(long balanceId, String locationCode, String lotCode, String lpn, BigDecimal open, boolean serialized) {
    }

    /** What inventory holds for an allocation (GET /allocations/{key}): totals and the balances still reserved. */
    public record AllocationInfo(String allocationKey, long id, String status, String facilityCode, String ownerCode, String itemCode,
                                 BigDecimal reserved, BigDecimal issued, BigDecimal released, BigDecimal open, List<Reserved> balances) {
    }

    /** What happened to one command sent to another service. */
    public record Delivery(Outcome outcome, int status, JsonNode body, String error, String errorCode) {
        public enum Outcome { CONFIRMED, REFUSED, RETRY }

        public boolean confirmed() {
            return outcome == Outcome.CONFIRMED;
        }
    }

    private record Cached<T>(T value, Instant until) {
    }

    private final ScmOutboundProperties.Remote config;
    private final RestClient http;
    private final Map<String, Cached<String>> warehouseFacility = new ConcurrentHashMap<>();
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public RemoteServices(ScmOutboundProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): facilities and locations are used unchecked");
        }
    }

    public boolean enabled() {
        return config.validationEnabled();
    }

    // ------------------------------------------------------------------ facilities

    /** 422 INVALID_REFERENCE when the facility does not exist or is not ACTIVE in enterprise-service; 503 when it cannot say. */
    public void requireFacility(String tenantId, String facilityCode, String field) {
        if (!config.validationEnabled() || facilityCode == null) {
            return;
        }
        JsonNode results = send(Owner.ENTERPRISE, tenantId, "/api/v1/validate",
                Map.of("references", List.of(Map.of("type", "FACILITY", "code", facilityCode)))).path("results");
        JsonNode v = results.size() > 0 ? results.get(0) : null;
        if (v == null || !v.path("valid").asBoolean(false)) {
            String reason = v == null ? "INVALID" : v.path("reason").asString("INVALID");
            throw new ApiException.BusinessRule("INVALID_REFERENCE", field + ": facility '" + facilityCode + "' " + switch (reason) {
                case "NOT_FOUND" -> "does not exist in enterprise data";
                case "NOT_ACTIVE" -> "is " + v.path("status").asString("not active") + " in enterprise data";
                default -> "is not valid (" + reason + ")";
            });
        }
    }

    // ------------------------------------------------------------------ locations

    /**
     * A location by its barcode (GET /locations/by-barcode/{barcode} on warehouse-config-service), checked to be in
     * {@code facilityCode} (null = any facility) and usable (ACTIVE and OPEN: a blocked staging lane takes nothing).
     * 422 UNKNOWN_LOCATION, LOCATION_NOT_IN_FACILITY or LOCATION_NOT_USABLE.
     */
    public LocationInfo location(String tenantId, String facilityCode, String barcode, String field) {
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
        if (facilityCode != null && facility != null && !facility.equals(facilityCode)) {
            throw new ApiException.BusinessRule("LOCATION_NOT_IN_FACILITY", field + ": location " + barcode + " (" + address
                    + ") is in facility " + facility + ", not " + facilityCode);
        }
        boolean usable = l.path("usable").asBoolean(false);
        String reason = l.path("reason").asString(null);
        if (!usable) {
            throw new ApiException.BusinessRule("LOCATION_NOT_USABLE", field + ": location " + barcode + " cannot be used now ("
                    + (reason == null ? "not usable" : reason) + ")");
        }
        return new LocationInfo(barcode, address, warehouse, facility, true, reason, true);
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

    /** The ACTIVE wave templates of the warehouses in a facility; empty when there are none (or validation is off). */
    public List<WaveTemplateInfo> waveTemplates(String tenantId, String facilityCode) {
        if (!config.validationEnabled()) {
            return List.of();
        }
        List<WaveTemplateInfo> out = new ArrayList<>();
        for (int page = 0; ; page++) {
            JsonNode a = getOrNull(Owner.WAREHOUSE, tenantId, "/api/v1/wave-templates?status=ACTIVE&size=100&page=" + page);
            if (a == null) {
                return out;
            }
            for (JsonNode t : a.path("content")) {
                String warehouse = t.path("warehouseCode").asString(null);
                if (warehouse != null && facilityCode.equals(warehouseFacility(tenantId, warehouse))) {
                    out.add(new WaveTemplateInfo(t.path("code").asString(null), warehouse, t.path("fulfillmentType").asString("MIXED"),
                            t.path("maxOrders").isNumber() ? t.path("maxOrders").asInt() : null,
                            t.path("maxOrderLines").isNumber() ? t.path("maxOrderLines").asInt() : null));
                }
            }
            if (page + 1 >= a.path("totalPages").asInt(1)) {
                return out;
            }
        }
    }

    // ------------------------------------------------------------------ inventory (read)

    /**
     * What inventory holds for an allocation: GET /api/v1/allocations/{key}. 422 UNKNOWN_ALLOCATION when inventory has
     * no such allocation; 503 when it cannot answer.
     */
    public AllocationInfo allocation(String tenantId, String allocationKey) {
        JsonNode a = getOrNull(Owner.INVENTORY, tenantId, "/api/v1/allocations/" + enc(allocationKey));
        if (a == null) {
            throw new ApiException.BusinessRule("UNKNOWN_ALLOCATION", "Inventory has no allocation " + allocationKey);
        }
        return allocationInfo(a);
    }

    /** The serial numbers in stock on a balance now: GET /api/v1/stock-balances/{id}. 503 when inventory cannot answer. */
    public List<String> serialsOn(String tenantId, long balanceId) {
        JsonNode b = getOrNull(Owner.INVENTORY, tenantId, "/api/v1/stock-balances/" + balanceId);
        List<String> out = new ArrayList<>();
        if (b != null) {
            b.path("serialNumbers").forEach(s -> out.add(s.asString()));
        }
        return out;
    }

    /** Reads inventory's allocation view (the answer to GET, issue and release alike). */
    public static AllocationInfo allocationInfo(JsonNode a) {
        List<Reserved> balances = new ArrayList<>();
        for (JsonNode line : a.path("lines")) {
            BigDecimal open = dec(line.path("open"));
            JsonNode b = line.path("balance");
            if (open == null || open.signum() <= 0 || !b.path("id").isNumber()) {
                continue;
            }
            balances.add(new Reserved(b.path("id").asLong(), text(b, "locationCode", "location"), text(b, "lotCode", "lot"),
                    text(b, "lpn", "huCode"), open, line.path("serialized").asBoolean(false)));
        }
        return new AllocationInfo(a.path("allocationKey").asString(null), a.path("id").asLong(0), a.path("status").asString(null),
                a.path("facilityCode").asString(null), a.path("ownerCode").asString(null), a.path("itemCode").asString(null),
                zero(dec(a.path("reserved"))), zero(dec(a.path("issued"))), zero(dec(a.path("released"))), zero(dec(a.path("open"))), balances);
    }

    // ------------------------------------------------------------------ commands

    /**
     * POSTs one command from the command log. {@code idempotencyKey} is the command's own id, so sending it again
     * after a lost answer is counted once by the target. Never throws.
     */
    public Delivery deliver(Owner owner, String tenantId, String path, Object body, String idempotencyKey, String onBehalfOf) {
        for (int attempt = 0; ; attempt++) {
            try {
                JsonNode answer = http.post().uri(URI.create(base(owner) + path)).contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer " + token(owner, attempt > 0))
                        .header("X-Tenant-Id", tenantId)
                        .header("Idempotency-Key", idempotencyKey)
                        .header("X-Source-System", "warehouse-outbound-service")
                        .header(ON_BEHALF_OF, onBehalfOf == null ? "" : onBehalfOf)
                        .header(CorrelationIdFilter.HEADER, correlation())
                        .body(body).retrieve().body(JsonNode.class);
                return new Delivery(Delivery.Outcome.CONFIRMED, 200, answer, null, null);
            } catch (RestClientResponseException e) {
                int s = e.getStatusCode().value();
                if (s == 401 && attempt == 0) {
                    continue;
                }
                String why = owner.service + " answered " + s + ": " + abbreviate(e.getResponseBodyAsString());
                // 408 / 425 / 429 / 5xx: try again later; anything else is a refusal a person has to look at
                // 409 REQUEST_IN_PROGRESS: the target is still working on this Idempotency-Key (another send of it)
                boolean again = s == 408 || s == 425 || s == 429 || s >= 500
                        || s == 409 && e.getResponseBodyAsString().contains("\"REQUEST_IN_PROGRESS\"");
                log.warn("{} {} {}", again ? "Will retry" : "Refused:", path, why);
                return new Delivery(again ? Delivery.Outcome.RETRY : Delivery.Outcome.REFUSED, s, null, why, errorCode(e.getResponseBodyAsString()));
            } catch (ApiException e) {
                return new Delivery(Delivery.Outcome.RETRY, 503, null, e.getMessage(), null);
            } catch (RestClientException e) {
                return new Delivery(Delivery.Outcome.RETRY, 503, null, owner.service + " at " + base(owner) + " cannot be reached ("
                        + e.getMostSpecificCause().getMessage() + ")", null);
            }
        }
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

    /** GET; null when there is no such record, 503 for anything else that is not an answer. */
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
            case ENTERPRISE -> config.enterpriseUrl();
            case WAREHOUSE -> config.warehouseUrl();
            case INVENTORY -> config.inventoryUrl();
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
                "This needs " + owner.words + " and it cannot answer right now, so nothing was changed: " + why);
    }

    private static final java.util.regex.Pattern ERROR_CODE = java.util.regex.Pattern.compile("\"errorCode\"\\s*:\\s*\"([A-Z0-9_]+)\"");

    /** The errorCode of a problem+json answer, read from the whole body (the logged text is cut at 600 characters). */
    static String errorCode(String body) {
        java.util.regex.Matcher m = body == null ? null : ERROR_CODE.matcher(body);
        return m != null && m.find() ? m.group(1) : null;
    }

    private static String text(JsonNode n, String first, String second) {
        JsonNode v = n.path(first);
        if (v.isMissingNode() || v.isNull()) {
            v = n.path(second);
        }
        return v.isMissingNode() || v.isNull() || v.asString("").isBlank() ? null : v.asString();
    }

    public static BigDecimal dec(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return null;
        }
        if (n.isNumber()) {
            return n.decimalValue();
        }
        try {
            return new BigDecimal(n.asString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal zero(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 600 ? s.substring(0, 600) + "..." : s;
    }

    public void clearCaches() {
        warehouseFacility.clear();
    }

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("enterpriseUrl", config.enterpriseUrl());
        m.put("warehouseUrl", config.warehouseUrl());
        m.put("inventoryUrl", config.inventoryUrl());
        m.put("clientId", config.clientId());
        return m;
    }

    /** A name as part of a path or query: a scanned barcode may hold a space, a slash or an accent. */
    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
