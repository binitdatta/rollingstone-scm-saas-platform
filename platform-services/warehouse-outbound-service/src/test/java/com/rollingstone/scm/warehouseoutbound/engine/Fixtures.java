package com.rollingstone.scm.warehouseoutbound.engine;

import java.lang.reflect.Field;
import java.math.BigDecimal;

import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;

/** Entities for rule tests, without a database. */
final class Fixtures {

    static final String T = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    private Fixtures() {
    }

    static <E extends GovernedEntity> E id(E e, long id) {
        try {
            Field f = GovernedEntity.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(e, id);
            return e;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    /** A line asking for {@code requested} EA (ordered in CS24 when factor is 24). */
    static OutboundLine line(long id, int no, String key, String requested, String factor) {
        OutboundLine l = new OutboundLine(T, 1L, no, no, key, "1".equals(factor) ? "EA" : "CS24", d(factor), null, "COLA-330-CAN", d(requested), "EA");
        l.setPickedQty(BigDecimal.ZERO);
        l.setShortQty(BigDecimal.ZERO);
        l.setCancelledQty(BigDecimal.ZERO);
        l.setShippedQty(BigDecimal.ZERO);
        l.setStatus(OutboundLine.Status.OPEN);
        return id(l, id);
    }

    static PickLine pick(long id, String expected, String picked, String shorted) {
        PickLine p = new PickLine(T, 1L, 1L, 1L, 1, "K", 9L, "COLA-330-CAN", "ACME-US", "LOC", null, null, "EA", d(expected));
        p.setPickedQty(d(picked));
        p.setShortQty(d(shorted));
        p.setStatus(PickLine.Status.OPEN);
        return id(p, id);
    }
}
