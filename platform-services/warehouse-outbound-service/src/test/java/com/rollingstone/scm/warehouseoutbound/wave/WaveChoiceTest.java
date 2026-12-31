package com.rollingstone.scm.warehouseoutbound.wave;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.rollingstone.scm.warehouseoutbound.wave.WaveService.Waiting;

import static org.assertj.core.api.Assertions.assertThat;

/** Which waiting orders a wave takes when nobody names them. */
class WaveChoiceTest {

    private static final Instant NOW = Instant.parse("2026-12-31T08:00:00Z");

    private static Waiting order(long id, int priority, Duration due, int lines, String blocked) {
        return new Waiting(id, "OB-" + id, "SO-" + id, "C", "WEB", "STANDARD", priority, due == null ? null : NOW.plus(due), NOW, lines, BigDecimal.TEN, blocked);
    }

    private static List<Long> ids(List<Waiting> w) {
        return w.stream().map(Waiting::id).toList();
    }

    @Test
    void dueWithinADayGoesFirstThenPriorityThenShipByThenAge() {
        List<Waiting> all = List.of(order(1, 50, null, 1, null), order(2, 50, Duration.ofDays(3), 1, null), order(3, 10, Duration.ofDays(5), 1, null),
                order(4, 50, Duration.ofHours(24), 1, null), order(5, 50, Duration.ofHours(-2), 1, null), order(6, 50, null, 1, null));
        assertThat(ids(WaveService.choose(all, 50, 500, NOW))).containsExactly(5L, 4L, 3L, 2L, 1L, 6L);
    }

    @Test
    void blockedOrdersStayOut() {
        assertThat(ids(WaveService.choose(List.of(order(1, 10, null, 1, "it is on hold"), order(2, 50, null, 1, null)), 50, 500, NOW))).containsExactly(2L);
    }

    @Test
    void theOrderLimitHolds() {
        assertThat(ids(WaveService.choose(List.of(order(1, 50, null, 1, null), order(2, 50, null, 1, null), order(3, 50, null, 1, null)), 2, 500, NOW)))
                .containsExactly(1L, 2L);
    }

    @Test
    void anOrderTooLargeForWhatIsLeftIsPassedOverAndSmallerOnesStillGo() {
        assertThat(ids(WaveService.choose(List.of(order(1, 50, null, 6, null), order(2, 50, null, 5, null), order(3, 50, null, 4, null)), 50, 10, NOW)))
                .containsExactly(1L, 3L);
    }

    @Test
    void nothingWaitingGivesNothing() {
        assertThat(WaveService.choose(List.of(), 50, 500, NOW)).isEmpty();
    }
}
