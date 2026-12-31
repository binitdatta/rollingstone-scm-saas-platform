package com.rollingstone.scm.purchaseorder.remote;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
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

import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.common.web.CorrelationIdFilter;
import com.rollingstone.scm.purchaseorder.config.ScmPurchaseOrderProperties;

/**
 * Asks the services that own a code before an order stores it:
 * <ul>
 *   <li>reference-data-service: currencies, payment terms, incoterms, countries;</li>
 *   <li>enterprise-service: organizations (who buys), legal entities (who pays) and facilities (where goods go);</li>
 *   <li>item-service: items - their name and base unit;</li>
 *   <li>supplier-service: the supplier's profile - its sites, the items it sources with purchase unit, minimum and
 *       multiple, default payment terms, and whether the tenant may order from it today (qualified, contract in
 *       force); and the contract price of a sourced item for a quantity on a day.</li>
 * </ul>
 * Calls are made as this service (OAuth2 client credentials of {@code scm-purchase-order-service}; one token carries
 * the four audiences and the role platform-support, which lets it read any tenant there). The user's token is never
 * forwarded.
 *
 * <p>Fail closed: when an owner cannot answer, the command is refused with 503 ({OWNER}_SERVICE_UNAVAILABLE) instead
 * of storing codes nobody checked. Item and supplier answers are cached for a minute. Locally the checks can be
 * switched off with {@code scm.remote.validation-enabled=false}: then every code counts as valid, suppliers as
 * orderable, and no contract prices are known.</p>
 */
@Component
public class RemoteServices {

    private static final Logger log = LoggerFactory.getLogger(RemoteServices.class);
    private static final Duration TTL = Duration.ofSeconds(60);

    /** Which service owns a type of code. */
    public enum Owner {
        REFERENCE("reference-data-service", "reference data"),
        ENTERPRISE("enterprise-service", "enterprise data"),
        ITEM("item-service", "the item master"),
        SUPPLIER("supplier-service", "the supplier master");

        final String service;
        final String words;

        Owner(String service, String words) {
            this.service = service;
            this.words = words;
        }
    }

    /** One code to check, its type in the owner's catalog and the request field it came from. */
    public record Ref(Owner owner, String type, String code, String field) {

        public static Ref currency(String code, String field) { return new Ref(Owner.REFERENCE, "CURRENCY", code, field); }
        public static Ref paymentTerm(String code, String field) { return new Ref(Owner.REFERENCE, "PAYMENT_TERM", code, field); }
        public static Ref incoterm(String code, String field) { return new Ref(Owner.REFERENCE, "INCOTERM", code, field); }
        public static Ref country(String code, String field) { return new Ref(Owner.REFERENCE, "COUNTRY", code, field); }
        public static Ref organization(String code, String field) { return new Ref(Owner.ENTERPRISE, "ORGANIZATION", code, field); }
        public static Ref legalEntity(String code, String field) { return new Ref(Owner.ENTERPRISE, "LEGAL_ENTITY", code, field); }
        public static Ref facility(String code, String field) { return new Ref(Owner.ENTERPRISE, "FACILITY", code, field); }
        public static Ref item(String code, String field) { return new Ref(Owner.ITEM, "ITEM", code, field); }
    }

    /** What an order needs to know about an item. {@code known} = false when validation is off (nothing checked). */
    public record ItemInfo(String code, String name, String baseUom, boolean known) {
    }

    /** An item the supplier sells: in which purchase unit (holding how many base units), minimum and multiple. */
    public record SourcedItem(String itemCode, String supplierSku, String purchaseUom, BigDecimal baseUnitsPerPurchaseUom,
                              BigDecimal minimumOrderQty, BigDecimal orderMultiple, boolean approved, boolean active) {
    }

    /** A default payment term of the supplier for a legal entity and currency. */
    public record PaymentTerm(String legalEntityCode, String currencyCode, String paymentTermCode) {
    }

    /**
     * The supplier as supplier-service describes it. {@code canOrder}: ACTIVE, QUALIFIED and a contract in force today;
     * {@code whyNot} says what is missing. {@code known} = false when validation is off.
     */
    public record SupplierInfo(String code, String name, boolean active, String qualificationStatus, boolean canOrder,
                               List<String> whyNot, Map<String, Boolean> sites, List<SourcedItem> items, List<PaymentTerm> paymentTerms,
                               boolean known) {

        static SupplierInfo unchecked(String code) {
            return new SupplierInfo(code, null, true, null, true, List.of(), Map.of(), List.of(), List.of(), false);
        }

        /** The live sourced items of an item (ACTIVE). */
        public List<SourcedItem> sourcesOf(String itemCode) {
            return items.stream().filter(i -> i.active() && i.itemCode().equals(itemCode)).toList();
        }
    }

    /** The contract price of a sourced item for a quantity on a day (supplier-service's price break). */
    public record Price(boolean found, BigDecimal unitPrice, String currencyCode, boolean belowMinimumOrder, boolean notAnOrderMultiple,
                        String contract) {
    }

    private record Cached<T>(T value, Instant until) {
    }

    private final ScmPurchaseOrderProperties.Remote config;
    private final RestClient http;
    private final Map<String, Cached<ItemInfo>> items = new ConcurrentHashMap<>();
    private final Map<String, Cached<SupplierInfo>> suppliers = new ConcurrentHashMap<>();
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public RemoteServices(ScmPurchaseOrderProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): suppliers, items, facilities and reference codes are used unchecked");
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

    /** The item's name and base unit (GET /items/{code} on item-service). 422 UNKNOWN_ITEM / ITEM_NOT_ACTIVE. */
    public ItemInfo item(String tenantId, String itemCode, String field) {
        if (!config.validationEnabled()) {
            return new ItemInfo(itemCode, null, null, false);
        }
        String key = tenantId + "|" + itemCode;
        Cached<ItemInfo> c = items.get(key);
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
        ItemInfo info = new ItemInfo(i.path("code").asString(itemCode), i.path("name").asString(null), i.path("baseUomCode").asString(null), true);
        items.put(key, new Cached<>(info, Instant.now().plus(TTL)));
        return info;
    }

    // ------------------------------------------------------------------ suppliers

    /**
     * The supplier's profile (GET /suppliers/{code}/profile on supplier-service). 422 INVALID_REFERENCE when it does
     * not exist. Unchecked (orderable, nothing known about sites or items) when validation is off.
     */
    public SupplierInfo supplier(String tenantId, String supplierCode, String field) {
        if (!config.validationEnabled()) {
            return SupplierInfo.unchecked(supplierCode);
        }
        String key = tenantId + "|" + supplierCode;
        Cached<SupplierInfo> c = suppliers.get(key);
        if (c != null && Instant.now().isBefore(c.until())) {
            return c.value();
        }
        JsonNode p = getOrNull(Owner.SUPPLIER, tenantId, "/api/v1/suppliers/" + enc(supplierCode) + "/profile");
        if (p == null) {
            throw new ApiException.BusinessRule("INVALID_REFERENCE", field + ": supplier '" + supplierCode + "' does not exist in the supplier master");
        }
        Map<String, Boolean> sites = new LinkedHashMap<>();
        for (JsonNode s : p.path("sites")) {
            sites.put(s.path("code").asString(), "ACTIVE".equals(s.path("status").asString()));
        }
        List<SourcedItem> sourced = new ArrayList<>();
        for (JsonNode i : p.path("sourcedItems")) {
            sourced.add(new SourcedItem(i.path("itemCode").asString(), i.path("supplierSku").asString(), i.path("purchaseUomCode").asString(),
                    i.path("baseUnitsPerPurchaseUom").decimalValue(), i.path("minimumOrderQty").decimalValue(),
                    i.path("orderMultiple").decimalValue(), i.path("approved").asBoolean(false), "ACTIVE".equals(i.path("status").asString())));
        }
        List<PaymentTerm> terms = new ArrayList<>();
        for (JsonNode t : p.path("paymentTerms")) {
            if ("ACTIVE".equals(t.path("status").asString())) {
                terms.add(new PaymentTerm(t.path("legalEntityCode").asString(), t.path("currencyCode").asString(), t.path("paymentTermCode").asString()));
            }
        }
        JsonNode r = p.path("readiness");
        boolean active = "ACTIVE".equals(p.path("status").asString());
        List<String> whyNot = new ArrayList<>();
        if (!active) {
            whyNot.add("it is " + p.path("status").asString("not active"));
        }
        if (!r.path("qualified").asBoolean(false)) {
            whyNot.add("it is not qualified (" + p.path("qualificationStatus").asString("?") + ")");
        }
        if (!r.path("contractInForceToday").asBoolean(false)) {
            whyNot.add("no contract is in force today");
        }
        SupplierInfo info = new SupplierInfo(p.path("code").asString(supplierCode), p.path("name").asString(null), active,
                p.path("qualificationStatus").asString(null), r.path("canOrder").asBoolean(false), whyNot, sites, sourced, terms, true);
        suppliers.put(key, new Cached<>(info, Instant.now().plus(TTL)));
        return info;
    }

    /** The contract price for {@code quantity} purchase units on {@code day}; not found when validation is off. */
    public Price price(String tenantId, String supplierCode, String supplierSku, BigDecimal quantity, LocalDate day) {
        if (!config.validationEnabled()) {
            return new Price(false, null, null, false, false, null);
        }
        JsonNode p = getOrNull(Owner.SUPPLIER, tenantId, "/api/v1/suppliers/" + enc(supplierCode) + "/items/" + enc(supplierSku) + "/price?quantity="
                + quantity.toPlainString() + "&on=" + day);
        if (p == null) {
            return new Price(false, null, null, false, false, null);
        }
        boolean found = p.path("found").asBoolean(false);
        return new Price(found, found ? p.path("unitPrice").decimalValue() : null, p.path("currencyCode").asString(null),
                p.path("belowMinimumOrder").asBoolean(false), p.path("notAnOrderMultiple").asBoolean(false), p.path("contract").asString(null));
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
            case SUPPLIER -> config.supplierUrl();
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

    /** Clears the item and supplier caches (tests, or after a master data fix that must apply at once). */
    public void clearCaches() {
        items.clear();
        suppliers.clear();
    }

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("referenceUrl", config.referenceUrl());
        m.put("enterpriseUrl", config.enterpriseUrl());
        m.put("itemUrl", config.itemUrl());
        m.put("supplierUrl", config.supplierUrl());
        m.put("clientId", config.clientId());
        return m;
    }

    /** A name as part of a path or query: a scanned barcode may hold a space, a slash or an accent. */
    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
