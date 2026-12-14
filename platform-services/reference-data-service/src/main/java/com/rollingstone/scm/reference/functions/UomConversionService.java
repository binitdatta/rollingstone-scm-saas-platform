package com.rollingstone.scm.reference.functions;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.reference.common.error.ApiException;
import com.rollingstone.scm.reference.model.GovernedEntity;
import com.rollingstone.scm.reference.model.UnitOfMeasure;
import com.rollingstone.scm.reference.model.UomConversion;
import com.rollingstone.scm.reference.tenant.TenantContext;

/**
 * Converts quantities between units of the same dimension using the tenant's ACTIVE conversions. Conversions form
 * a graph (LB -> KG, KG -> G ...); the shortest path is found breadth-first and the factors are multiplied as exact
 * fractions, so LB -> OZ -> ... never accumulates rounding error. Only the final result is rounded, to the target
 * unit's decimal places (HALF_UP).
 */
@Service
public class UomConversionService {

    public record Result(String fromUom, String toUom, BigDecimal quantity, BigDecimal converted, String factor, int decimalPlaces,
                         List<String> path) {
    }

    /** One edge of the conversion graph: 1 from = numerator/denominator to. */
    record Edge(long to, BigDecimal numerator, BigDecimal denominator) {
    }

    private final TenantContext tenants;
    private final UnitOfMeasure.Repository units;
    private final UomConversion.Repository conversions;

    public UomConversionService(TenantContext tenants, UnitOfMeasure.Repository units, UomConversion.Repository conversions) {
        this.tenants = tenants;
        this.units = units;
        this.conversions = conversions;
    }

    @Transactional(readOnly = true)
    public Result convert(String tenant, String fromCode, String toCode, BigDecimal quantity) {
        TenantContext.Scope scope = tenants.read(tenant);
        if (quantity == null) {
            throw new ApiException.BadRequest("QUANTITY_REQUIRED", "quantity is required");
        }
        UnitOfMeasure from = activeUnit(scope.tenantId(), fromCode, "from");
        UnitOfMeasure to = activeUnit(scope.tenantId(), toCode, "to");
        if (!from.getDimensionId().equals(to.getDimensionId())) {
            throw new ApiException.BusinessRule("DIMENSION_MISMATCH", from.getCode() + " and " + to.getCode()
                    + " measure different things (e.g. mass vs. count). Item-specific packaging (1 case = 12 each) belongs to the item master.");
        }
        Map<Long, List<Edge>> graph = new HashMap<>();
        for (UomConversion c : conversions.findByTenantIdAndLifecycleStatus(scope.tenantId(), GovernedEntity.Lifecycle.ACTIVE)) {
            graph.computeIfAbsent(c.getFromUomId(), k -> new ArrayList<>()).add(new Edge(c.getToUomId(), c.getNumerator(), c.getDenominator()));
            graph.computeIfAbsent(c.getToUomId(), k -> new ArrayList<>()).add(new Edge(c.getFromUomId(), c.getDenominator(), c.getNumerator()));
        }
        Path p = shortestPath(graph, from.getId(), to.getId());
        if (p == null) {
            throw new ApiException.BusinessRule("NO_CONVERSION_PATH", "No ACTIVE conversion connects " + from.getCode() + " and " + to.getCode());
        }
        BigDecimal converted = quantity.multiply(p.numerator()).divide(p.denominator(), MathContext.DECIMAL128)
                .setScale(to.getDecimalPlaces(), RoundingMode.HALF_UP);
        String factor = p.numerator().divide(p.denominator(), MathContext.DECIMAL128).stripTrailingZeros().toPlainString();
        List<String> codes = p.nodes().stream().map(id -> units.findById(id).map(UnitOfMeasure::getCode).orElse("#" + id)).toList();
        return new Result(from.getCode(), to.getCode(), quantity, converted, factor, to.getDecimalPlaces(), codes);
    }

    /** Path from -> to with the product of its factors as an exact fraction; null when unreachable. */
    record Path(List<Long> nodes, BigDecimal numerator, BigDecimal denominator) {
    }

    static Path shortestPath(Map<Long, List<Edge>> graph, long from, long to) {
        if (from == to) {
            return new Path(List.of(from), BigDecimal.ONE, BigDecimal.ONE);
        }
        Map<Long, Long> previous = new HashMap<>();
        Map<Long, Edge> via = new HashMap<>();
        Deque<Long> queue = new ArrayDeque<>();
        queue.add(from);
        previous.put(from, null);
        while (!queue.isEmpty()) {
            long node = queue.poll();
            for (Edge e : graph.getOrDefault(node, List.of())) {
                if (previous.containsKey(e.to())) {
                    continue;
                }
                previous.put(e.to(), node);
                via.put(e.to(), e);
                if (e.to() == to) {
                    List<Long> nodes = new ArrayList<>();
                    BigDecimal num = BigDecimal.ONE;
                    BigDecimal den = BigDecimal.ONE;
                    for (Long n = to; n != null; n = previous.get(n)) {
                        nodes.add(n);
                        Edge step = via.get(n);
                        if (step != null) {
                            num = num.multiply(step.numerator());
                            den = den.multiply(step.denominator());
                        }
                    }
                    Collections.reverse(nodes);
                    return new Path(nodes, num, den);
                }
                queue.add(e.to());
            }
        }
        return null;
    }

    private UnitOfMeasure activeUnit(String tenantId, String code, String param) {
        if (code == null || code.isBlank()) {
            throw new ApiException.BadRequest("UNIT_REQUIRED", param + " is required");
        }
        UnitOfMeasure u = units.findByTenantIdAndCode(tenantId, code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_REFERENCE", param + ": no unit of measure '" + code + "'"));
        if (!u.isActive()) {
            throw new ApiException.BusinessRule("REFERENCE_NOT_ACTIVE", param + ": unit " + u.getCode() + " is " + u.getLifecycleStatus());
        }
        return u;
    }
}
