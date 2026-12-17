package com.rollingstone.scm.customer.catalog.handlers;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.customer.common.error.ApiException;
import com.rollingstone.scm.customer.functions.Promise;
import com.rollingstone.scm.customer.model.Customer;
import com.rollingstone.scm.customer.model.CustomerAccount.AccountType;
import com.rollingstone.scm.customer.model.GovernedEntity.Lifecycle;

class CustomerRulesTest {

    private static String code(Runnable r) {
        try {
            r.run();
            return null;
        } catch (ApiException e) {
            return e.errorCode();
        }
    }

    @Test
    void timeZoneMustBeAnIanaRegion() {
        assertThat(Rules.timeZone("America/Chicago").getId()).isEqualTo("America/Chicago");
        assertThat(code(() -> Rules.timeZone("+01:00"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("UTC"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("Etc/GMT+5"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("Mars/Olympus"))).isEqualTo("INVALID_TIME_ZONE");
    }

    @Test
    void privacyRequestIsDueInThirtyDaysAndAtMostNinety() {
        Instant received = Instant.parse("2026-12-01T09:00:00Z");
        assertThat(Rules.privacyDueAt(received, null)).isEqualTo(received.plus(Duration.ofDays(30)));
        assertThat(Rules.privacyDueAt(received, received.plus(Duration.ofDays(90)))).isEqualTo(received.plus(Duration.ofDays(90)));
        assertThat(code(() -> Rules.privacyDueAt(received, received.plus(Duration.ofDays(91))))).isEqualTo("DUE_DATE_TOO_LATE");
        assertThat(code(() -> Rules.privacyDueAt(received, received))).isEqualTo("INVALID_DUE_DATE");
    }

    @Test
    void periodsAreInclusive() {
        LocalDate jan1 = LocalDate.parse("2027-01-01");
        LocalDate jan31 = LocalDate.parse("2027-01-31");
        assertThat(Rules.covers(jan1, jan31, jan31)).isTrue();
        assertThat(Rules.covers(jan1, jan31, jan31.plusDays(1))).isFalse();
        assertThat(Rules.overlaps(jan1, jan31, jan31, null)).isTrue();            // the last day is shared
        assertThat(Rules.overlaps(jan1, jan31, jan31.plusDays(1), null)).isFalse();
        Rules.period(jan1, jan1);                                                  // one day is a period
        assertThat(code(() -> Rules.period(jan31, jan1))).isEqualTo("INVALID_PERIOD");
    }

    @Test
    void deliveryWindowsMayTouchButNotOverlap() {
        LocalTime six = LocalTime.of(6, 0), noon = LocalTime.NOON, two = LocalTime.of(14, 0);
        assertThat(Rules.overlaps(six, noon, noon, two)).isFalse();
        assertThat(Rules.overlaps(six, two, noon, LocalTime.of(16, 0))).isTrue();
    }

    @Test
    void contentHashIsSixtyFourHexCharacters() {
        String hex = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08";
        assertThat(Rules.hex(Rules.sha256(hex.toUpperCase()))).isEqualTo(hex);
        assertThat(Rules.sha256(hex)).hasSize(32);
        assertThat(code(() -> Rules.sha256("abc"))).isEqualTo("INVALID_SHA256");
    }

    @Test
    void objectKeyIsAStoragePathNotAUrl() {
        assertThat(Rules.objectKey("customers/c-midwest/tax-exemption-2026.pdf")).isEqualTo("customers/c-midwest/tax-exemption-2026.pdf");
        assertThat(code(() -> Rules.objectKey("s3://bucket/file.pdf"))).isEqualTo("INVALID_OBJECT_KEY");
        assertThat(code(() -> Rules.objectKey("/customers/file.pdf"))).isEqualTo("INVALID_OBJECT_KEY");
        assertThat(code(() -> Rules.objectKey("customers/../secrets.pdf"))).isEqualTo("INVALID_OBJECT_KEY");
        assertThat(code(() -> Rules.objectKey("file.pdf"))).isEqualTo("INVALID_OBJECT_KEY");
    }

    @Test
    void relationshipsMayNotFormALoop() {
        // 1 over 2 over 3
        Map<Long, List<Long>> children = Map.of(1L, List.of(2L), 2L, List.of(3L));
        assertThat(Rules.createsCycle(children, 3L, 1L)).isTrue();    // 3 over 1 closes the loop
        assertThat(Rules.createsCycle(children, 2L, 1L)).isTrue();
        assertThat(Rules.createsCycle(children, 1L, 3L)).isFalse();   // a shortcut, not a loop
        assertThat(Rules.createsCycle(children, 4L, 1L)).isFalse();
        assertThat(Rules.createsCycle(children, 5L, 5L)).isTrue();
    }

    @Test
    void customerStatusFollowsLifecycleAndBlockingHolds() {
        assertThat(Rules.customerStatus(Lifecycle.DRAFT, true)).isEqualTo(Customer.Status.PENDING);
        assertThat(Rules.customerStatus(Lifecycle.ACTIVE, false)).isEqualTo(Customer.Status.ACTIVE);
        assertThat(Rules.customerStatus(Lifecycle.ACTIVE, true)).isEqualTo(Customer.Status.BLOCKED);
        assertThat(Rules.customerStatus(Lifecycle.INACTIVE, false)).isEqualTo(Customer.Status.CLOSED);
    }

    @Test
    void accountTypeThreePlIsStoredAs3PL() {
        assertThat(AccountType.of("3PL")).isEqualTo(AccountType.THIRD_PARTY_LOGISTICS);
        assertThat(AccountType.of("wholesale")).isEqualTo(AccountType.WHOLESALE);
        assertThat(AccountType.THIRD_PARTY_LOGISTICS.db()).isEqualTo("3PL");
        assertThat(AccountType.of("B2B")).isNull();
    }

    @Test
    void workingDaysSkipTheWeekend() {
        LocalDate thursday = LocalDate.parse("2026-12-17");
        assertThat(Promise.addWorkingDays(thursday, 0)).isEqualTo(thursday);
        assertThat(Promise.addWorkingDays(thursday, 1)).isEqualTo(LocalDate.parse("2026-12-18"));
        assertThat(Promise.addWorkingDays(thursday, 2)).isEqualTo(LocalDate.parse("2026-12-21"));   // Monday
    }

    @Test
    void firstWindowOnOrAfterTheEarliestDay() {
        List<Promise.Window> monWed = List.of(new Promise.Window(1, LocalTime.of(6, 0), LocalTime.of(14, 0)),
                new Promise.Window(3, LocalTime.of(6, 0), LocalTime.of(14, 0)));
        LocalDate thursday = LocalDate.parse("2026-12-17");
        assertThat(Promise.firstWindow(thursday, null, monWed, 28)).contains(
                new Promise.Slot(LocalDate.parse("2026-12-21"), LocalTime.of(6, 0), LocalTime.of(14, 0)));
        LocalDate monday = LocalDate.parse("2026-12-21");
        assertThat(Promise.firstWindow(monday, LocalTime.of(9, 0), monWed, 28).orElseThrow().date()).isEqualTo(monday);
        assertThat(Promise.firstWindow(monday, LocalTime.of(15, 0), monWed, 28).orElseThrow().date())   // missed today's window
                .isEqualTo(LocalDate.parse("2026-12-23"));
        assertThat(Promise.firstWindow(monday, null, List.of(), 28)).isEmpty();
    }
}
