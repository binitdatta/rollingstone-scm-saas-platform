package com.rollingstone.scm.item.catalog.handlers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.rollingstone.scm.item.common.error.ApiException;
import com.rollingstone.scm.item.model.GovernedEntity;
import com.rollingstone.scm.item.model.GovernedEntity.Lifecycle;

/** Small, pure rules shared by the handlers (and unit-tested on their own). */
public final class Rules {

    /** Records that still count: an archived record is gone for good, everything else may come (back) into use. */
    public static final Set<Lifecycle> LIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE, Lifecycle.INACTIVE);
    public static final Set<Lifecycle> PENDING_OR_ACTIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE);

    public static final List<String> PRODUCT_TYPES = List.of("GENERAL_MERCHANDISE", "GROCERY", "FRESH", "FROZEN_FOOD", "APPAREL",
            "ELECTRONICS", "HOUSEHOLD_CHEMICALS", "HEALTH_BEAUTY", "INDUSTRIAL");
    public static final List<String> CHANNELS = List.of("STORES", "ECOMMERCE", "WHOLESALE", "MARKETPLACE");
    public static final List<String> STORAGE_CLASSES = List.of("AMBIENT", "CHILLED", "FROZEN", "HAZMAT", "HIGH_VALUE", "BULK", "OVERSIZE");
    /** UN hazard classes and divisions (the Orange Book). */
    public static final List<String> HAZARD_CLASSES = List.of("1.1", "1.2", "1.3", "1.4", "1.5", "1.6", "2.1", "2.2", "2.3", "3",
            "4.1", "4.2", "4.3", "5.1", "5.2", "6.1", "6.2", "7", "8", "9");
    /** Classes whose dangerous goods are assigned a packing group (degree of danger I > II > III). */
    static final Set<String> PACKING_GROUP_REQUIRED = Set.of("3", "4.1", "4.2", "4.3", "5.1", "6.1", "8");
    /** Classes that never have a packing group. 9 may or may not (UN3480 lithium batteries have none). */
    static final Set<String> PACKING_GROUP_NOT_APPLICABLE = Set.of("1.1", "1.2", "1.3", "1.4", "1.5", "1.6", "2.1", "2.2", "2.3", "5.2", "6.2", "7");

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

    public static void packingGroup(String hazardClass, String packingGroup) {
        if (packingGroup != null && PACKING_GROUP_NOT_APPLICABLE.contains(hazardClass)) {
            throw new ApiException.BusinessRule("PACKING_GROUP_NOT_APPLICABLE",
                    "Class " + hazardClass + " goods have no packing group; leave packingGroup empty");
        }
        if (packingGroup == null && PACKING_GROUP_REQUIRED.contains(hazardClass)) {
            throw new ApiException.BusinessRule("PACKING_GROUP_REQUIRED",
                    "Class " + hazardClass + " goods need a packing group (I = great, II = medium, III = minor danger)");
        }
    }

    /**
     * GS1 check digit: from the right, digits alternately weighted 3 and 1 (the check digit itself excluded); the
     * check digit brings the sum up to the next multiple of 10. Same rule for GTIN-8, -12 (UPC-A), -13 (EAN) and -14.
     */
    public static boolean gtinValid(String digits, int length) {
        if (digits == null || digits.length() != length || !digits.chars().allMatch(Character::isDigit)) {
            return false;
        }
        int sum = 0;
        for (int i = digits.length() - 2, w = 3; i >= 0; i--, w = 4 - w) {
            sum += (digits.charAt(i) - '0') * w;
        }
        return (10 - sum % 10) % 10 == digits.charAt(digits.length() - 1) - '0';
    }

    /** Length of a GTIN symbology, 0 for the others. */
    public static int gtinLength(String symbology) {
        return switch (symbology) {
            case "GTIN8" -> 8;
            case "GTIN12" -> 12;
            case "GTIN13" -> 13;
            case "GTIN14" -> 14;
            default -> 0;
        };
    }

    /** Half-open periods [from, to) with an open end when to is null. */
    public static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        return (aTo == null || bFrom.isBefore(aTo)) && (bTo == null || aFrom.isBefore(bTo));
    }

    public static boolean covers(LocalDate from, LocalDate to, LocalDate day) {
        return !day.isBefore(from) && (to == null || day.isBefore(to));
    }

    public static void period(LocalDate from, LocalDate to) {
        if (to != null && !to.isAfter(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "validTo (" + to + ") must be after validFrom (" + from + "); the period ends before validTo");
        }
    }

    public static boolean live(GovernedEntity e) {
        return LIVE.contains(e.getLifecycleStatus());
    }

    /** True when big is a whole multiple of small (both > 0). */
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
