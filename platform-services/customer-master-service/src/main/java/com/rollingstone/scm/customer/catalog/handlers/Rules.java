package com.rollingstone.scm.customer.catalog.handlers;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.GovernedEntity;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

/** Small, pure rules shared by the handlers (and unit-tested on their own). */
public final class Rules {

    /** Records that still count: an archived record is gone for good, everything else may come (back) into use. */
    public static final Set<Lifecycle> LIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE, Lifecycle.INACTIVE);
    public static final Set<Lifecycle> PENDING_OR_ACTIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE);

    public static final List<String> CONTACT_ROLES = List.of("PRIMARY", "ORDERING", "ACCOUNTS_PAYABLE", "RECEIVING", "LEGAL", "PRIVACY");
    public static final List<String> RELATIONSHIP_TYPES = List.of("CORPORATE_PARENT", "BILL_TO_PARENT", "BUYING_GROUP", "FRANCHISE");
    /** A customer has at most one corporate parent at a time (a company is owned by one company). */
    public static final String CORPORATE_PARENT = "CORPORATE_PARENT";
    public static final List<String> CONSENT_PURPOSES = List.of("ORDER_NOTIFICATIONS", "MARKETING_EMAIL", "MARKETING_SMS", "PROFILING",
            "THIRD_PARTY_SHARING");
    public static final List<String> DOCUMENT_TYPES = List.of("TAX_EXEMPTION_CERTIFICATE", "CREDIT_APPLICATION", "TRADE_REFERENCE",
            "CUSTOMER_CONTRACT", "KYC_IDENTITY", "OTHER");

    /** Days a privacy request may take: 30 by default (GDPR: one month), at most 90 (extended for complex requests). */
    public static final int PRIVACY_DEFAULT_DAYS = 30;
    public static final int PRIVACY_MAX_DAYS = 90;

    /** An object-storage key: lower-case path segments, no "..", no leading slash, no scheme. */
    private static final Pattern OBJECT_KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)+$");

    private Rules() {
    }

    public static String oneOf(String value, Collection<String> allowed, String field) {
        String v = value == null ? null : value.trim().toUpperCase(Locale.ROOT);
        if (v == null || !allowed.contains(v)) {
            throw new ApiException.BusinessRule("UNKNOWN_" + field.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT),
                    field + " must be one of " + String.join(", ", allowed) + " (got '" + value + "')");
        }
        return v;
    }

    public static <T extends Enum<T>> T oneOf(String value, Class<T> type, String field) {
        List<String> names = java.util.Arrays.stream(type.getEnumConstants()).map(Enum::name).toList();
        return Enum.valueOf(type, oneOf(value, names, field));
    }

    public static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        return (aTo == null || !bFrom.isAfter(aTo)) && (bTo == null || !aFrom.isAfter(bTo));
    }

    /** Periods are inclusive (valid_to is the last day, as the schema's CHECK valid_to >= valid_from says). */
    public static boolean covers(LocalDate from, LocalDate to, LocalDate day) {
        return !day.isBefore(from) && (to == null || !day.isAfter(to));
    }

    public static void period(LocalDate from, LocalDate to) {
        if (to != null && to.isBefore(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "validTo (" + to + ") must not be before validFrom (" + from + ")");
        }
    }

    /** Two windows on the same day overlap when one starts before the other ends (touching at 12:00 is fine). */
    public static boolean overlaps(LocalTime aStart, LocalTime aEnd, LocalTime bStart, LocalTime bEnd) {
        return aStart.isBefore(bEnd) && bStart.isBefore(aEnd);
    }

    /**
     * An IANA region id such as America/Chicago or Europe/Berlin: a ship-to is somewhere, and only a region knows its
     * daylight saving rules. Offsets (+05:00), UTC and Etc/ zones are refused.
     */
    public static ZoneId timeZone(String value) {
        String v = value == null ? "" : value.trim();
        if (!v.contains("/") || v.startsWith("Etc/") || !ZoneId.getAvailableZoneIds().contains(v)) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", "timeZone must be an IANA time zone such as America/Chicago"
                    + " or Europe/Berlin (got '" + value + "'); a fixed offset does not follow daylight saving time");
        }
        return ZoneId.of(v);
    }

    /** The legal due date: received + 30 days when not given; never before received, never later than received + 90 days. */
    public static Instant privacyDueAt(Instant received, Instant due) {
        if (due == null) {
            return received.plus(Duration.ofDays(PRIVACY_DEFAULT_DAYS));
        }
        if (!due.isAfter(received)) {
            throw new ApiException.BusinessRule("INVALID_DUE_DATE", "dueAt (" + due + ") must be after receivedAt (" + received + ")");
        }
        if (due.isAfter(received.plus(Duration.ofDays(PRIVACY_MAX_DAYS)))) {
            throw new ApiException.BusinessRule("DUE_DATE_TOO_LATE", "dueAt may be at most " + PRIVACY_MAX_DAYS
                    + " days after receivedAt (" + received + "): one month, extended by two for complex requests");
        }
        return due;
    }

    public static byte[] sha256(String hex) {
        if (hex == null || !hex.matches("^[0-9a-fA-F]{64}$")) {
            throw new ApiException.BusinessRule("INVALID_SHA256", "contentSha256 must be the SHA-256 of the file as 64 hex characters");
        }
        return HexFormat.of().parseHex(hex.toLowerCase(Locale.ROOT));
    }

    public static String hex(byte[] bytes) {
        return bytes == null ? null : HexFormat.of().formatHex(bytes);
    }

    public static String objectKey(String value) {
        String v = value == null ? "" : value.trim();
        if (!OBJECT_KEY.matcher(v).matches() || v.contains("..") || v.length() > 255) {
            throw new ApiException.BusinessRule("INVALID_OBJECT_KEY", "objectRef must be the key of the file in document storage,"
                    + " e.g. customers/c-midwest-grocers/tax-exemption-2026.pdf (lower-case path segments, no '..', no leading '/'"
                    + " and no scheme); the file itself is never stored here");
        }
        return v;
    }

    /**
     * True when linking parent -&gt; child would close a loop: the parent is already below the child.
     * {@code childrenOf} maps every customer to the customers directly below it (live relationships only).
     */
    public static boolean createsCycle(Map<Long, ? extends Collection<Long>> childrenOf, Long parent, Long child) {
        if (parent.equals(child)) {
            return true;
        }
        Deque<Long> todo = new ArrayDeque<>(List.of(child));
        Set<Long> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            Long next = todo.pop();
            if (next.equals(parent)) {
                return true;
            }
            if (seen.add(next)) {
                Collection<Long> below = childrenOf.get(next);
                if (below != null) {
                    todo.addAll(below);
                }
            }
        }
        return false;
    }

    /** The commercial status a customer shows others, derived from its life cycle and its blocking holds. */
    public static Customer.Status customerStatus(Lifecycle lifecycle, boolean blockingHold) {
        return switch (lifecycle) {
            case DRAFT -> Customer.Status.PENDING;
            case ACTIVE -> blockingHold ? Customer.Status.BLOCKED : Customer.Status.ACTIVE;
            case INACTIVE, ARCHIVED -> Customer.Status.CLOSED;
        };
    }

    public static boolean live(GovernedEntity e) {
        return LIVE.contains(e.getLifecycleStatus());
    }

    /** A decimal without trailing zeros and never in E-notation (12.000000 -> 12, 1200 stays 1200). For views and JSON. */
    public static BigDecimal num(BigDecimal d) {
        return d == null ? null : new BigDecimal(d.stripTrailingZeros().toPlainString());
    }

    public static String plain(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().toPlainString();
    }

    public static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
