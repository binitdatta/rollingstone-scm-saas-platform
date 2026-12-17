package com.rollingstone.scm.carrier.catalog.handlers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.rollingstone.scm.carrier.common.error.ApiException;
import com.rollingstone.scm.carrier.model.Carrier.CarrierType;
import com.rollingstone.scm.carrier.model.CarrierIntegrationProfile.Channel;
import com.rollingstone.scm.carrier.model.CarrierService.Mode;
import com.rollingstone.scm.carrier.model.GovernedEntity;
import com.rollingstone.scm.carrier.model.GovernedEntity.Lifecycle;

/** Small, pure rules shared by the handlers (and unit-tested on their own). */
public final class Rules {

    /** Records that still count: an archived record is gone for good, everything else may come (back) into use. */
    public static final Set<Lifecycle> LIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE, Lifecycle.INACTIVE);
    public static final Set<Lifecycle> PENDING_OR_ACTIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE);

    public static final List<String> CONTACT_ROLES = List.of("DISPATCH", "CLAIMS", "BILLING", "ACCOUNT_MANAGER", "SAFETY", "AFTER_HOURS");
    public static final List<String> COVERAGE_TYPES = List.of("CARGO", "AUTO_LIABILITY", "GENERAL_LIABILITY", "WORKERS_COMPENSATION");
    /** A carrier is qualified only while both are in force: the goods and third parties are covered. */
    public static final List<String> REQUIRED_COVERAGE = List.of("CARGO", "AUTO_LIABILITY");
    public static final List<String> DOCUMENT_TYPES = List.of("OPERATING_AUTHORITY", "DOT_REGISTRATION", "HAZMAT_PERMIT", "CUSTOMS_BOND",
            "SECURITY_CERTIFICATION", "OTHER");
    /** Permits that are always issued for a limited time. */
    public static final Set<String> EXPIRING_DOCUMENTS = Set.of("HAZMAT_PERMIT", "CUSTOMS_BOND", "SECURITY_CERTIFICATION");
    public static final String OPERATING_AUTHORITY = "OPERATING_AUTHORITY";
    public static final String HAZMAT_PERMIT = "HAZMAT_PERMIT";
    /** US federal minimum auto liability for a for-hire carrier of general freight (49 CFR 387.9), in USD. */
    public static final BigDecimal US_AUTO_LIABILITY_MINIMUM = new BigDecimal("750000");

    /** Which service modes a carrier of a type may sell: road carriers both LTL and FTL, parcel and courier both small-package. */
    private static final Map<CarrierType, Set<Mode>> MODES = Map.of(
            CarrierType.PARCEL, EnumSet.of(Mode.PARCEL, Mode.COURIER),
            CarrierType.COURIER, EnumSet.of(Mode.COURIER, Mode.PARCEL),
            CarrierType.LTL, EnumSet.of(Mode.LTL, Mode.FTL),
            CarrierType.FTL, EnumSet.of(Mode.FTL, Mode.LTL),
            CarrierType.OCEAN, EnumSet.of(Mode.OCEAN),
            CarrierType.AIR, EnumSet.of(Mode.AIR),
            CarrierType.RAIL, EnumSet.of(Mode.RAIL),
            CarrierType.MULTIMODAL, EnumSet.allOf(Mode.class));

    /** An object-storage key: lower-case path segments, no "..", no leading slash, no scheme. */
    private static final Pattern OBJECT_KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]*(/[a-z0-9][a-z0-9._-]*)+$");
    /** A reference into a secrets store, never the secret itself. */
    private static final Pattern SECRET_REF = Pattern.compile("^(vault|secret)://[A-Za-z0-9/_.:-]{3,240}$");
    private static final Pattern CREDENTIALS_IN_URL = Pattern.compile("://[^/@\\s]+:[^/@\\s]+@");
    private static final Pattern EDI_ID = Pattern.compile("^(01|02|08|09|12|14|ZZ):[A-Z0-9]{1,15}$");
    private static final Pattern API_ID = Pattern.compile("^[A-Za-z0-9._-]{3,64}$");
    private static final Pattern SFTP_USER = Pattern.compile("^[a-z_][a-z0-9_-]{0,31}$");
    private static final Pattern PORTAL_ID = Pattern.compile("^[A-Z0-9][A-Z0-9._-]{0,63}$");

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

    public static boolean modeOffered(CarrierType carrier, Mode mode) {
        return MODES.get(carrier).contains(mode);
    }

    /** Inclusive periods (valid_to is the last day, as the schema's CHECK valid_to >= valid_from says); null = open. */
    public static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        return (aTo == null || !bFrom.isAfter(aTo)) && (bTo == null || !aFrom.isAfter(bTo));
    }

    public static boolean covers(LocalDate from, LocalDate to, LocalDate day) {
        return !day.isBefore(from) && (to == null || !day.isAfter(to));
    }

    /** True when [from, to] lies inside [outerFrom, outerTo]; an open end (null) only fits an open outer end. */
    public static boolean within(LocalDate from, LocalDate to, LocalDate outerFrom, LocalDate outerTo) {
        return !from.isBefore(outerFrom) && (outerTo == null || (to != null && !to.isAfter(outerTo)));
    }

    public static void period(LocalDate from, LocalDate to) {
        if (to != null && to.isBefore(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "validTo (" + to + ") must not be before validFrom (" + from + ")");
        }
    }

    /**
     * Bands [lower, upper) of a quantity (kg, km, pallets, fuel price); upper null = no limit. Two bands overlap when each
     * starts before the other ends: 0-500 and 500-2000 touch but do not overlap.
     */
    public static boolean bandsOverlap(BigDecimal aLower, BigDecimal aUpper, BigDecimal bLower, BigDecimal bUpper) {
        return (aUpper == null || bLower.compareTo(aUpper) < 0) && (bUpper == null || aLower.compareTo(bUpper) < 0);
    }

    public static boolean inBand(BigDecimal lower, BigDecimal upper, BigDecimal x) {
        return x.compareTo(lower) >= 0 && (upper == null || x.compareTo(upper) < 0);
    }

    public static void band(BigDecimal lower, BigDecimal upper, String lowerField, String upperField) {
        if (upper != null && upper.compareTo(lower) <= 0) {
            throw new ApiException.BusinessRule("INVALID_BAND", upperField + " (" + plain(upper) + ") must be above " + lowerField
                    + " (" + plain(lower) + "); leave it empty for no upper limit");
        }
    }

    /** A postal code as zones compare it: upper-case, without spaces or dashes ("ls1 4ap" -> "LS14AP"). */
    public static String postal(String postalCode) {
        return postalCode == null ? null : postalCode.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /**
     * An IANA region id such as America/Chicago or Europe/London: a terminal is somewhere, and only a region knows its
     * daylight saving rules. Offsets (+05:00), UTC and Etc/ zones are refused.
     */
    public static ZoneId timeZone(String value) {
        String v = value == null ? "" : value.trim();
        if (!v.contains("/") || v.startsWith("Etc/") || !ZoneId.getAvailableZoneIds().contains(v)) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", "timeZone must be an IANA time zone such as America/Chicago"
                    + " or Europe/London (got '" + value + "'); a fixed offset does not follow daylight saving time");
        }
        return ZoneId.of(v);
    }

    public static String objectKey(String value, String field) {
        String v = value == null ? "" : value.trim();
        if (!OBJECT_KEY.matcher(v).matches() || v.contains("..") || v.length() > 255) {
            throw new ApiException.BusinessRule("INVALID_OBJECT_KEY", field + " must be the key of the file in document storage,"
                    + " e.g. carriers/glf/cargo-insurance-2026.pdf (lower-case path segments, no '..', no leading '/' and no"
                    + " scheme); the file itself is never stored here");
        }
        return v;
    }

    /** null stays null; anything else must be a vault reference. */
    public static String secretRef(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        if (!SECRET_REF.matcher(v).matches()) {
            throw new ApiException.BusinessRule("SECRET_NOT_REFERENCE", field + " must be a reference into the secrets vault, e.g."
                    + " vault://carriers/glf/api-key - never the key, password or token itself");
        }
        return v;
    }

    public static boolean credentialsInUrl(String value) {
        return value != null && CREDENTIALS_IN_URL.matcher(value).find();
    }

    /** The partner id a channel expects: an X12 ISA qualifier and id for EDI, a client id for API, a user for SFTP. */
    public static void partnerIdentifier(Channel channel, String id) {
        boolean ok = switch (channel) {
            case EDI -> EDI_ID.matcher(id).matches();
            case API -> API_ID.matcher(id).matches();
            case SFTP -> SFTP_USER.matcher(id).matches();
            case PORTAL -> PORTAL_ID.matcher(id).matches();
        };
        if (!ok) {
            String expected = switch (channel) {
                case EDI -> "an ISA qualifier and id such as 02:GLFT (qualifier 01, 02 (SCAC), 08, 09, 12, 14 or ZZ; up to 15 upper-case letters or digits)";
                case API -> "an API client id (3-64 letters, digits, '.', '_' or '-')";
                case SFTP -> "an SFTP user name (lower-case, starts with a letter or '_', at most 32)";
                case PORTAL -> "a portal account code (upper-case letters, digits, '.', '_' or '-')";
            };
            throw new ApiException.BusinessRule("INVALID_PARTNER_IDENTIFIER", "For " + channel + " the partner identifier must be " + expected);
        }
    }

    public static boolean live(GovernedEntity e) {
        return LIVE.contains(e.getLifecycleStatus());
    }

    public static boolean pendingOrActive(GovernedEntity e) {
        return PENDING_OR_ACTIVE.contains(e.getLifecycleStatus());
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
