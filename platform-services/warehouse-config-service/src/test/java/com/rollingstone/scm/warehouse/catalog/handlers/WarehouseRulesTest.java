package com.rollingstone.scm.warehouse.catalog.handlers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import com.rollingstone.scm.warehouse.common.error.ApiException;
import com.rollingstone.scm.warehouse.model.LabelTemplate;
import com.rollingstone.scm.warehouse.model.WarehouseStrategy.StrategyType;

class WarehouseRulesTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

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
        assertThat(Rules.timeZone("America/Chicago")).isEqualTo("America/Chicago");
        assertThat(code(() -> Rules.timeZone("+01:00"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("UTC"))).isEqualTo("INVALID_TIME_ZONE");
        assertThat(code(() -> Rules.timeZone("Mars/Olympus"))).isEqualTo("INVALID_TIME_ZONE");
    }

    @Test
    void strategyMethodMustBelongToItsType() {
        assertThat(Rules.strategyMethod(StrategyType.ALLOCATION, mapper.readTree("{\"method\":\"FEFO\"}"))).isEqualTo("FEFO");
        assertThat(code(() -> Rules.strategyMethod(StrategyType.PUTAWAY, mapper.readTree("{\"method\":\"FEFO\"}")))).isEqualTo("UNKNOWN_STRATEGY_METHOD");
        assertThat(code(() -> Rules.strategyMethod(StrategyType.PICKING, mapper.readTree("[\"ZONE\"]")))).isEqualTo("JSON_OBJECT_REQUIRED");
    }

    @Test
    void cutoffTimeIsHoursAndMinutes() {
        Rules.cutoffTime(mapper.readTree("{\"cutoffTime\":\"16:30\"}"));
        Rules.cutoffTime(mapper.readTree("{\"autoRelease\":true}"));
        assertThat(code(() -> Rules.cutoffTime(mapper.readTree("{\"cutoffTime\":\"4pm\"}")))).isEqualTo("INVALID_CUTOFF_TIME");
        assertThat(code(() -> Rules.cutoffTime(mapper.readTree("{\"cutoffTime\":\"25:00\"}")))).isEqualTo("INVALID_CUTOFF_TIME");
    }

    @Test
    void objectKeyMatchesFormatAndHasNoHostOrTraversal() {
        Rules.objectKey("labels/acme/carton-r1.zpl", LabelTemplate.Format.ZPL);
        Rules.objectKey("s3://scm-labels/acme/pallet.pdf", LabelTemplate.Format.PDF);
        assertThat(code(() -> Rules.objectKey("labels/acme/carton.pdf", LabelTemplate.Format.ZPL))).isEqualTo("TEMPLATE_FORMAT_MISMATCH");
        assertThat(code(() -> Rules.objectKey("https://user:pw@host/x.zpl", LabelTemplate.Format.ZPL))).isEqualTo("INVALID_OBJECT_KEY");
        assertThat(code(() -> Rules.objectKey("labels/../secrets.zpl", LabelTemplate.Format.ZPL))).isEqualTo("INVALID_OBJECT_KEY");
    }

    @Test
    void volumeOfABoxInCubicMetres() {
        assertThat(Rules.cubicMetres(new BigDecimal("1200"), new BigDecimal("1000"), new BigDecimal("1500"))).isEqualByComparingTo("1.8");
    }

    @Test
    void positiveAllowsNullButNotZero() {
        assertThat(Rules.positive((BigDecimal) null, "x")).isNull();
        assertThat(code(() -> Rules.positive(BigDecimal.ZERO, "maxWeightKg"))).isEqualTo("NOT_POSITIVE");
        assertThat(code(() -> Rules.positive(-1, "pallets"))).isEqualTo("NOT_POSITIVE");
    }

    @Test
    void periodsAreHalfOpen() {
        Instant a = Instant.parse("2027-01-01T00:00:00Z");
        Instant b = Instant.parse("2027-02-01T00:00:00Z");
        assertThat(Rules.overlaps(a, b, b, null)).isFalse();
        assertThat(Rules.overlaps(a, null, b, null)).isTrue();
        assertThat(code(() -> Rules.period(b, a))).isEqualTo("INVALID_PERIOD");
    }
}
