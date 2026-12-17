package com.rollingstone.scm.warehouse.catalog.handlers;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.model.GovernedEntity;
import com.rollingstone.scm.warehouse.model.GovernedEntity.Lifecycle;
import com.rollingstone.scm.warehouse.model.LabelTemplate;
import com.rollingstone.scm.warehouse.model.WarehouseStrategy.StrategyType;

/** Small, pure rules shared by the handlers (and unit-tested on their own). */
public final class Rules {

    /** Records that still count: an archived record is gone for good, everything else may come (back) into use. */
    public static final Set<Lifecycle> LIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE, Lifecycle.INACTIVE);
    public static final Set<Lifecycle> PENDING_OR_ACTIVE = EnumSet.of(Lifecycle.DRAFT, Lifecycle.ACTIVE);

    public static final List<String> RACK_TYPES = List.of("SELECTIVE", "DOUBLE_DEEP", "DRIVE_IN", "PUSH_BACK", "PALLET_FLOW", "CARTON_FLOW",
            "SHELVING", "CANTILEVER", "MEZZANINE");
    public static final List<String> OPERATION_TYPES = List.of("RECEIVING", "PUTAWAY", "REPLENISHMENT", "PICKING", "PACKING", "SHIPPING",
            "COUNTING", "RETURNS", "VALUE_ADDED");
    public static final List<String> STATION_TYPES = List.of("SINGLES", "MULTI_ITEM", "OVERSIZE", "VALUE_ADDED", "RETURNS");
    /** How a picker walks a path: in the step order as recorded, or one of the classic routing heuristics. */
    public static final List<String> PICK_PATH_STRATEGIES = List.of("SEQUENCE", "SERPENTINE", "RETURN", "MIDPOINT", "LARGEST_GAP");
    public static final List<String> LABEL_TYPES = List.of("CARTON", "PALLET", "SHIPPING", "LOCATION", "LPN", "COMPLIANCE");

    /** The methods each strategy type knows ({@code rules.method}). */
    public static final Map<StrategyType, List<String>> STRATEGY_METHODS = methods();

    /** s3://bucket/key or a relative object key such as labels/acme/carton-v2.zpl; no host names with credentials. */
    private static final Pattern OBJECT_KEY = Pattern.compile("^(s3://[a-z0-9][a-z0-9.-]{1,62}/)?[A-Za-z0-9][A-Za-z0-9/_.-]{0,440}$");

    private Rules() {
    }

    private static Map<StrategyType, List<String>> methods() {
        Map<StrategyType, List<String>> m = new LinkedHashMap<>();
        m.put(StrategyType.PUTAWAY, List.of("FIXED_LOCATION", "NEAREST_EMPTY", "CONSOLIDATE", "ZONE_BY_VELOCITY"));
        m.put(StrategyType.ALLOCATION, List.of("FIFO", "FEFO", "LIFO", "LEAST_QUANTITY"));
        m.put(StrategyType.PICKING, List.of("DISCRETE", "BATCH", "ZONE", "CLUSTER", "WAVE"));
        m.put(StrategyType.REPLENISHMENT, List.of("MIN_MAX", "DEMAND", "TOP_OFF"));
        return Map.copyOf(m);
    }

    public static String oneOf(String value, Collection<String> allowed, String field) {
        String v = value == null ? null : value.trim().toUpperCase(Locale.ROOT);
        if (v == null || !allowed.contains(v)) {
            throw new ApiException.BusinessRule("UNKNOWN_" + field.replaceAll("([a-z])([A-Z])", "$1_$2").toUpperCase(Locale.ROOT),
                    field + " must be one of " + String.join(", ", allowed) + " (got '" + value + "')");
        }
        return v;
    }

    public static <E extends Enum<E>> E oneOf(String value, Class<E> type, String field) {
        List<String> names = java.util.Arrays.stream(type.getEnumConstants()).map(Enum::name).toList();
        return Enum.valueOf(type, oneOf(value, names, field));
    }

    /** null stays null (not given); a value must be greater than zero. */
    public static BigDecimal positive(BigDecimal value, String field) {
        if (value != null && value.signum() <= 0) {
            throw new ApiException.BusinessRule("NOT_POSITIVE", field + " must be greater than 0 (got " + value.toPlainString() + ")");
        }
        return value;
    }

    public static Integer positive(Integer value, String field) {
        if (value != null && value <= 0) {
            throw new ApiException.BusinessRule("NOT_POSITIVE", field + " must be greater than 0 (got " + value + ")");
        }
        return value;
    }

    /** An IANA time zone id (America/Chicago); offsets such as +01:00 are refused because they ignore daylight saving. */
    public static String timeZone(String value) {
        String v = value == null ? "" : value.trim();
        try {
            if (!v.contains("/") || !ZoneId.getAvailableZoneIds().contains(v)) {
                throw new DateTimeException(v);
            }
            return ZoneId.of(v).getId();
        } catch (DateTimeException e) {
            throw new ApiException.BusinessRule("INVALID_TIME_ZONE", "timeZone must be an IANA time zone such as America/Chicago or Europe/London"
                    + " (got '" + value + "')");
        }
    }

    /** A JSON object (not an array, string or number). */
    public static JsonNode object(JsonNode value, String field, boolean required) {
        if (value == null || value.isNull()) {
            if (required) {
                throw new ApiException.BusinessRule("JSON_OBJECT_REQUIRED", field + " must be a JSON object");
            }
            return null;
        }
        if (!value.isObject()) {
            throw new ApiException.BusinessRule("JSON_OBJECT_REQUIRED", field + " must be a JSON object such as {\"method\": \"FEFO\"}");
        }
        return value;
    }

    /** A strategy's rules name a method its type knows: {"method": "FEFO", ...}. */
    public static String strategyMethod(StrategyType type, JsonNode rules) {
        object(rules, "rules", true);
        String method = rules.path("method").asString("");
        List<String> allowed = STRATEGY_METHODS.get(type);
        if (!allowed.contains(method)) {
            throw new ApiException.BusinessRule("UNKNOWN_STRATEGY_METHOD", "rules.method of a " + type + " strategy must be one of "
                    + String.join(", ", allowed) + " (got '" + method + "')");
        }
        return method;
    }

    /** "cutoffTime" in release rules, if given, is a wall-clock time HH:mm in the warehouse's time zone. */
    public static void cutoffTime(JsonNode releaseRules) {
        if (releaseRules == null || !releaseRules.has("cutoffTime")) {
            return;
        }
        String t = releaseRules.path("cutoffTime").asString("");
        try {
            if (t.length() != 5) {
                throw new DateTimeParseException(t, t, 0);
            }
            LocalTime.parse(t);
        } catch (DateTimeParseException e) {
            throw new ApiException.BusinessRule("INVALID_CUTOFF_TIME", "releaseRules.cutoffTime must be HH:mm, e.g. 16:30 (got '" + t + "')");
        }
    }

    /** The layout file's key in object storage; its extension matches the format (.zpl for ZPL, .pdf for PDF). */
    public static void objectKey(String key, LabelTemplate.Format format) {
        if (key == null || !OBJECT_KEY.matcher(key).matches() || key.contains("..")) {
            throw new ApiException.BusinessRule("INVALID_OBJECT_KEY", "templateObjectKey must be an object-store key such as"
                    + " labels/acme/carton.zpl or s3://scm-labels/acme/carton.zpl (letters, digits, '/', '_', '.', '-')");
        }
        String lower = key.toLowerCase(Locale.ROOT);
        if ((format == LabelTemplate.Format.ZPL && !lower.endsWith(".zpl")) || (format == LabelTemplate.Format.PDF && !lower.endsWith(".pdf"))) {
            throw new ApiException.BusinessRule("TEMPLATE_FORMAT_MISMATCH", "A " + format + " template must be a ." + format.name().toLowerCase(Locale.ROOT)
                    + " file (templateObjectKey " + key + ")");
        }
    }

    public static boolean overlaps(Instant aFrom, Instant aTo, Instant bFrom, Instant bTo) {
        return (aTo == null || bFrom.isBefore(aTo)) && (bTo == null || aFrom.isBefore(bTo));
    }

    public static boolean covers(Instant from, Instant to, Instant at) {
        return !at.isBefore(from) && (to == null || at.isBefore(to));
    }

    public static void period(Instant from, Instant to) {
        if (to != null && !to.isAfter(from)) {
            throw new ApiException.BusinessRule("INVALID_PERIOD", "effectiveTo (" + to + ") must be after effectiveFrom (" + from + ")");
        }
    }

    public static boolean live(GovernedEntity e) {
        return LIVE.contains(e.getLifecycleStatus());
    }

    /** m³ held by a box of the given inside dimensions in millimetres. */
    public static BigDecimal cubicMetres(BigDecimal lengthMm, BigDecimal widthMm, BigDecimal heightMm) {
        return lengthMm.multiply(widthMm).multiply(heightMm).movePointLeft(9);
    }

    /** A decimal without trailing zeros and never in E-notation (12.000000 -> 12, 1200 stays 1200). For views and JSON. */
    public static BigDecimal num(BigDecimal d) {
        return d == null ? null : new BigDecimal(d.stripTrailingZeros().toPlainString());
    }

    public static String plain(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().toPlainString();
    }
}
