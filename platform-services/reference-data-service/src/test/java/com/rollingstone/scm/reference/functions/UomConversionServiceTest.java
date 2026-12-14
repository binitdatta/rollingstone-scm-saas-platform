package com.rollingstone.scm.reference.functions;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class UomConversionServiceTest {

    static final long G = 1, KG = 2, LB = 3, OZ = 4, EA = 5;

    /** Same shape as the service builds: every conversion as an edge both ways. */
    static Map<Long, List<UomConversionService.Edge>> graph() {
        Map<Long, List<UomConversionService.Edge>> g = new HashMap<>();
        add(g, KG, G, "1000", "1");
        add(g, LB, KG, "45359237", "100000000");
        add(g, LB, OZ, "16", "1");
        return g;
    }

    static void add(Map<Long, List<UomConversionService.Edge>> g, long from, long to, String num, String den) {
        g.computeIfAbsent(from, k -> new ArrayList<>()).add(new UomConversionService.Edge(to, new BigDecimal(num), new BigDecimal(den)));
        g.computeIfAbsent(to, k -> new ArrayList<>()).add(new UomConversionService.Edge(from, new BigDecimal(den), new BigDecimal(num)));
    }

    static BigDecimal factor(UomConversionService.Path p) {
        return p.numerator().divide(p.denominator(), MathContext.DECIMAL128);
    }

    @Test
    void directConversionUsesTheRecordedFraction() {
        UomConversionService.Path p = UomConversionService.shortestPath(graph(), LB, KG);
        assertThat(p.nodes()).containsExactly(LB, KG);
        assertThat(factor(p)).isEqualByComparingTo("0.45359237");
    }

    @Test
    void reverseDirectionInvertsTheFractionExactly() {
        UomConversionService.Path p = UomConversionService.shortestPath(graph(), KG, LB);
        assertThat(p.numerator()).isEqualByComparingTo("100000000");
        assertThat(p.denominator()).isEqualByComparingTo("45359237");
    }

    @Test
    void multiHopMultipliesFractionsWithoutIntermediateRounding() {
        UomConversionService.Path p = UomConversionService.shortestPath(graph(), OZ, G);
        assertThat(p.nodes()).containsExactly(OZ, LB, KG, G);
        // 1 oz = 1/16 lb = 0.45359237/16 kg = 28.349523125 g (exact)
        assertThat(factor(p)).isEqualByComparingTo("28.349523125");
    }

    @Test
    void sameUnitIsIdentity() {
        UomConversionService.Path p = UomConversionService.shortestPath(graph(), KG, KG);
        assertThat(factor(p)).isEqualByComparingTo("1");
    }

    @Test
    void unconnectedUnitsHaveNoPath() {
        assertThat(UomConversionService.shortestPath(graph(), KG, EA)).isNull();
    }
}
