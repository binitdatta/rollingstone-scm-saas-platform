package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;

/** The arithmetic of a load, free of database and time zone surprises. */
public final class LoadRules {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private LoadRules() {
    }

    /** What was counted at the door: packages = received + refused + missing, and damaged ones are among the received. */
    public record Count(int received, int damaged, int refused, int missing) {
        public boolean complete() {
            return damaged == 0 && refused == 0 && missing == 0;
        }
    }

    /** Null when the numbers cannot be true for that many packages. */
    public static Count count(int packages, int received, int damaged, int refused) {
        if (received < 0 || damaged < 0 || refused < 0 || damaged > received || (long) received + refused > packages) {
            return null;
        }
        return new Count(received, damaged, refused, packages - received - refused);
    }

    /** Whether an invoice may be paid without asking anyone: not more than the agreed price plus the tolerance in percent. */
    public static boolean withinTolerance(BigDecimal agreed, BigDecimal invoiced, BigDecimal percent) {
        return invoiced.compareTo(agreed.add(agreed.multiply(percent).divide(HUNDRED, 6, RoundingMode.HALF_UP))) <= 0;
    }

    /** A shipment's share of the freight cost, by weight. */
    public static BigDecimal share(BigDecimal cost, BigDecimal weight, BigDecimal total) {
        return total.signum() == 0 ? BigDecimal.ZERO : cost.multiply(weight).divide(total, 2, RoundingMode.HALF_UP);
    }

    /** The day it is where the day starts last, and where it starts first: a date people type is wrong only beyond these. */
    public static LocalDate earliestToday(Clock clock) {
        return LocalDate.now(clock.withZone(ZoneOffset.ofHours(-12)));
    }

    public static LocalDate latestToday(Clock clock) {
        return LocalDate.now(clock.withZone(ZoneOffset.ofHours(14)));
    }
}
