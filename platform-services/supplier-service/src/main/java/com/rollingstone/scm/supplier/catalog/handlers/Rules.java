package com.rollingstone.scm.supplier.catalog.handlers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import com.rollingstone.scm.supplier.common.error.ApiException;
import com.rollingstone.scm.supplier.model.GovernedEntity;
import com.rollingstone.scm.supplier.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.supplier.model.SupplierIntegrationProfile.Channel;
import com.rollingstone.scm.supplier.model.SupplierRiskAssessment.RiskLevel;

/** Small, pure rules shared by the handlers (and unit-tested on their own). */
public final class Rules {

    /** Records that still count: an archived record is gone for good, everything else may come (back) into use. */
    public static final Set<Lifecycle> LIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE, Lifecycle.INACTIVE);
    public static final Set<Lifecycle> PENDING_OR_ACTIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE);

    public static final List<String> ADDRESS_TYPES = List.of("REGISTERED", "SHIPPING", "BILLING", "REMITTANCE");
    public static final List<String> CONTACT_ROLES = List.of("COMMERCIAL", "ESCALATION", "QUALITY", "LOGISTICS", "FINANCE", "TECHNICAL");
    public static final List<String> CERTIFICATE_TYPES = List.of("ISO_9001", "ISO_14001", "ISO_45001", "ISO_22000", "FSSC_22000", "BRCGS",
            "IATF_16949", "PRODUCT_SAFETY", "ORGANIC", "FAIR_TRADE", "LIABILITY_INSURANCE", "CONFLICT_MINERALS", "OTHER");

    /**
     * A masked account shows at most its last 4 characters: {@code ****6789}, or an IBAN head and tail
     * {@code DE89****3000}. Anything more would be the account number itself, which belongs to the payment provider.
     */
    private static final Pattern MASKED = Pattern.compile("^([A-Z]{2}[0-9]{2})?\\*{4,}[0-9A-Z]{4}$");
    /** A reference into a secrets store, never the secret or the number itself. */
    private static final Pattern SECRET_REF = Pattern.compile("^(vault|secret)://[A-Za-z0-9/_.:-]{3,240}$");
    private static final Pattern EDI_ID = Pattern.compile("^(01|08|09|12|14|ZZ):[A-Z0-9]{1,15}$");
    private static final Pattern API_ID = Pattern.compile("^[A-Za-z0-9._-]{3,128}$");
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

    public static void maskedAccount(String masked) {
        if (masked == null || !MASKED.matcher(masked.trim()).matches()) {
            throw new ApiException.BusinessRule("ACCOUNT_NOT_MASKED", "maskedAccount must hide all but the last 4 characters, e.g. ****6789"
                    + " or DE89****3000. The full account number is held by the payment provider (paymentProviderRef), never here.");
        }
    }

    public static boolean secretReference(String value) {
        return value != null && SECRET_REF.matcher(value).matches();
    }

    /** null stays null; anything else must be a vault reference. */
    public static String secretRef(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.trim();
        if (!secretReference(v)) {
            throw new ApiException.BusinessRule("SECRET_NOT_REFERENCE", field + " must be a reference into the secrets vault, e.g."
                    + " vault://suppliers/acme/tax-id - never the secret or the number itself");
        }
        return v;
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
                case EDI -> "an ISA qualifier and id such as ZZ:ACMESUPP01 (qualifier 01, 08, 09, 12, 14 or ZZ; up to 15 upper-case letters or digits)";
                case API -> "an API client id (3-128 letters, digits, '.', '_' or '-')";
                case SFTP -> "an SFTP user name (lower-case, starts with a letter or '_', at most 32)";
                case PORTAL -> "a portal account code (upper-case letters, digits, '.', '_' or '-')";
            };
            throw new ApiException.BusinessRule("INVALID_PARTNER_IDENTIFIER", "For " + channel + " the partner identifier must be " + expected);
        }
    }

    /** The level a score falls into: below 25 LOW, below 50 MEDIUM, below 75 HIGH, else CRITICAL. */
    public static RiskLevel levelFor(BigDecimal score) {
        if (score.compareTo(BigDecimal.valueOf(25)) < 0) {
            return RiskLevel.LOW;
        }
        if (score.compareTo(BigDecimal.valueOf(50)) < 0) {
            return RiskLevel.MEDIUM;
        }
        return score.compareTo(BigDecimal.valueOf(75)) < 0 ? RiskLevel.HIGH : RiskLevel.CRITICAL;
    }

    public static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        return (aTo == null || bFrom.isBefore(aTo)) && (bTo == null || aFrom.isBefore(bTo));
    }

    public static boolean overlaps(Instant aFrom, Instant aTo, Instant bFrom, Instant bTo) {
        return (aTo == null || bFrom.isBefore(aTo)) && (bTo == null || aFrom.isBefore(bTo));
    }

    /** Half-open: from &lt;= day &lt; to (to null = open-ended). */
    public static boolean covers(LocalDate from, LocalDate to, LocalDate day) {
        return !day.isBefore(from) && (to == null || day.isBefore(to));
    }

    public static boolean covers(Instant from, Instant to, Instant at) {
        return !at.isBefore(from) && (to == null || at.isBefore(to));
    }

    public static void period(LocalDate from, LocalDate to, String fromName, String toName) {
        if (to != null && !to.isAfter(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", toName + " (" + to + ") must be after " + fromName + " (" + from + ")");
        }
    }

    public static void period(Instant from, Instant to) {
        if (to != null && !to.isAfter(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "validTo (" + to + ") must be after validFrom (" + from + ")");
        }
    }

    public static boolean live(GovernedEntity e) {
        return LIVE.contains(e.getLifecycleStatus());
    }

    public static boolean wholeMultiple(BigDecimal big, BigDecimal small) {
        return big.remainder(small).signum() == 0;
    }

    /** A decimal without trailing zeros and never in E-notation (12.000000 -> 12, 1200 stays 1200). For views and JSON. */
    public static BigDecimal num(BigDecimal d) {
        return d == null ? null : new BigDecimal(d.stripTrailingZeros().toPlainString());
    }

    public static String plain(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().toPlainString();
    }
}
