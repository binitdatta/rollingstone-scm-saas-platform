package com.rollingstone.scm.inbound.remote;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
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

import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.common.web.CorrelationIdFilter;
import com.rollingstone.scm.inbound.config.ScmInboundProperties;

/**
 * Every call inbound-service makes to another service, with its own client-credentials token (client
 * scm-inbound-service; realm roles platform-support to read any tenant, scm-integration to record receipts and
 * putaway moves for the tenant named in {@code X-Tenant-Id}).
 *
 * <ul>
 *   <li>Reads (facilities, locations, purchase orders) fail closed: 503 when the owner cannot answer, so nothing is
 *       stored on a guess.</li>
 *   <li>Commands (receipts, moves) are sent by the dispatcher from the command log; {@link #deliver} never throws but
 *       says whether the target CONFIRMED, REFUSED (a person must look) or should be tried again (RETRY).</li>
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
        INVENTORY("inventory-service", "inventory"),
        PURCHASE_ORDER("purchase-order-service", "purchasing");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** A location as warehouse-config-service describes it for a scanner. */
    public record LocationInfo(String barcode, String address, String warehouseCode, String facilityCode, boolean usable,
                               String reason, boolean known) {
    }

    /** What happened to one command sent to another service. */
    public record Delivery(Outcome outcome, int status, JsonNode body, String error) {
        public enum Outcome { CONFIRMED, REFUSED, RETRY }

        public boolean confirmed() {
            return outcome == Outcome.CONFIRMED;
        }
    }

    private record Cached<T>(T value, Instant until) {
    }

    private final ScmInboundProperties.Remote config;
    private final RestClient http;
    private final Map<String, Cached<String>> warehouseFacility = new ConcurrentHashMap<>();
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public RemoteServices(ScmInboundProperties properties) {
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

    // ------------------------------------------------------------------ facilities and locations

    /** 422 INVALID_REFERENCE when the facility does not exist or is not ACTIVE in enterprise-service. */
    public void requireFacility(String tenantId, String facilityCode, String field) {
        if (!config.validationEnabled()) {
            return;
        }
        JsonNode results = send(Owner.ENTERPRISE, tenantId, "/api/v1/validate",
                Map.of("references", List.of(Map.of("type", "FACILITY", "code", facilityCode)))).path("results");
        JsonNode v = results.path(0);
        if (!v.path("valid").asBoolean(false)) {
            String reason = v.path("reason").asString("INVALID");
            throw new ApiException.BusinessRule("INVALID_REFERENCE", field + ": facility '" + facilityCode + "' "
                    + ("NOT_FOUND".equals(reason) ? "does not exist in enterprise data" : "is " + v.path("status").asString("not active") + " in enterprise data"));
        }
    }

    /**
     * A location by its barcode (GET /locations/by-barcode/{barcode} on warehouse-config-service), checked to be in
     * {@code facilityCode} and, with {@code requireUsable}, able to take stock now (ACTIVE and OPEN).
     */
    public LocationInfo location(String tenantId, String facilityCode, String barcode, boolean requireUsable, String field) {
        if (!config.validationEnabled()) {
            return new LocationInfo(barcode, barcode, null, null, true, null, false);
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
        return new LocationInfo(barcode, address, warehouse, facility, usable, reason, true);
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

    // ------------------------------------------------------------------ purchase orders

    /** The order as purchase-order-service shows it (lines, schedules, tolerances). 422 UNKNOWN_PURCHASE_ORDER if none. */
    public JsonNode purchaseOrder(String tenantId, String poNumber, String field) {
        JsonNode po = getOrNull(Owner.PURCHASE_ORDER, tenantId, "/api/v1/purchase-orders/" + enc(poNumber));
        if (po == null) {
            throw new ApiException.BusinessRule("UNKNOWN_PURCHASE_ORDER", field + ": there is no purchase order " + poNumber);
        }
        return po;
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
                        .header("X-Source-System", "inbound-service")
                        .header(ON_BEHALF_OF, onBehalfOf == null ? "" : onBehalfOf)
                        .header(CorrelationIdFilter.HEADER, correlation())
                        .body(body).retrieve().body(JsonNode.class);
                return new Delivery(Delivery.Outcome.CONFIRMED, 200, answer, null);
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
                return new Delivery(again ? Delivery.Outcome.RETRY : Delivery.Outcome.REFUSED, s, null, why);
            } catch (ApiException e) {
                return new Delivery(Delivery.Outcome.RETRY, 503, null, e.getMessage());
            } catch (RestClientException e) {
                return new Delivery(Delivery.Outcome.RETRY, 503, null, owner.service + " at " + base(owner) + " cannot be reached ("
                        + e.getMostSpecificCause().getMessage() + ")");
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
            case PURCHASE_ORDER -> config.purchaseOrderUrl();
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
        m.put("purchaseOrderUrl", config.purchaseOrderUrl());
        m.put("clientId", config.clientId());
        return m;
    }

    /** A name as part of a path or query: a scanned barcode may hold a space, a slash or an accent. */
    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
