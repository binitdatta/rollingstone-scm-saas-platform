package com.rollingstone.scm.shipping.remote;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.common.web.CorrelationIdFilter;
import com.rollingstone.scm.shipping.config.ScmShippingProperties;

/**
 * Every call shipping-service makes to another service, with its own client-credentials token (client
 * scm-shipping-service; realm role platform-support to read the tenant named in {@code X-Tenant-Id}). Today that is one
 * read: a carrier as carrier-master-service describes it ({@code GET /api/v1/carriers/{code}/profile}) - its status, the
 * services it sells, their mode and weight limit. Reads fail closed: 503 when carrier-master cannot answer, so no
 * shipment is booked on a guess.
 */
@Component
public class RemoteServices {

    private static final Logger log = LoggerFactory.getLogger(RemoteServices.class);

    /** One service a carrier sells (e.g. SBX/GROUND): mode, status and the heaviest package it takes (null = no limit). */
    public record ServiceInfo(String code, String name, String mode, String status, BigDecimal maxWeightKg, boolean trackingSupported,
                              int minTransitDays, int maxTransitDays) {

        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /** A carrier and its services by code. {@code known} = carrier-master answered (false when validation is off). */
    public record CarrierInfo(String code, String status, Map<String, ServiceInfo> services, boolean known) {

        public boolean active() {
            return !known || "ACTIVE".equals(status);
        }

        /** A carrier taken on trust (validation off): any service, PARCEL, no weight limit. */
        static CarrierInfo unchecked(String code, String service) {
            return new CarrierInfo(code, "ACTIVE", Map.of(service, new ServiceInfo(service, service, "PARCEL", "ACTIVE", null, true, 1, 5)), false);
        }
    }

    private final ScmShippingProperties.Remote config;
    private final RestClient http;
    private volatile String token;
    private volatile Instant tokenExpires = Instant.EPOCH;

    public RemoteServices(ScmShippingProperties properties) {
        this.config = properties.remote();
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(config.timeout());
        f.setReadTimeout(config.timeout());
        this.http = RestClient.builder().requestFactory(f).build();
        if (!config.validationEnabled()) {
            log.warn("Remote validation is OFF (scm.remote.validation-enabled=false): carriers and services are used unchecked");
        }
    }

    public boolean enabled() {
        return config.validationEnabled();
    }

    /**
     * The carrier with this code in the tenant, or null when carrier-master has none. {@code serviceCode} is only used
     * when validation is off (the unchecked stand-in carries that one service).
     */
    public CarrierInfo carrier(String tenantId, String carrierCode, String serviceCode) {
        if (!config.validationEnabled()) {
            return CarrierInfo.unchecked(carrierCode, serviceCode);
        }
        JsonNode c = getOrNull(tenantId, "/api/v1/carriers/" + enc(carrierCode) + "/profile");
        if (c == null) {
            return null;
        }
        return carrierInfo(c);
    }

    /** Reads carrier-master's carrier profile. */
    public static CarrierInfo carrierInfo(JsonNode c) {
        Map<String, ServiceInfo> services = new LinkedHashMap<>();
        for (JsonNode s : c.path("services")) {
            String code = text(s, "serviceCode");
            if (code == null) {
                continue;
            }
            JsonNode limits = s.path("limits");
            BigDecimal max = limits.isObject() && "ACTIVE".equals(limits.path("status").asString("ACTIVE")) ? dec(limits.path("maxWeightKg")) : null;
            services.put(code.toUpperCase(Locale.ROOT), new ServiceInfo(code.toUpperCase(Locale.ROOT), text(s, "name"), text(s, "mode"), text(s, "status"),
                    max, s.path("trackingSupported").asBoolean(false), s.path("minTransitDays").asInt(0), s.path("maxTransitDays").asInt(0)));
        }
        return new CarrierInfo(text(c, "code"), text(c, "status"), services, true);
    }

    /** The transport zone of an address in carrier-master, or null when none covers it. */
    public String transportZone(String tenantId, String country, String postalCode) {
        requireRating();
        if (country == null || postalCode == null) {
            return null;
        }
        JsonNode z = getOrNull(tenantId, "/api/v1/transport-zones/resolve?country=" + query(country) + "&postalCode=" + query(postalCode));
        return z == null ? null : text(z, "zoneCode");
    }

    /** Every carrier service between a facility of ours and a postal code, priced from its contract; also the ones that cannot, with reasons. */
    public Iterable<JsonNode> freightOptions(String tenantId, String facility, String country, String postalCode, BigDecimal weightKg, Integer pallets,
                                             LocalDate shipDate, BigDecimal fuelIndex) {
        requireRating();
        JsonNode r = getOrNull(tenantId, "/api/v1/shipping-options?from=" + query("FACILITY:" + facility) + "&to=" + query(country + ":" + postalCode)
                + "&weightKg=" + weightKg.stripTrailingZeros().toPlainString() + "&shipDate=" + shipDate + (pallets == null ? "" : "&pallets=" + pallets)
                + (fuelIndex == null ? "" : "&fuelIndex=" + fuelIndex.toPlainString()));
        return r == null ? List.of() : r.path("options");
    }

    /** Truck freight needs the contracts: there is no stand-in price when the checks are switched off. */
    private void requireRating() {
        if (!config.validationEnabled()) {
            throw unavailable("the calls to carrier-master-service are switched off (scm.remote.validation-enabled=false)");
        }
    }

    // ------------------------------------------------------------------ http

    /** GET; null when there is no such record, 503 for anything else that is not an answer. */
    private JsonNode getOrNull(String tenantId, String path) {
        for (int attempt = 0; ; attempt++) {
            try {
                return http.get().uri(URI.create(config.carrierUrl() + path))
                        .header("Authorization", "Bearer " + token(attempt > 0))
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
                if (s == 422) { // carrier-master understood and says no: its words are for the user
                    throw refused(e);
                }
                throw unavailable("carrier-master-service answered " + s + " to GET " + path);
            } catch (RestClientException e) {
                throw unavailable("carrier-master-service at " + config.carrierUrl() + " cannot be reached (" + e.getMostSpecificCause().getMessage() + ")");
            }
        }
    }

    private static ApiException refused(RestClientResponseException e) {
        JsonNode p = e.getResponseBodyAs(JsonNode.class);
        return new ApiException.BusinessRule(p == null || text(p, "errorCode") == null ? "CARRIER_MASTER_REFUSED" : text(p, "errorCode"),
                p == null || text(p, "detail") == null ? "carrier-master refused the request" : text(p, "detail"));
    }

    private static String correlation() {
        return Objects.requireNonNullElseGet(CorrelationIdFilter.current(), () -> UUID.randomUUID().toString());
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
        log.warn("Call to carrier-master-service failed: {}", why);
        return new ApiException.Unavailable("CARRIER_SERVICE_UNAVAILABLE",
                "This needs the carrier master data and it cannot answer right now, so nothing was changed: " + why);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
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

    /** For the UI's "about" box. */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", config.validationEnabled());
        m.put("carrierUrl", config.carrierUrl());
        m.put("clientId", config.clientId());
        return m;
    }

    private static String query(String s) {
        return org.springframework.web.util.UriUtils.encodeQueryParam(s, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%2B").replace("&", "%26");
    }

    /** A name as part of a path or query: a scanned barcode may hold a space, a slash or an accent. */
    private static String enc(String s) {
        return org.springframework.web.util.UriUtils.encode(s == null ? "" : s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
