package com.rollingstone.scm.reference.functions;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.reference.model.CalendarException;

class CalendarRulesTest {

    static CalendarService.Rules monToFri(Map<LocalDate, CalendarException> exceptions) {
        boolean[] working = new boolean[8];
        for (int d = 1; d <= 5; d++) {
            working[d] = true;
        }
        return new CalendarService.Rules(working, exceptions);
    }

    @Test
    void weekendsAreNotWorkingDays() {
        CalendarService.Rules r = monToFri(Map.of());
        assertThat(r.day(LocalDate.of(2026, 12, 12)).working()).isFalse(); // Saturday
        assertThat(r.day(LocalDate.of(2026, 12, 14)).working()).isTrue();  // Monday
    }

    @Test
    void anExceptionOverridesTheWeekday() {
        LocalDate christmas = LocalDate.of(2026, 12, 25); // Friday
        LocalDate saturdayShift = LocalDate.of(2026, 12, 19);
        CalendarService.Rules r = monToFri(Map.of(
                christmas, new CalendarException("t", 1L, christmas, false, "Christmas Day"),
                saturdayShift, new CalendarException("t", 1L, saturdayShift, true, "Peak season shift")));
        assertThat(r.day(christmas).working()).isFalse();
        assertThat(r.day(christmas).reason()).isEqualTo("Christmas Day");
        assertThat(r.day(saturdayShift).working()).isTrue();
    }

    @Test
    void aCalendarWithoutWorkingWeekdaysIsDetected() {
        assertThat(new CalendarService.Rules(new boolean[8], Map.of()).anyWorkingWeekday()).isFalse();
        assertThat(monToFri(Map.of()).anyWorkingWeekday()).isTrue();
    }
}
