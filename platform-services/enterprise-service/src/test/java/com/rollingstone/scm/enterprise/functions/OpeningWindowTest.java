package com.rollingstone.scm.enterprise.functions;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;

class OpeningWindowTest {

    private static OpeningWindow w(int day, String opens, String closes, boolean nextDay) {
        return new OpeningWindow(day, LocalTime.parse(opens), LocalTime.parse(closes), nextDay);
    }

    @Test
    void validWindowsAndWhyOthersAreNot() {
        assertThat(w(1, "06:00", "22:00", false).problem()).isNull();
        assertThat(w(1, "22:00", "06:00", true).problem()).isNull();
        assertThat(w(1, "22:00", "06:00", false).problem()).contains("nextDay=true");
        assertThat(w(1, "06:00", "22:00", true).problem()).contains("at most 24 hours");
        assertThat(w(1, "08:00", "08:00", false).problem()).contains("the same");
    }

    @Test
    void shiftsThatTouchDoNotOverlap() {
        assertThat(w(1, "06:00", "14:00", false).overlaps(w(1, "14:00", "22:00", false))).isFalse();
        assertThat(w(1, "06:00", "14:00", false).overlaps(w(1, "13:00", "15:00", false))).isTrue();
        assertThat(w(1, "06:00", "14:00", false).overlaps(w(2, "06:00", "14:00", false))).isFalse();
    }

    @Test
    void nightShiftRunsIntoTheNextDayAndSundayIntoMonday() {
        OpeningWindow mondayNight = w(1, "22:00", "06:00", true);
        assertThat(mondayNight.overlaps(w(2, "05:00", "07:00", false))).isTrue();
        assertThat(mondayNight.overlaps(w(2, "06:00", "14:00", false))).isFalse();
        OpeningWindow sundayNight = w(7, "22:00", "06:00", true);
        assertThat(sundayNight.overlaps(w(1, "05:00", "08:00", false))).isTrue();
        assertThat(sundayNight.covers(LocalDateTime.parse("2026-12-14T03:00"))).isTrue();   // a Monday
        assertThat(sundayNight.covers(LocalDateTime.parse("2026-12-14T06:00"))).isFalse();
    }

    @Test
    void coversIsInclusiveAtOpeningAndExclusiveAtClosing() {
        OpeningWindow monday = w(1, "06:00", "22:00", false);
        assertThat(monday.covers(LocalDateTime.parse("2026-12-14T06:00"))).isTrue();
        assertThat(monday.covers(LocalDateTime.parse("2026-12-14T21:59"))).isTrue();
        assertThat(monday.covers(LocalDateTime.parse("2026-12-14T22:00"))).isFalse();
        assertThat(monday.covers(LocalDateTime.parse("2026-12-15T10:00"))).isFalse();       // a Tuesday
    }
}
