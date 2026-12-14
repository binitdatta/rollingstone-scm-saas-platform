package com.rollingstone.scm.enterprise.functions;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * One opening window of a facility, as minutes of the ISO week (Monday 00:00 = 0, a week = 10080 minutes). A window
 * with {@code nextDay} runs past midnight into the next day; Sunday night windows wrap into Monday morning. Working on
 * the week as a circle makes both checks below one line each.
 */
public record OpeningWindow(int weekday, LocalTime opens, LocalTime closes, boolean nextDay) {

    public static final int WEEK = 7 * 24 * 60;

    public OpeningWindow {
        if (weekday < 1 || weekday > 7) {
            throw new IllegalArgumentException("weekday must be 1 (Monday) .. 7 (Sunday)");
        }
    }

    /** Null when valid, else why not. */
    public String problem() {
        if (opens.equals(closes)) {
            return "opensAt and closesAt are the same; for a 24-hour day use 00:00 - 23:59";
        }
        if (!nextDay && closes.isBefore(opens)) {
            return "closesAt " + closes + " is before opensAt " + opens + "; set nextDay=true for a window past midnight";
        }
        if (nextDay && !closes.isBefore(opens)) {
            return "nextDay=true needs closesAt before opensAt (e.g. 22:00 - 06:00); a window may last at most 24 hours";
        }
        return null;
    }

    public int start() {
        return (weekday - 1) * 1440 + opens.getHour() * 60 + opens.getMinute();
    }

    public int end() {
        return start() + minutes();
    }

    public int minutes() {
        int m = closes.getHour() * 60 + closes.getMinute() - (opens.getHour() * 60 + opens.getMinute());
        return nextDay ? m + 1440 : m;
    }

    /** True when the two windows share at least one minute (touching ends, 14:00-18:00 and 18:00-22:00, do not). */
    public boolean overlaps(OpeningWindow o) {
        for (int shift : new int[] {-WEEK, 0, WEEK}) {
            if (start() < o.end() + shift && o.start() + shift < end()) {
                return true;
            }
        }
        return false;
    }

    /** True when the facility is open at this local date-time (in the facility's own time zone). */
    public boolean covers(LocalDateTime local) {
        DayOfWeek d = local.getDayOfWeek();
        int minute = (d.getValue() - 1) * 1440 + local.getHour() * 60 + local.getMinute();
        for (int shift : new int[] {0, WEEK}) {
            if (start() <= minute + shift && minute + shift < end()) {
                return true;
            }
        }
        return false;
    }
}
