package com.rollingstone.scm.ordermanagement.remote;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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

import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.web.CorrelationIdFilter;
import com.rollingstone.scm.ordermanagement.config.ScmOrderProperties;

/**
 * Every call order-management-service makes to another service, with its own client-credentials token (client
 * scm-order-management-service; realm roles platform-support to read any tenant, scm-integration to reserve, release
 * and issue stock in inventory-service for the tenant named in {@code X-Tenant-Id}).
 *
 * <ul>
 *   <li>Reads (currencies, legal entities, facilities, items, customer accounts) fail closed: 503 when the owner
 *       cannot answer, so nothing is stored on a guess.</li>
 *   <li>Commands (allocate, release, issue) are sent by the dispatcher from the command log; {@link #deliver} never
 *       throws but says whether inventory CONFIRMED, REFUSED (a person must look) or should be tried again (RETRY).</li>
 * </ul>
 */
@Component
public class RemoteServices {

    private static final Logger log = LoggerFactory.getLogger(RemoteServices.class);
    private static final Duration ITEM_TTL = Duration.ofMinutes(1);
    public static final String ON_BEHALF_OF = "X-On-Behalf-Of";

    /** Which service a call goes to. */
    public enum Owner {
        REFERENCE("reference-data-service", "reference data"),
        ENTERPRISE("enterprise-service", "enterprise data"),
        ITEM("item-service", "the item master"),
        CUSTOMER("customer-master-service", "customer master data"),
        INVENTORY("inventory-service", "inventory");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** A code to check with its owner (POST /api/v1/validate there). */
    public record Ref(Owner owner, String type, String code, String field) {
        public static Ref currency(String code, String field) { return new Ref(Owner.REFERENCE, "CURRENCY", code, field); }
        public static Ref country(String code, String field) { return new Ref(Owner.REFERENCE, "COUNTRY", code, field); }
        public static Ref legalEntity(String code, String field) { return new Ref(Owner.ENTERPRISE, "LEGAL_ENTITY", code, field); }
        public static Ref facility(String code, String field) { return new Ref(Owner.ENTERPRISE, "FACILITY", code, field); }
    }

    /** An item and how many of its base unit one {@code uom} holds. */
    public record ItemUnit(String itemCode, String name, String uom, String baseUom, BigDecimal baseUnitsPerUom, boolean checked) {
    }

    /** What an item needs when it is put on stock: a lot, serial numbers. */
    public record ItemControls(boolean lotControlled, boolean serialControlled, boolean checked) {
    }

    /** What customer-master-service says about an account placing an order now. */
    public record Readiness(String accountNumber, String customerCode, boolean ready, List<String> blockers, List<String> blockerCodes,
                            List<String> warnings, String creditStatus, boolean checked) {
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

    private final ScmOrderProperties.Remote config;
    private final RestClient http;
    private final Map<String, Cached<ItemUnit>> units = new ConcurrentHashMap<>();
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public RemoteServices(ScmOrderProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): customers, items, facilities and currencies are used unchecked");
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
        for (Owner owner : List.of(Owner.REFERENCE, Owner.ENTERPRISE)) {
            List<Ref> todo = refs.stream().filter(r -> r.owner() == owner && r.code() != null && !r.code().isBlank()).distinct().toList();
            if (!todo.isEmpty()) {
                problems.addAll(check(owner, tenantId, todo));
            }
        }
        if (!problems.isEmpty()) {
            throw new ApiException.BusinessRule("INVALID_REFERENCE", String.join("; ", problems));
        }
    }

    /** 422 INVALID_REFERENCE when the facility does not exist or is not ACTIVE in enterprise-service. */
    public void requireFacility(String tenantId, String facilityCode, String field) {
        requireActive(tenantId, List.of(Ref.facility(facilityCode, field)));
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
                problems.add(r.field() + ": " + r.type().toLowerCase(Locale.ROOT).replace('_', ' ') + " '" + r.code() + "' "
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
     * The item (ACTIVE in item-service) and how many base units one {@code uom} holds (GET /items/{code}/convert).
     * 422 UNKNOWN_ITEM, ITEM_NOT_ACTIVE or UNKNOWN_UNIT. Unchecked (1:1) when validation is off.
     */
    public ItemUnit itemUnit(String tenantId, String itemCode, String uom, String field) {
        if (!config.validationEnabled()) {
            return new ItemUnit(itemCode, null, uom, uom, BigDecimal.ONE, false);
        }
        String key = tenantId + "|" + itemCode + "|" + uom;
        Cached<ItemUnit> c = units.get(key);
        if (c != null && Instant.now().isBefore(c.until())) {
            return c.value();
        }
        JsonNode i = getOrNull(Owner.ITEM, tenantId, "/api/v1/items/" + enc(itemCode));
        if (i == null) {
            throw new ApiException.BusinessRule("UNKNOWN_ITEM", field + ": item '" + itemCode + "' does not exist in the item master");
        }
        String status = i.path("status").asString("");
        if (!"ACTIVE".equals(status)) {
            throw new ApiException.BusinessRule("ITEM_NOT_ACTIVE", field + ": item '" + itemCode + "' is " + status + " in the item master");
        }
        String base = i.path("baseUomCode").asString(null);
        BigDecimal per = BigDecimal.ONE;
        if (base == null || !base.equals(uom)) {
            JsonNode conv = getOrRefuse(Owner.ITEM, tenantId, "/api/v1/items/" + enc(itemCode) + "/convert?quantity=1&from=" + enc(uom) + "&to=" + enc(base == null ? uom : base),
                    "UNKNOWN_UNIT", field + ": item " + itemCode + " cannot be sold in " + uom);
            per = conv.path("baseUnits").decimalValue();
            if (per == null || per.signum() <= 0) {
                throw new ApiException.BusinessRule("UNKNOWN_UNIT", field + ": item " + itemCode + " has no conversion from " + uom + " to " + base);
            }
        }
        ItemUnit u = new ItemUnit(i.path("code").asString(itemCode), i.path("name").asString(null), uom, base, per.stripTrailingZeros(), true);
        units.put(key, new Cached<>(u, Instant.now().plus(ITEM_TTL)));
        return u;
    }

    /** Lot and serial control of an item whatever its status: what was sold may come back after it left the range. */
    public ItemControls itemControls(String tenantId, String itemCode) {
        if (!config.validationEnabled()) {
            return new ItemControls(false, false, false);
        }
        JsonNode i = getOrNull(Owner.ITEM, tenantId, "/api/v1/items/" + enc(itemCode));
        return i == null ? new ItemControls(false, false, false)
                : new ItemControls(i.path("lotControlled").asBoolean(false), i.path("serialControlled").asBoolean(false), true);
    }

    // ------------------------------------------------------------------ customers

    /**
     * Whether the account may order now (customer-master GET /customer-accounts/by-number/{n}/order-readiness).
     * 422 UNKNOWN_CUSTOMER_ACCOUNT when there is no such account. Ready and unchecked when validation is off.
     */
    public Readiness readiness(String tenantId, String accountNumber, String field) {
        if (!config.validationEnabled()) {
            return new Readiness(accountNumber, null, true, List.of(), List.of(), List.of(), null, false);
        }
        JsonNode r = getOrNull(Owner.CUSTOMER, tenantId, "/api/v1/customer-accounts/by-number/" + enc(accountNumber) + "/order-readiness");
        if (r == null) {
            throw new ApiException.BusinessRule("UNKNOWN_CUSTOMER_ACCOUNT", field + ": there is no customer account " + accountNumber);
        }
        List<String> blockers = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        r.path("blockers").forEach(b -> {
            codes.add(b.path("code").asString("BLOCKED"));
            blockers.add(b.path("message").asString(b.path("code").asString("blocked")));
        });
        List<String> warnings = new ArrayList<>();
        r.path("warnings").forEach(w -> warnings.add(w.path("message").asString(w.path("code").asString(""))));
        return new Readiness(r.path("accountNumber").asString(accountNumber), r.path("customerCode").asString(null), r.path("ready").asBoolean(false),
                blockers, codes, warnings, r.path("credit").path("status").asString(null), true);
    }

    /** Return terms agreed with one customer account; they win over the days of the channel's policy. code null = nothing agreed. */
    public record ReturnTerms(String code, int days) {
        public static final ReturnTerms NONE = new ReturnTerms(null, 0);
    }

    /** What is agreed with the account today (customer-master GET .../return-terms); fails closed like every read: 503. */
    public ReturnTerms returnTerms(String tenantId, String accountNumber) {
        if (!config.validationEnabled() || accountNumber == null) {
            return ReturnTerms.NONE;
        }
        JsonNode r = getOrNull(Owner.CUSTOMER, tenantId, "/api/v1/customer-accounts/by-number/" + enc(accountNumber) + "/return-terms");
        String code = r == null ? null : r.path("policyCode").asString(null);
        return code == null ? ReturnTerms.NONE : new ReturnTerms(code, r.path("returnDays").asInt(0));
    }

    // ------------------------------------------------------------------ inventory (read)

    /** The lots picked from a reservation (GET /allocations/{key} on inventory-service); empty when the item has no lots. */
    public List<String> issuedLots(String tenantId, String key) {
        JsonNode a = getOrNull(Owner.INVENTORY, tenantId, "/api/v1/allocations/" + enc(key));
        List<String> lots = new ArrayList<>();
        if (a != null) {
            a.path("lines").forEach(l -> {
                String lot = l.path("balance").path("lotCode").asString(null);
                if (lot != null && l.path("issued").decimalValue().signum() > 0) {
                    lots.add(lot);
                }
            });
        }
        return lots;
    }

    /** Sellable stock of an owner's item in a facility (GET /availability on inventory-service), for the order screen. */
    public JsonNode availability(String tenantId, String facility, String owner, String item) {
        return getOrNull(Owner.INVENTORY, tenantId, "/api/v1/availability?facility=" + enc(facility) + "&owner=" + enc(owner) + "&item=" + enc(item));
    }

    /** Stock balances of an owner's item in a facility with one status (and lot), for finding returned goods that were moved. */
    public List<JsonNode> stock(String tenantId, String facility, String owner, String item, String lot, String status) {
        JsonNode p = getOrNull(Owner.INVENTORY, tenantId, "/api/v1/stock-balances?size=100&facility=" + enc(facility) + "&owner=" + enc(owner)
                + "&item=" + enc(item) + "&status=" + enc(status) + (lot == null ? "" : "&lot=" + enc(lot)));
        List<JsonNode> out = new ArrayList<>();
        if (p != null) {
            p.path("content").forEach(out::add);
        }
        return out;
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
                        .header("X-Source-System", "order-management-service")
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

    /** GET; 422 {@code code} when the owner refuses (4xx, the request makes no sense to it), 503 when it cannot answer. */
    private JsonNode getOrRefuse(Owner owner, String tenantId, String path, String code, String message) {
        for (int attempt = 0; ; attempt++) {
            try {
                return http.get().uri(URI.create(base(owner) + path))
                        .header("Authorization", "Bearer " + token(owner, attempt > 0))
                        .header("X-Tenant-Id", tenantId)
                        .header(CorrelationIdFilter.HEADER, correlation())
                        .retrieve().body(JsonNode.class);
            } catch (RestClientResponseException e) {
                int s = e.getStatusCode().value();
                if (s == 401 && attempt == 0) {
                    continue;
                }
                if (s >= 400 && s < 500 && s != 401 && s != 403 && s != 429) {
                    throw new ApiException.BusinessRule(code, message + " (" + abbreviate(e.getResponseBodyAsString()) + ")");
                }
                throw unavailable(owner, owner.service + " answered " + s + " to GET " + path);
            } catch (RestClientException e) {
                throw unavailable(owner, owner.service + " at " + base(owner) + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
            }
        }
    }

    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, StandardCharsets.UTF_8); // also right inside a path
    }

    private String base(Owner owner) {
        return switch (owner) {
            case REFERENCE -> config.referenceUrl();
            case ENTERPRISE -> config.enterpriseUrl();
            case ITEM -> config.itemUrl();
            case CUSTOMER -> config.customerUrl();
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

    private static String abbreviate(String s) {
        return s == null ? "" : s.length() > 600 ? s.substring(0, 600) + "..." : s;
    }

    public void clearCaches() {
        units.clear();
    }

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("referenceUrl", config.referenceUrl());
        m.put("enterpriseUrl", config.enterpriseUrl());
        m.put("itemUrl", config.itemUrl());
        m.put("customerUrl", config.customerUrl());
        m.put("inventoryUrl", config.inventoryUrl());
        m.put("clientId", config.clientId());
        return m;
    }
}
