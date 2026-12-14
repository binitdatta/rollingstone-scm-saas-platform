package com.rollingstone.scm.item.catalog.handlers;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.item.model.ItemPackaging;
import com.rollingstone.scm.item.model.ItemPackaging.Level;

class PackagingLadderTest {

    private static ItemPackaging pack(String code, Level level, int qty, Integer l, Integer w, Integer h, Integer gross) {
        ItemPackaging p = new ItemPackaging("t");
        p.update(1L, code, level, BigDecimal.valueOf(qty), dec(l), dec(w), dec(h), dec(gross), null);
        return p;
    }

    private static BigDecimal dec(Integer i) {
        return i == null ? null : BigDecimal.valueOf(i);
    }

    @Test
    void wholeMultiplesOnly() {
        ItemPackaging each = pack("EA", Level.EACH, 1, 66, 66, 115, 350);
        ItemPackaging cs24 = pack("CS24", Level.CASE, 24, 400, 270, 120, 8700);
        ItemPackaging pl = pack("PL2400", Level.PALLET, 2400, 1200, 800, 1350, 895000);
        assertThat(ItemPackagingHandler.ladder(cs24, each)).isNull();
        assertThat(ItemPackagingHandler.ladder(pl, cs24)).isNull();
        assertThat(ItemPackagingHandler.ladder(pack("CS36", Level.CASE, 36, null, null, null, null), pl)).startsWith("PACKAGING_LADDER");
        assertThat(ItemPackagingHandler.ladder(pack("IP30", Level.INNER, 30, null, null, null, null), cs24)).startsWith("PACKAGING_LADDER");
    }

    @Test
    void outerMustHoldItsContents() {
        ItemPackaging each = pack("EA", Level.EACH, 1, 66, 66, 115, 350);
        assertThat(ItemPackagingHandler.ladder(pack("CS48", Level.CASE, 48, 600, 400, 130, 5000), each)).startsWith("PACKAGING_LIGHTER_THAN_CONTENTS");
        assertThat(ItemPackagingHandler.ladder(pack("CS48", Level.CASE, 48, 100, 100, 100, 17000), each)).startsWith("PACKAGING_SMALLER_THAN_CONTENTS");
        assertThat(ItemPackagingHandler.ladder(pack("CS48", Level.CASE, 48, null, null, null, null), each)).isNull();  // nothing to compare
    }

    @Test
    void sameLevelAndOtherAreNotCompared() {
        assertThat(ItemPackagingHandler.ladder(pack("CS12", Level.CASE, 12, null, null, null, null), pack("CS25", Level.CASE, 25, null, null, null, null))).isNull();
        assertThat(ItemPackagingHandler.ladder(pack("DSP", Level.OTHER, 7, null, null, null, null), pack("EA", Level.EACH, 1, null, null, null, null))).isNull();
    }
}
