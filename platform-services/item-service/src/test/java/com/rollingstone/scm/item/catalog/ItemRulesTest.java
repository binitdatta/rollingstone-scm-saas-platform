package com.rollingstone.scm.item.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.item.catalog.handlers.ItemFacilityProfileHandler;
import com.rollingstone.scm.item.catalog.handlers.Rules;
import com.rollingstone.scm.item.common.error.ApiException;

class ItemRulesTest {

    @Test
    void gs1CheckDigits() {
        assertThat(Rules.gtinValid("614141002016", 12)).isTrue();      // UPC-A of the demo cola can
        assertThat(Rules.gtinValid("614141002017", 12)).isFalse();     // last digit mis-keyed
        assertThat(Rules.gtinValid("4006381333931", 13)).isTrue();     // EAN-13 from the GS1 spec
        assertThat(Rules.gtinValid("10614141002013", 14)).isTrue();    // case code of the cola
        assertThat(Rules.gtinValid("96385074", 8)).isTrue();           // GTIN-8
        assertThat(Rules.gtinValid("61414100201", 12)).isFalse();      // too short
        assertThat(Rules.gtinValid("61414100201X", 12)).isFalse();     // not digits
    }

    @Test
    void periodsAreHalfOpen() {
        LocalDate jan = LocalDate.of(2026, 1, 1);
        LocalDate jul = LocalDate.of(2026, 7, 1);
        assertThat(Rules.overlaps(jan, jul, jul, null)).isFalse();      // ends the day the next starts
        assertThat(Rules.overlaps(jan, null, jul, null)).isTrue();      // open-ended overlaps everything after
        assertThat(Rules.overlaps(jul, null, jan, jul)).isFalse();
        assertThat(Rules.covers(jan, jul, jul)).isFalse();
        assertThat(Rules.covers(jan, jul, jan)).isTrue();
        assertThatThrownBy(() -> Rules.period(jul, jan)).isInstanceOf(ApiException.BusinessRule.class);
    }

    @Test
    void packingGroupFollowsTheHazardClass() {
        Rules.packingGroup("3", "III");
        Rules.packingGroup("9", null);
        Rules.packingGroup("9", "II");
        assertThatThrownBy(() -> Rules.packingGroup("3", null)).hasMessageContaining("need a packing group");
        assertThatThrownBy(() -> Rules.packingGroup("2.1", "II")).hasMessageContaining("no packing group");
    }

    @Test
    void storageClassFromTemperature() {
        assertThat(ItemFacilityProfileHandler.requiredStorage(new BigDecimal("-18"))).isEqualTo("FROZEN");
        assertThat(ItemFacilityProfileHandler.requiredStorage(new BigDecimal("8"))).isEqualTo("CHILLED");
        assertThat(ItemFacilityProfileHandler.requiredStorage(new BigDecimal("30"))).isNull();
        assertThat(ItemFacilityProfileHandler.requiredStorage(null)).isNull();
    }

    @Test
    void decimalsForViews() {
        assertThat(Rules.num(new BigDecimal("12.000000")).toString()).isEqualTo("12");
        assertThat(Rules.num(new BigDecimal("1200.000")).toString()).isEqualTo("1200");
        assertThat(Rules.num(new BigDecimal("0.500000")).toString()).isEqualTo("0.5");
    }
}
