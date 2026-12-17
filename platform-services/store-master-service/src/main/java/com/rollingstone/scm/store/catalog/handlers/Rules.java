package com.rollingstone.scm.store.catalog.handlers;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.model.GovernedEntity;
import com.rollingstone.scm.store.model.GovernedEntity.Lifecycle;

/** Small, pure rules shared by the handlers and the read models (and unit-tested on their own). */
public final class Rules {

    /** Records that still count: an archived record is gone for good, everything else may come (back) into use. */
    public static final Set<Lifecycle> LIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE, Lifecycle.INACTIVE);
    public static final Set<Lifecycle> PENDING_OR_ACTIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE);

    public static final List<String> CLUSTER_TYPES = List.of("REGION", "PRICE_ZONE", "PLANOGRAM", "CLIMATE", "REPLENISHMENT", "DEMOGRAPHIC");
    public static final List<String> CONTACT_ROLES = List.of("STORE_MANAGER", "ASSISTANT_MANAGER", "RECEIVING", "PICKUP_DESK", "FACILITIES",
            "LOSS_PREVENTION");
    public static final List<String> WINDOW_TYPES = List.of("CUSTOMER", "FULFILLMENT", "RECEIVING");
    public static final List<String> VERIFICATION_METHODS = List.of("ORDER_CODE", "QR_CODE", "ID_CHECK", "SIGNATURE");
    /** Services a customer's postal code decides: which store picks, ships or hands over the order. */
    public static final List<String> REGION_SERVICES = List.of("SAME_DAY", "SHIP_FROM_STORE", "BOPIS", "CURBSIDE");
    /** Areas shelves may stand in: not the pickup staging or the returns cage. */
    public static final Set<String> SHELF_AREAS = Set.of("SALES_FLOOR", "BACKROOM", "COLD");
    /** Without a dock a store is delivered from the kerb: by a box truck or pup trailer of at most this length. */
    public static final BigDecimal MAX_TRAILER_WITHOUT_DOCK_FT = new BigDecimal("28");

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

    /** Periods are inclusive (valid_to is the last day); null = open. */
    public static boolean overlaps(LocalDate aFrom, LocalDate aTo, LocalDate bFrom, LocalDate bTo) {
        return (aTo == null || !bFrom.isAfter(aTo)) && (bTo == null || !aFrom.isAfter(bTo));
    }

    public static boolean covers(LocalDate from, LocalDate to, LocalDate day) {
        return !day.isBefore(from) && (to == null || !day.isAfter(to));
    }

    public static void period(LocalDate from, LocalDate to) {
        if (to != null && to.isBefore(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "validTo (" + to + ") must not be before validFrom (" + from + ")");
        }
    }

    /** Wall-clock windows [start, end) on one day: 06:00-08:00 and 08:00-10:00 touch without overlapping. */
    public static boolean overlaps(LocalTime aStart, LocalTime aEnd, LocalTime bStart, LocalTime bEnd) {
        return aStart.isBefore(bEnd) && bStart.isBefore(aEnd);
    }

    /** True when [start, end) lies inside [outerStart, outerEnd). */
    public static boolean inside(LocalTime start, LocalTime end, LocalTime outerStart, LocalTime outerEnd) {
        return !start.isBefore(outerStart) && !end.isAfter(outerEnd);
    }

    public static void window(LocalTime start, LocalTime end, String startField, String endField) {
        if (!start.isBefore(end)) {
            throw new ApiException.BusinessRule("INVALID_WINDOW", startField + " (" + start + ") must be before " + endField + " (" + end
                    + "); a window ends on the day it starts");
        }
    }

    /** A postal code as service regions compare it: upper-case, without spaces or dashes ("ls1 4ap" -> "LS14AP"). */
    public static String postal(String postalCode) {
        return postalCode == null ? null : postalCode.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /**
     * An IANA region id such as America/Chicago or Europe/London: a store is somewhere, and only a region knows its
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

    /**
     * What to order so that stock gets back to the maximum: max - onHand, rounded UP to the order multiple (a case of 12
     * is never split). Zero when stock is above the reorder point.
     */
    public static BigDecimal orderQuantity(BigDecimal onHand, BigDecimal reorderPoint, BigDecimal max, BigDecimal multiple) {
        if (onHand.compareTo(reorderPoint) > 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal gap = max.subtract(onHand);
        if (gap.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return gap.divide(multiple, 0, RoundingMode.CEILING).multiply(multiple);
    }

    /** A quantity that takes up room for a period (a placement on a shelf): to = last day, null = open. */
    public record Load(LocalDate from, LocalDate to, long quantity) {
    }

    /**
     * The most a set of periods ever holds at once. Loads only add up on days they share; the peak is always on a day
     * one of them starts, so it is enough to look at those days.
     */
    public static long peakLoad(Collection<Load> loads) {
        long peak = 0;
        for (Load start : loads) {
            long sum = loads.stream().filter(l -> covers(l.from(), l.to(), start.from())).mapToLong(Load::quantity).sum();
            peak = Math.max(peak, sum);
        }
        return peak;
    }

    /** True when x is a whole multiple of unit (24 of a case of 12, not 18). */
    public static boolean multipleOf(BigDecimal x, BigDecimal unit) {
        return unit.signum() > 0 && x.remainder(unit).signum() == 0;
    }

    public static boolean live(GovernedEntity e) {
        return LIVE.contains(e.getLifecycleStatus());
    }

    public static boolean pendingOrActive(GovernedEntity e) {
        return PENDING_OR_ACTIVE.contains(e.getLifecycleStatus());
    }

    /** A decimal without trailing zeros and never in E-notation (12.000000 -> 12). For views and JSON. */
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
