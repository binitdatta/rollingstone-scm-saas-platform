package com.rollingstone.scm.inventory.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.CurrentActor;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.StockBalance;

/** The posting rules, without a database: every line is checked first, then written with before / delta / after. */
class StockLedgerTest {

    static final String ACME = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    final Clock clock = Clock.fixed(Instant.parse("2026-12-18T10:00:00Z"), ZoneOffset.UTC);
    final StockBalance.Repository balances = mock(StockBalance.Repository.class);
    final InventoryTransaction.Repository transactions = mock(InventoryTransaction.Repository.class);
    final InventoryLedger.Repository ledgerLines = mock(InventoryLedger.Repository.class);
    final CurrentActor current = mock(CurrentActor.class);
    StockLedger ledger;
    InventoryCommand command;

    @BeforeEach
    void setUp() {
        ledger = new StockLedger(balances, transactions, ledgerLines, mock(InventoryCommand.Repository.class), mock(EntityManager.class),
                new Numbers(clock), current, clock);
        when(current.get()).thenReturn(new Actor("iss", "sub-1", "Ann Associate", "client", Actor.ActorType.USER, Set.of("WAREHOUSE_ASSOCIATE"), ACME));
        when(transactions.saveAndFlush(any())).thenAnswer(i -> {
            ReflectionTestUtils.setField((Object) i.getArgument(0), "id", 900L);
            return i.getArgument(0);
        });
        when(ledgerLines.save(any())).thenAnswer(i -> i.getArgument(0));
        command = new InventoryCommand(ACME, new byte[16], "RECEIVE", "API", "ASN-1", new byte[32], clock.instant());
        ReflectionTestUtils.setField(command, "id", 77L);
    }

    static StockBalance balance(long id, String onHand, String allocated, String held) {
        try {
            var c = StockBalance.class.getDeclaredConstructor();
            c.setAccessible(true);
            StockBalance b = c.newInstance();
            ReflectionTestUtils.setField(b, "id", id);
            ReflectionTestUtils.setField(b, "tenantId", ACME);
            ReflectionTestUtils.setField(b, "itemRef", "COLA-330-CAN");
            ReflectionTestUtils.setField(b, "locationRef", "WH-CHI-PICK-A-A01-01-A");
            ReflectionTestUtils.setField(b, "onHand", new BigDecimal(onHand));
            ReflectionTestUtils.setField(b, "allocated", new BigDecimal(allocated));
            ReflectionTestUtils.setField(b, "held", new BigDecimal(held));
            return b;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aMovePostsBothSidesWithBeforeAndAfter() {
        StockBalance from = balance(1, "96", "0", "0");
        StockBalance to = balance(2, "0", "0", "0");
        StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.MOVE, "MOVE", null,
                List.of(StockLedger.Line.onHand(from, new BigDecimal("-30")), StockLedger.Line.onHand(to, new BigDecimal("30"))));
        assertThat(p.transaction().getTransactionType()).isEqualTo("MOVE");
        assertThat(p.transaction().getTransactionNumber()).startsWith("TX-261218-");
        assertThat(p.lines()).hasSize(2);
        InventoryLedger out = p.lines().get(0);
        assertThat(out.getLineNumber()).isEqualTo(1);
        assertThat(out.getBeforeOnHand()).isEqualByComparingTo("96");
        assertThat(out.getAfterOnHand()).isEqualByComparingTo("66");
        assertThat(p.lines().get(1).getAfterOnHand()).isEqualByComparingTo("30");
        assertThat(from.getOnHand()).isEqualByComparingTo("66");
        assertThat(to.getOnHand()).isEqualByComparingTo("30");
    }

    @Test
    void reservedAndHeldStockCannotBeTakenAway() {
        StockBalance b = balance(3, "10", "6", "3");          // available 1
        assertThatThrownBy(() -> ledger.post(command, InventoryTransaction.Type.ALLOCATE, "SALES_ORDER", null,
                List.of(StockLedger.Line.allocated(b, new BigDecimal("2")))))
                .isInstanceOf(ApiException.class).hasMessageContaining("available 1").extracting("errorCode").isEqualTo("INSUFFICIENT_STOCK");
        assertThatThrownBy(() -> ledger.post(command, InventoryTransaction.Type.ADJUST, "LOST", null,
                List.of(StockLedger.Line.onHand(b, new BigDecimal("-2")))))
                .extracting("errorCode").isEqualTo("INSUFFICIENT_STOCK");
        assertThat(b.getAllocated()).isEqualByComparingTo("6");    // nothing applied
    }

    @Test
    void anIssueTakesStockOffHandAndOutOfTheReservation() {
        StockBalance b = balance(4, "100", "70", "0");
        StockLedger.Posting p = ledger.post(command, InventoryTransaction.Type.ISSUE, "SALES_ORDER", null,
                List.of(new StockLedger.Line(b, new BigDecimal("-70"), new BigDecimal("-70"), BigDecimal.ZERO)));
        assertThat(b.getOnHand()).isEqualByComparingTo("30");
        assertThat(b.getAllocated()).isEqualByComparingTo("0");
        assertThat(p.lines().getFirst().getAfterAllocated()).isEqualByComparingTo("0");
    }

    @Test
    void aCommandThatChangesNothingIsRefused() {
        StockBalance b = balance(5, "1", "0", "0");
        assertThatThrownBy(() -> ledger.post(command, InventoryTransaction.Type.MOVE, "MOVE", null,
                List.of(StockLedger.Line.onHand(b, BigDecimal.ZERO)))).extracting("errorCode").isEqualTo("NOTHING_TO_POST");
    }

    @Test
    void theStockKeyIsTheSameStringTheSeedHashesInSql() {
        // R__dev_tenants.sql: UNHEX(SHA2(CONCAT_WS('|', facility, owner, item, location, COALESCE(hu, ''), COALESCE(lot, ''), status), 256))
        StockKey k = new StockKey("DC-CHI", 5L, "CLOTH-MICROFIBER-3PK", "WH-CHI-PICK-A-A02-01-A", null, null, 7L);
        assertThat(k.canonical()).isEqualTo("DC-CHI|5|CLOTH-MICROFIBER-3PK|WH-CHI-PICK-A-A02-01-A|||7");
        assertThat(k.hex()).isEqualTo("%064x".formatted(new java.math.BigInteger(1, sha256(k.canonical()))));
        assertThat(k.at("WH-CHI-QA-QA-01", 9L).canonical()).isEqualTo("DC-CHI|5|CLOTH-MICROFIBER-3PK|WH-CHI-QA-QA-01|9||7");
        assertThat(k.withStatus(8L).canonical()).endsWith("|||8");
    }

    static byte[] sha256(String s) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
