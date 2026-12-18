package com.rollingstone.scm.inventory.engine;

import java.time.Instant;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.inventory.model.HandlingUnit;
import com.rollingstone.scm.inventory.stock.StockBalance;

/** Keeps a handling unit's status in step with its stock: EMPTY when the last unit left it, OPEN again when stock arrives. */
@Component
public class UnitTracker {

    private final HandlingUnit.Repository units;
    private final StockBalance.Repository balances;

    public UnitTracker(HandlingUnit.Repository units, StockBalance.Repository balances) {
        this.units = units;
        this.balances = balances;
    }

    public void refresh(String tenantId, Long huId, String who, Instant now) {
        if (huId == null) {
            return;
        }
        HandlingUnit hu = units.findById(huId).orElse(null);
        if (hu == null || !tenantId.equals(hu.getTenantId())) {
            return;
        }
        boolean hasStock = balances.findByTenantIdAndHuId(tenantId, huId).stream().anyMatch(b -> b.getOnHand().signum() > 0);
        if (!hasStock && HandlingUnit.OPEN.equals(hu.getStatus())) {
            hu.setStatus(HandlingUnit.EMPTY);
            hu.touch(who, now);
        } else if (hasStock && HandlingUnit.EMPTY.equals(hu.getStatus())) {
            hu.setStatus(HandlingUnit.OPEN);
            hu.touch(who, now);
        }
    }
}
