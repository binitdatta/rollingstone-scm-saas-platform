package com.rollingstone.scm.store.catalog.handlers;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.store.common.error.ApiException;
import com.rollingstone.scm.store.functions.StoreCalendar;
import com.rollingstone.scm.store.model.RetailStore.StoreStatus;

class StoreRulesTest {

    private static String code(Runnable r) {
        try {
            r.run();
            return null;
        } catch (ApiException e) {
            return e.errorCode();
        }
    }

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    private static LocalTime t(String s) {
        return LocalTime.parse(s);
    }

    @Test
    void orderQuantityFillsUpToMaxInWholeMultiples() {
        // 20 on hand, reorder at 36, max 96, cases of 12: 76 short -> 7 cases = 84
        assertThat(Rules.orderQuantity(d("20"), d("36"), d("96"), d("12"))).isEqualByComparingTo("84");
        // exactly at the reorder point still orders
        assertThat(Rules.orderQuantity(d("36"), d("36"), d("96"), d("12"))).isEqualByComparingTo("60");
        // above the reorder point: nothing
        assertThat(Rules.orderQuantity(d("37"), d("36"), d("96"), d("12"))).isEqualByComparingTo("0");
        // nothing on hand, gap is a whole multiple
        assertThat(Rules.orderQuantity(d("0"), d("48"), d("240"), d("24"))).isEqualByComparingTo("240");
    }

    @Test
    void multipleOfCasePack() {
        assertThat(Rules.multipleOf(d("24"), d("12"))).isTrue();
        assertThat(Rules.multipleOf(d("18"), d("12"))).isFalse();
        assertThat(Rules.multipleOf(d("12"), d("0"))).isFalse();
    }

    @Test
    void peakLoadOnlyAddsPlacementsThatShareDays() {
        LocalDate jan = LocalDate.parse("2027-01-01");
        LocalDate feb = LocalDate.parse("2027-02-01");
        // 100 until Jan 31, then 150 from Feb 1: never 250 at once
        assertThat(Rules.peakLoad(List.of(new Rules.Load(jan, feb.minusDays(1), 100), new Rules.Load(feb, null, 150)))).isEqualTo(150);
        // an open-ended 100 and 150 from Feb 1: 250 from Feb 1
        assertThat(Rules.peakLoad(List.of(new Rules.Load(jan, null, 100), new Rules.Load(feb, null, 150)))).isEqualTo(250);
        assertThat(Rules.peakLoad(List.of())).isZero();
    }

    @Test
    void timeWindowsTouchWithoutOverlapping() {
        assertThat(Rules.overlaps(t("06:00"), t("08:00"), t("08:00"), t("10:00"))).isFalse();
        assertThat(Rules.overlaps(t("06:00"), t("08:30"), t("08:00"), t("10:00"))).isTrue();
        assertThat(Rules.inside(t("06:00"), t("08:00"), t("05:00"), t("11:00"))).isTrue();
        assertThat(Rules.inside(t("10:00"), t("12:00"), t("05:00"), t("11:00"))).isFalse();
        assertThat(code(() -> Rules.window(t("10:00"), t("10:00"), "opensAt", "closesAt"))).isEqualTo("INVALID_WINDOW");
    }

    @Test
    void periodsAreInclusive() {
        LocalDate a = LocalDate.parse("2026-01-01");
        LocalDate b = LocalDate.parse("2026-06-30");
        assertThat(Rules.overlaps(a, b, b, null)).isTrue();
        assertThat(Rules.overlaps(a, b, b.plusDays(1), null)).isFalse();
        assertThat(code(() -> Rules.period(b, a))).isEqualTo("INVALID_PERIOD");
    }

    @Test
    void timeZonesAreIanaRegions() {
        assertThat(Rules.timeZone("America/Chicago").getId()).isEqualTo("America/Chicago");
        assertThat(code(() -> Rules.timeZone("+05:00"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("Etc/GMT+5"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("UTC"))).isEqualTo("INVALID_TIME_ZONE");
    }

    @Test
    void oneOfNamesTheField() {
        assertThat(Rules.oneOf("open", StoreStatus.class, "storeStatus")).isEqualTo(StoreStatus.OPEN);
        assertThat(code(() -> Rules.oneOf("SHUT", StoreStatus.class, "storeStatus"))).isEqualTo("UNKNOWN_STORE_STATUS");
        assertThat(code(() -> Rules.oneOf("DRONE", Rules.REGION_SERVICES, "serviceType"))).isEqualTo("UNKNOWN_SERVICE_TYPE");
    }

    @Test
    void postalCodesAreCompared() {
        assertThat(Rules.postal("m4 3ah")).isEqualTo("M43AH");
        assertThat(Rules.postal("60603-1234")).isEqualTo("606031234");
    }

    @Test
    void calendarAppliesExceptions() {
        List<StoreCalendar.Weekly> week = List.of(
                new StoreCalendar.Weekly(4, "CUSTOMER", t("07:00"), t("22:00")),     // Thursday
                new StoreCalendar.Weekly(5, "CUSTOMER", t("07:00"), t("22:00")),     // Friday
                new StoreCalendar.Weekly(5, "RECEIVING", t("05:00"), t("11:00")));
        List<StoreCalendar.Exception> ex = List.of(
                new StoreCalendar.Exception(LocalDate.parse("2026-12-24"), "CUSTOMER", false, t("07:00"), t("16:00")),
                new StoreCalendar.Exception(LocalDate.parse("2026-12-25"), "CUSTOMER", true, null, null));
        // Christmas Eve (Thursday): shorter hours
        StoreCalendar.Day eve = StoreCalendar.day(LocalDate.parse("2026-12-24"), "CUSTOMER", week, ex);
        assertThat(eve.source()).isEqualTo("EXCEPTION");
        assertThat(eve.spans()).containsExactly(new StoreCalendar.Span(t("07:00"), t("16:00")));
        // Christmas Day (Friday): closed for customers, receiving untouched by the CUSTOMER exception
        assertThat(StoreCalendar.day(LocalDate.parse("2026-12-25"), "CUSTOMER", week, ex).closed()).isTrue();
        assertThat(StoreCalendar.day(LocalDate.parse("2026-12-25"), "RECEIVING", week, ex).closed()).isFalse();
        // a Saturday has no window at all
        assertThat(StoreCalendar.day(LocalDate.parse("2026-12-26"), "CUSTOMER", week, ex).source()).isEqualTo("NONE");
        // open at 15:59 on Christmas Eve, closed at 16:00; next opening after that is Thursday Dec 31 (Friday Christmas closed, no weekend windows)
        assertThat(StoreCalendar.openAt(LocalDateTime.parse("2026-12-24T15:59"), "CUSTOMER", week, ex)).isTrue();
        assertThat(StoreCalendar.openAt(LocalDateTime.parse("2026-12-24T16:00"), "CUSTOMER", week, ex)).isFalse();
        assertThat(StoreCalendar.nextOpening(LocalDateTime.parse("2026-12-24T16:00"), "CUSTOMER", week, ex, 14))
                .contains(LocalDateTime.parse("2026-12-31T07:00"));
    }
}
