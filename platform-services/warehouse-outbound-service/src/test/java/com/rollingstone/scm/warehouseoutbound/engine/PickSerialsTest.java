package com.rollingstone.scm.warehouseoutbound.engine;

import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.d;
import static com.rollingstone.scm.warehouseoutbound.engine.Fixtures.pick;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.engine.PickSerials.Shelf;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;
import com.rollingstone.scm.warehouseoutbound.picking.PickLine;

class PickSerialsTest {

    private static final Shelf SHELF = new Shelf(List.of("PB-1001", "PB-1002", "PB-1003"), null);

    private static PickLine serialised() {
        PickLine p = pick(1, "3", "0", "0");
        p.setSerialRequired(true);
        return p;
    }

    private static void refused(String words, PickLine p, String quantity, List<String> given, Shelf shelf) {
        assertThatThrownBy(() -> PickSerials.check(p, d(quantity), given, shelf)).isInstanceOf(ApiException.class).hasMessageContaining(words);
    }

    @Test
    void theUnitsAreTakenAsInventoryWritesThemInOneOrder() {
        assertThat(PickSerials.check(serialised(), d("2"), List.of(" pb-1003 ", "PB-1001"), SHELF)).containsExactly("PB-1001", "PB-1003");
    }

    @Test
    void everyWrongScanIsRefused() {
        refused("scan one for each unit", serialised(), "1", null, SHELF);
        refused("one per unit", serialised(), "2", List.of("PB-1001"), SHELF);
        refused("PB-9 is not in stock", serialised(), "1", List.of("PB-9"), SHELF);
        refused("given twice", serialised(), "2", List.of("PB-1001", "pb-1001"), SHELF);
        refused("whole units", serialised(), "1.5", List.of("PB-1001"), SHELF);
    }

    @Test
    void goodsWithoutSerialNumbersTakeNone() {
        assertThat(PickSerials.check(pick(1, "3", "0", "0"), d("1.5"), null, Shelf.NOT_ASKED)).isEmpty();
        refused("no serial numbers", pick(1, "3", "0", "0"), "1", List.of("PB-1001"), Shelf.NOT_ASKED);
    }

    @Test
    void nothingIsGuessedWhenInventoryDoesNotAnswer() {
        ApiException down = new ApiException.BusinessRule("DOWN", "inventory does not answer");
        refused("does not answer", serialised(), "1", List.of("PB-1001"), new Shelf(List.of(), down));
    }

    @Test
    void onlyASerialNumberRefusalIsCorrectedWithSerialNumbers() {
        PickInventoryCommand c = new PickInventoryCommand(Fixtures.T, 1L, null, null, 1L, 1L, "K", 9L, d("1"), "who", new byte[16], PickInventoryCommand.Type.ISSUE, null);
        c.setStatus(PickInventoryCommand.Status.FAILED);
        c.setLastError("inventory-service answered 422: {\"errorCode\":\"SERIAL_NOT_ON_BALANCE\"}");
        assertThat(PickSerials.refused(c)).isTrue();
        c.setLastError("inventory-service does not answer: Read timed out");
        assertThat(PickSerials.refused(c)).isFalse();
        c.setLastError("inventory-service answered 422: serialNumbers ...");
        c.setStatus(PickInventoryCommand.Status.PENDING);
        assertThat(PickSerials.refused(c)).isFalse();
    }
}
