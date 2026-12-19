package com.rollingstone.scm.inbound.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;

import com.rollingstone.scm.inbound.common.error.ApiException;

/** A purchase order as purchase-order-service returned it, reduced to what receiving needs. */
public record PoSnapshot(long id, String number, String status, String supplierCode, String supplierSiteCode, String legalEntityCode,
                         int revision, Map<Integer, Line> lines) {

    /** Orders goods may arrive against. */
    public static final Set<String> RECEIVABLE = Set.of("ISSUED", "ACKNOWLEDGED", "PARTIALLY_RECEIVED");

    public record Line(int number, String itemCode, String status, String uomCode, BigDecimal baseUnitsPerUom, BigDecimal openQty,
                       BigDecimal overReceiptPct, List<Schedule> schedules) {

        /** The schedule to receive against: the one named, or the first open one delivering to the facility. */
        public Schedule schedule(Integer scheduleNumber, String facility, String field) {
            for (Schedule s : schedules) {
                if (scheduleNumber != null ? s.number() == scheduleNumber : facility.equals(s.facilityCode()) && s.open()) {
                    if (!facility.equals(s.facilityCode())) {
                        throw new ApiException.BusinessRule("FACILITY_MISMATCH", field + ": delivery " + s.number() + " of line " + number
                                + " goes to " + s.facilityCode() + ", not " + facility);
                    }
                    return s;
                }
            }
            throw new ApiException.BusinessRule("UNKNOWN_SCHEDULE", field + ": line " + number + " has "
                    + (scheduleNumber != null ? "no delivery " + scheduleNumber : "no open delivery to " + facility));
        }

        /** Most that may still arrive: open quantity plus the over-receipt tolerance. */
        public BigDecimal maxQty(BigDecimal open) {
            return open.add(open.multiply(overReceiptPct).movePointLeft(2));
        }
    }

    public record Schedule(int number, String facilityCode, String status, BigDecimal openQty, LocalDate dueDate) {
        public boolean open() {
            return "OPEN".equals(status) || "PARTIAL".equals(status);
        }
    }

    public static PoSnapshot of(JsonNode po) {
        Map<Integer, Line> lines = new LinkedHashMap<>();
        for (JsonNode l : po.path("lines")) {
            List<Schedule> sched = new ArrayList<>();
            for (JsonNode s : l.path("schedules")) {
                String due = s.path("confirmedDeliveryDate").asString(null);
                if (due == null) {
                    due = s.path("requestedDeliveryDate").asString(null);
                }
                sched.add(new Schedule(s.path("scheduleNumber").asInt(), s.path("facilityCode").asString(null), s.path("status").asString(""),
                        dec(s.path("openQty")), due == null ? null : LocalDate.parse(due)));
            }
            int n = l.path("lineNumber").asInt();
            lines.put(n, new Line(n, l.path("itemCode").asString(null), l.path("status").asString(""), l.path("uomCode").asString(null),
                    l.path("baseUnitsPerUom").isNumber() ? dec(l.path("baseUnitsPerUom")) : BigDecimal.ONE, dec(l.path("openQty")),
                    dec(l.path("overReceiptPct")), sched));
        }
        return new PoSnapshot(po.path("id").asLong(), po.path("poNumber").asString(), po.path("status").asString(""),
                po.path("supplierCode").asString(null), po.path("supplierSiteCode").asString(null), po.path("legalEntityCode").asString(null),
                po.path("revision").asInt(0), lines);
    }

    public void requireReceivable(String field) {
        if (!RECEIVABLE.contains(status)) {
            throw new ApiException.BusinessRule("PO_NOT_RECEIVABLE", field + ": purchase order " + number + " is " + status
                    + "; goods arrive only against ISSUED, ACKNOWLEDGED or PARTIALLY_RECEIVED orders");
        }
    }

    public Line line(int lineNumber, String field) {
        Line l = lines.get(lineNumber);
        if (l == null) {
            throw new ApiException.BusinessRule("UNKNOWN_PO_LINE", field + ": purchase order " + number + " has no line " + lineNumber);
        }
        if ("CANCELLED".equals(l.status()) || "CLOSED".equals(l.status()) || "RECEIVED".equals(l.status())) {
            throw new ApiException.BusinessRule("PO_LINE_NOT_OPEN", field + ": line " + lineNumber + " of " + number + " is " + l.status());
        }
        return l;
    }

    private static BigDecimal dec(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) {
            return BigDecimal.ZERO;
        }
        return n.isNumber() ? n.decimalValue() : new BigDecimal(n.asString("0"));
    }
}
