package com.rollingstone.scm.warehouseoutbound.common.web;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;

/**
 * Optimistic locking over HTTP. The database {@code row_version} column is exposed as a strong ETag ({@code "7"}).
 * A client that wants to change a resource must send it back in {@code If-Match}; if somebody else changed the row
 * in between, the request fails with 412 instead of silently overwriting their work ("lost update").
 */
public final class ETags {

    private ETags() {
    }

    public static String of(long version) {
        return "\"" + version + "\"";
    }

    public static <T> ResponseEntity<T> ok(T body, long version) {
        return ResponseEntity.ok().header(HttpHeaders.ETAG, of(version)).body(body);
    }

    /**
     * Parses a mandatory If-Match header.
     *
     * @throws ApiException.PreconditionRequired when missing (428)
     * @throws ApiException.BadRequest when not a version ETag
     */
    public static long requireVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ApiException.PreconditionRequired("IF_MATCH_REQUIRED",
                    "This update requires an If-Match header containing the ETag returned by GET");
        }
        String value = ifMatch.trim();
        if (value.startsWith("W/")) {
            value = value.substring(2);
        }
        value = value.replace("\"", "");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_IF_MATCH", "If-Match must be an ETag such as \"3\"");
        }
    }

    /**
     * For PUT-as-upsert: the controller parses If-Match only when present (creating needs no version), and the service
     * calls this once it knows the resource already exists - updating an existing resource always needs If-Match.
     */
    public static long requireVersionValue(Long parsedIfMatch) {
        if (parsedIfMatch == null) {
            requireVersion(null);
        }
        return parsedIfMatch;
    }

    /** Parses If-Match when present; null when absent. */
    public static Long optionalVersion(String ifMatch) {
        return ifMatch == null || ifMatch.isBlank() ? null : requireVersion(ifMatch);
    }

    /** Throws 412 when the client's version is stale. */
    public static void check(String resource, long expected, long actual) {
        if (expected != actual) {
            throw new ApiException.PreconditionFailed(resource, expected, actual);
        }
    }
}
