package com.rollingstone.scm.customer.functions;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Pure date arithmetic for delivery promises (unit-tested on its own). */
public final class Promise {

    /** A weekly delivery window: weekday 1 = Monday .. 7 = Sunday, local wall-clock times. */
    public record Window(int weekday, LocalTime start, LocalTime end) {
    }

    /** A concrete window on a date. */
    public record Slot(LocalDate date, LocalTime start, LocalTime end) {
    }

    private Promise() {
    }

    /** {@code days} working days (Monday to Friday) after {@code from}; 0 = the same day. */
    public static LocalDate addWorkingDays(LocalDate from, int days) {
        LocalDate d = from;
        int left = days;
        while (left > 0) {
            d = d.plusDays(1);
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                left--;
            }
        }
        return d;
    }

    /**
     * The first window on or after {@code earliest}, looking at most {@code horizonDays} ahead. On the first day only
     * windows that end after {@code notBefore} count (same-day delivery ordered at 15:00 misses the 06:00-14:00 window);
     * null = any window of that day.
     */
    public static Optional<Slot> firstWindow(LocalDate earliest, LocalTime notBefore, List<Window> windows, int horizonDays) {
        for (int i = 0; i <= horizonDays && !windows.isEmpty(); i++) {
            LocalDate d = earliest.plusDays(i);
            int weekday = d.getDayOfWeek().getValue();
            LocalTime after = i == 0 ? notBefore : null;
            Optional<Window> w = windows.stream().filter(x -> x.weekday() == weekday && (after == null || x.end().isAfter(after)))
                    .min(Comparator.comparing(Window::start));
            if (w.isPresent()) {
                return Optional.of(new Slot(d, w.get().start(), w.get().end()));
            }
        }
        return Optional.empty();
    }
}
