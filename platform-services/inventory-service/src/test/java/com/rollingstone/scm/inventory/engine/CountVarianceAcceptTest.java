package com.rollingstone.scm.inventory.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.rollingstone.scm.inventory.catalog.handlers.InventoryRefs;
import com.rollingstone.scm.inventory.change.ChangeRecorder;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.remote.RemoteServices;
import com.rollingstone.scm.inventory.model.InventoryLot;
import com.rollingstone.scm.inventory.stock.AdjustmentRequest;
import com.rollingstone.scm.inventory.stock.CountObservation;
import com.rollingstone.scm.inventory.stock.CountPlan;
import com.rollingstone.scm.inventory.stock.CountTask;
import com.rollingstone.scm.inventory.stock.CountVariance;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.StockBalance;

/** What accepting a count variance corrects: the counted difference, whatever moved after the count. */
class CountVarianceAcceptTest {

    static final String ACME = StockLedgerTest.ACME;
    static final Instant COUNTED = Instant.parse("2026-12-29T10:00:00Z");
    final CommandRunner runner = mock(CommandRunner.class);
    final AdjustmentService adjustments = mock(AdjustmentService.class);
    final CountObservation.Repository observations = mock(CountObservation.Repository.class);
    final CountVariance.Repository variances = mock(CountVariance.Repository.class);
    final CountTask.Repository tasks = mock(CountTask.Repository.class);
    final StockBalance.Repository balances = mock(StockBalance.Repository.class);
    final InventoryLedger.Repository ledgerLines = mock(InventoryLedger.Repository.class);
    CountService service;
    CountVariance variance;

    @BeforeEach
    void setUp() {
        service = new CountService(runner, mock(StockLedger.class), mock(StockViews.class), mock(InventoryRefs.class), mock(RemoteServices.class),
                mock(Numbers.class), adjustments, mock(CountPlan.Repository.class), tasks, observations, variances, balances,
                mock(InventoryLot.Repository.class), mock(AdjustmentRequest.Repository.class), ledgerLines, mock(ChangeRecorder.class));
        Actor boss = new Actor("iss", "sub-2", "Sue Supervisor", "client", Actor.ActorType.USER, Set.of("WAREHOUSE_SUPERVISOR"), ACME);
        when(runner.decide(anyString(), any(Permission.class), anyString(), any(), any())).thenAnswer(i -> {
            Function<CommandRunner.Ctx, Object> f = i.getArgument(4);
            return f.apply(runner.new Ctx(ACME, boss, COUNTED.plusSeconds(3600), "API", "VAR 5", new byte[32]));
        });
        CountObservation o = new CountObservation(ACME, 3L, 1L, "COLA-330-CAN", 9L, 1, new BigDecimal("95"), "Ann (sub-1)", COUNTED);
        when(observations.findById(4L)).thenReturn(Optional.of(o));
        variance = new CountVariance(ACME, 4L, new BigDecimal("100"), new BigDecimal("95"));
        ReflectionTestUtils.setField(variance, "id", 5L);
        when(variances.findByTenantIdAndId(ACME, 5L)).thenReturn(Optional.of(variance));
        CountTask task = mock(CountTask.class);
        when(task.getLocationRef()).thenReturn("WH-CHI-PICK-A-A01-01-A");
        when(tasks.findById(3L)).thenReturn(Optional.of(task));
        AdjustmentRequest a = mock(AdjustmentRequest.class);
        when(a.getId()).thenReturn(70L);
        when(a.getAdjustmentNumber()).thenReturn("ADJ-1");
        when(adjustments.create(any(), any(), any(), anyString(), any())).thenReturn(a);
    }

    BigDecimal correctionWhenOnHandIs(String onHand) {
        when(balances.findById(1L)).thenReturn(Optional.of(StockLedgerTest.balance(1, onHand, "0", "0")));
        service.accept(ACME, 5L, "ok");
        ArgumentCaptor<BigDecimal> delta = ArgumentCaptor.forClass(BigDecimal.class);
        verify(adjustments).create(any(), any(), delta.capture(), anyString(), any());
        return delta.getValue();
    }

    @Test
    void theCountedDifferenceIsCorrected() {
        assertThat(correctionWhenOnHandIs("100")).isEqualByComparingTo("-5");
    }

    @Test
    void goodsReceivedAfterTheCountStayOnStock() {
        assertThat(correctionWhenOnHandIs("120")).isEqualByComparingTo("-5");
    }

    @Test
    void goodsShippedAfterTheCountStayShipped() {
        assertThat(correctionWhenOnHandIs("90")).isEqualByComparingTo("-5");
    }

    @Test
    void aBalanceCorrectedSinceTheCountNeedsARecount() {
        when(balances.findById(1L)).thenReturn(Optional.of(StockLedgerTest.balance(1, "95", "0", "0")));
        when(ledgerLines.countAdjustedSince(anyString(), anyLong(), any())).thenReturn(1L);
        assertThatThrownBy(() -> service.accept(ACME, 5L, "ok")).isInstanceOf(ApiException.Conflict.class).hasMessageContaining("recount");
        verify(adjustments, never()).create(any(), any(), any(), anyString(), any());
        assertThat(variance.getStatus()).isEqualTo(CountVariance.Status.OPEN);
    }
}
