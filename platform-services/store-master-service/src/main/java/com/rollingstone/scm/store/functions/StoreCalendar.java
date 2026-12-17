package com.rollingstone.scm.store.functions;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Pure calendar arithmetic for store hours (unit-tested on its own): a week of windows per type, overridden on single
 * dates by exceptions. All times are the store's local wall-clock time.
 */
public final class StoreCalendar {

    /** A weekly window: weekday 1 = Monday .. 7 = Sunday, [opens, closes). */
    public record Weekly(int weekday, String type, LocalTime opens, LocalTime closes) {
    }

    /** A date with other hours of one type: closed all day, or open [opens, closes). */
    public record Exception(LocalDate date, String type, boolean closed, LocalTime opens, LocalTime closes) {
    }

    public record Span(LocalTime opens, LocalTime closes) {

        public boolean contains(LocalTime t) {
            return !t.isBefore(opens) && t.isBefore(closes);
        }

        public boolean holds(LocalTime start, LocalTime end) {
            return !start.isBefore(opens) && !end.isAfter(closes);
        }
    }

    /** The hours of one type on one date, and where they come from: WEEKLY, EXCEPTION or NONE (no window that weekday). */
    public record Day(LocalDate date, String type, List<Span> spans, String source) {

        public boolean closed() {
            return spans.isEmpty();
        }
    }

    private StoreCalendar() {
    }

    public static Day day(LocalDate date, String type, List<Weekly> weekly, List<Exception> exceptions) {
        Optional<Exception> ex = exceptions.stream().filter(e -> e.date().equals(date) && e.type().equals(type)).findFirst();
        if (ex.isPresent()) {
            Exception e = ex.get();
            return new Day(date, type, e.closed() ? List.of() : List.of(new Span(e.opens(), e.closes())), "EXCEPTION");
        }
        int weekday = date.getDayOfWeek().getValue();
        List<Span> spans = weekly.stream().filter(w -> w.weekday() == weekday && w.type().equals(type))
                .sorted(Comparator.comparing(Weekly::opens)).map(w -> new Span(w.opens(), w.closes())).toList();
        return new Day(date, type, spans, spans.isEmpty() ? "NONE" : "WEEKLY");
    }

    public static boolean openAt(LocalDateTime local, String type, List<Weekly> weekly, List<Exception> exceptions) {
        return day(local.toLocalDate(), type, weekly, exceptions).spans().stream().anyMatch(s -> s.contains(local.toLocalTime()));
    }

    /** The next moment it opens after {@code local}, within {@code horizonDays}; empty when it stays closed. */
    public static Optional<LocalDateTime> nextOpening(LocalDateTime local, String type, List<Weekly> weekly, List<Exception> exceptions,
                                                      int horizonDays) {
        for (int i = 0; i <= horizonDays; i++) {
            LocalDate d = local.toLocalDate().plusDays(i);
            for (Span s : day(d, type, weekly, exceptions).spans()) {
                LocalDateTime at = d.atTime(s.opens());
                if (at.isAfter(local)) {
                    return Optional.of(at);
                }
            }
        }
        return Optional.empty();
    }
}
