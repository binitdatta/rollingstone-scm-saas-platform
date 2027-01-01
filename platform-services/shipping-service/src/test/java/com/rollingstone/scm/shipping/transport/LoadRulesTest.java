package com.rollingstone.scm.shipping.transport;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.shipping.common.security.Actor;
import com.rollingstone.scm.shipping.common.security.Permission;
import com.rollingstone.scm.shipping.common.security.Roles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LoadRulesTest {

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void whatIsNeitherReceivedNorRefusedIsMissing() {
        assertThat(LoadRules.count(5, 3, 1, 1)).isEqualTo(new LoadRules.Count(3, 1, 1, 1));
        assertThat(LoadRules.count(2, 2, 0, 0).complete()).isTrue();
        assertThat(LoadRules.count(2, 0, 0, 0)).isEqualTo(new LoadRules.Count(0, 0, 0, 2));
    }

    @Test
    void impossibleCountsAreRefused() {
        assertThat(LoadRules.count(2, 3, 0, 0)).isNull();
        assertThat(LoadRules.count(2, 1, 2, 0)).isNull();
        assertThat(LoadRules.count(2, 1, 0, 2)).isNull();
        assertThat(LoadRules.count(2, Integer.MAX_VALUE, 0, Integer.MAX_VALUE)).isNull();
    }

    @Test
    void theToleranceIsCountedToTheCent() {
        assertThat(LoadRules.withinTolerance(d("279.00"), d("284.58"), d("2"))).isTrue();
        assertThat(LoadRules.withinTolerance(d("279.00"), d("284.59"), d("2"))).isFalse();
        assertThat(LoadRules.withinTolerance(d("279.00"), d("279.01"), d("0"))).isFalse();
        assertThat(LoadRules.withinTolerance(d("279.00"), d("1"), d("0"))).isTrue();
    }

    @Test
    void freightIsSharedByWeight() {
        assertThat(LoadRules.share(d("279.00"), d("300"), d("900"))).isEqualByComparingTo("93.00");
        assertThat(LoadRules.share(d("279.00"), d("0"), d("0"))).isEqualByComparingTo("0");
    }

    @Test
    void todayIsTodayAnywhereOnEarth() {
        Clock c = Clock.fixed(Instant.parse("2027-01-01T11:00:00Z"), ZoneOffset.UTC);
        assertThat(LoadRules.earliestToday(c)).hasToString("2026-12-31");
        assertThat(LoadRules.latestToday(c)).hasToString("2027-01-02");
    }

    private static boolean may(Permission p, String role) {
        Actor a = mock(Actor.class);
        when(a.hasRole(role)).thenReturn(true);
        return p.allows(a);
    }

    /** Who plans does not decide about the money, and the other way round. */
    @Test
    void dutiesAreSeparated() {
        assertThat(may(Permission.PLAN_TRANSPORT, Roles.TRANSPORT_PLANNER)).isTrue();
        assertThat(may(Permission.DECIDE_FREIGHT_INVOICE, Roles.TRANSPORT_PLANNER)).isFalse();
        assertThat(may(Permission.DECIDE_FREIGHT_INVOICE, Roles.WAREHOUSE_MANAGER)).isFalse();
        assertThat(may(Permission.DECIDE_FREIGHT_INVOICE, Roles.FINANCE_ANALYST)).isTrue();
        assertThat(may(Permission.PLAN_TRANSPORT, Roles.FINANCE_ANALYST)).isFalse();
        assertThat(may(Permission.SHIP, Roles.FINANCE_ANALYST)).isFalse();
        assertThat(may(Permission.PLAN_TRANSPORT, Roles.WAREHOUSE_ASSOCIATE)).isFalse();
    }
}
