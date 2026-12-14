package com.rollingstone.scm.enterprise.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.enterprise.catalog.handlers.FacilityHandler;
import com.rollingstone.scm.enterprise.catalog.handlers.FacilityRelationshipHandler;
import com.rollingstone.scm.enterprise.common.error.ApiException;

class HandlerRulesTest {

    @Test
    void supplyCycleIsFoundThroughOtherSites() {
        // 1 supplies 2, 2 supplies 3: adding 3 -> 1 closes a loop, 1 -> 3 does not
        Map<Long, Set<Long>> edges = Map.of(1L, Set.of(2L), 2L, Set.of(3L));
        assertThat(FacilityRelationshipHandler.reaches(edges, 1L, 3L)).isTrue();
        assertThat(FacilityRelationshipHandler.reaches(edges, 3L, 1L)).isFalse();
    }

    @Test
    void timeZoneMustBeAnIanaRegion() {
        assertThat(FacilityHandler.timeZone(" America/Chicago ")).isEqualTo("America/Chicago");
        assertThat(FacilityHandler.timeZone("UTC")).isEqualTo("UTC");
        for (String bad : new String[] {"+06:00", "CST", "Mars/Olympus", ""}) {
            assertThatThrownBy(() -> FacilityHandler.timeZone(bad)).isInstanceOf(ApiException.BusinessRule.class)
                    .hasMessageContaining("IANA");
        }
    }

    @Test
    void onlyVocabulariesLiveInTheTemplate() {
        assertThat(MasterType.ORGANIZATION_TYPE.templated()).isTrue();
        assertThat(MasterType.CAPABILITY.templated()).isTrue();
        assertThat(MasterType.FACILITY.templated()).isFalse();
        assertThat(MasterType.byPath("facility-operating-hours")).contains(MasterType.FACILITY_OPERATING_HOURS);
    }
}
