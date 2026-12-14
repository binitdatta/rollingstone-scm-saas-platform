package com.rollingstone.scm.reference.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.reference.common.error.ApiException;

class ReferenceServiceDiffTest {

    @Test
    void onlyContentChangesAreRecordedNotBookkeeping() {
        Map<String, Object> before = new LinkedHashMap<>(Map.of("name", "US Dollar", "minorUnits", 2, "version", 3L, "updatedBy", "a"));
        Map<String, Object> after = new LinkedHashMap<>(Map.of("name", "United States dollar", "minorUnits", 2, "version", 4L, "updatedBy", "b"));
        Map<String, Object> changes = ReferenceService.diff(before, after);
        assertThat(changes).containsOnlyKeys("name");
        assertThat(changes.get("name")).isEqualTo(Map.of("from", "US Dollar", "to", "United States dollar"));
    }

    @Test
    void numbersCompareByTheirTextNotTheirJavaType() {
        Map<String, Object> changes = ReferenceService.diff(Map.of("netDays", 30), Map.of("netDays", "30"));
        assertThat(changes).isEmpty();
    }

    @Test
    void aClearedFieldIsAChangeToNull() {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("description", "old");
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("description", null);
        assertThat(ReferenceService.diff(before, after)).containsKey("description");
    }

    @Test
    void actionsAndStatusesAreParsedStrictly() {
        assertThat(ReferenceService.parseAction("approve")).isEqualTo(ReferenceService.Action.APPROVE);
        assertThatThrownBy(() -> ReferenceService.parseAction("publish")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> ReferenceService.parseStatus("LIVE")).isInstanceOf(ApiException.class);
    }
}
