package com.rollingstone.scm.inventory.engine;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.CurrentActor;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.stock.InventoryCommand;
import com.rollingstone.scm.inventory.stock.InventoryLedger;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.stock.StockBalance;

/**
 * The only code that changes stock numbers. Every change is a transaction with one ledger line per balance touched,
 * written in the caller's database transaction together with the balances, the command's own records, history and
 * outbox events - all or nothing.
 *
 * <p>Concurrency: balances are locked (SELECT ... FOR UPDATE) in ascending id order before they are read for a
 * decision, so two commands on the same stock queue up instead of both seeing the old quantity, and two commands
 * locking the same set cannot deadlock. The row version is a second line of defence.</p>
 *
 * <p>Correctness: a line that would make on hand, allocated or held negative, or allocated + held exceed on hand, is
 * refused with 422 and the whole command rolls back. MySQL's CHECK constraints on stock_balance and inventory_ledger
 * enforce the same rules again.</p>
 */
@Component
public class StockLedger {

    /** One balance and how its three quantities change. */
    public record Line(StockBalance balance, BigDecimal onHand, BigDecimal allocated, BigDecimal held) {

        public static Line onHand(StockBalance b, BigDecimal delta) {
            return new Line(b, delta, BigDecimal.ZERO, BigDecimal.ZERO);
        }

        public static Line allocated(StockBalance b, BigDecimal delta) {
            return new Line(b, BigDecimal.ZERO, delta, BigDecimal.ZERO);
        }

        public static Line held(StockBalance b, BigDecimal delta) {
            return new Line(b, BigDecimal.ZERO, BigDecimal.ZERO, delta);
        }

        boolean zero() {
            return onHand.signum() == 0 && allocated.signum() == 0 && held.signum() == 0;
        }
    }

    /** The posted transaction and its lines (balances already changed). */
    public record Posting(InventoryTransaction transaction, List<InventoryLedger> lines) {
    }

    private final StockBalance.Repository balances;
    private final InventoryTransaction.Repository transactions;
    private final InventoryLedger.Repository ledger;
    private final InventoryCommand.Repository commands;
    private final EntityManager em;
    private final Numbers numbers;
    private final CurrentActor currentActor;
    private final Clock clock;

    public StockLedger(StockBalance.Repository balances, InventoryTransaction.Repository transactions, InventoryLedger.Repository ledger,
                       InventoryCommand.Repository commands, EntityManager em, Numbers numbers, CurrentActor currentActor, Clock clock) {
        this.balances = balances;
        this.transactions = transactions;
        this.ledger = ledger;
        this.commands = commands;
        this.em = em;
        this.numbers = numbers;
        this.currentActor = currentActor;
        this.clock = clock;
    }

    /**
     * The balance for a stock key, created empty (0/0/0) if this stock was never there, and locked. Creating is an
     * INSERT ... ON DUPLICATE KEY no-op, so two commands creating the same balance at once both end up on one row.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public StockBalance balance(String tenantId, StockKey key, String baseUom) {
        return lock(tenantId, balanceId(tenantId, key, baseUom));
    }

    /**
     * The id of the balance for a stock key, creating the empty row if needed - WITHOUT locking it, so a caller that
     * needs several balances (a move: source and destination) can lock them all together in id order.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long balanceId(String tenantId, StockKey key, String baseUom) {
        byte[] hash = key.hash();
        balances.insertIfAbsent(tenantId, key.facilityRef(), key.ownerId(), key.itemRef(), key.locationRef(), key.huId(), key.lotId(),
                key.statusId(), hash, baseUom, currentActor.get().auditName());
        StockBalance b = balances.findByTenantIdAndStockKey(tenantId, hash)
                .orElseThrow(() -> new IllegalStateException("balance row missing after insert for " + key.canonical()));
        if (!b.getBaseUom().equals(baseUom)) {
            throw new ApiException.BusinessRule("UOM_MISMATCH", "This stock is kept in " + b.getBaseUom() + ", not " + baseUom);
        }
        return b.getId();
    }

    /** Locks the balances (ascending id, fresh from the database) and returns them in that order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<StockBalance> lock(String tenantId, Collection<Long> ids) {
        List<StockBalance> locked = new ArrayList<>();
        for (Long id : new TreeSet<>(ids)) {
            StockBalance b = em.find(StockBalance.class, id);
            if (b == null || !tenantId.equals(b.getTenantId())) {
                throw new ApiException.NotFound("Stock balance", id);
            }
            em.refresh(b, LockModeType.PESSIMISTIC_WRITE);
            locked.add(b);
        }
        return locked;
    }

    /** Locks one balance of the tenant. */
    @Transactional(propagation = Propagation.MANDATORY)
    public StockBalance lock(String tenantId, Long id) {
        return lock(tenantId, List.of(id)).getFirst();
    }

    /** Records the command (what was asked, by which system, under which reference). */
    @Transactional(propagation = Propagation.MANDATORY)
    public InventoryCommand command(String tenantId, String commandType, String sourceSystem, String sourceReference, byte[] requestHash) {
        Actor actor = currentActor.get();
        Instant now = clock.instant();
        InventoryCommand c = new InventoryCommand(tenantId, uuidBytes(), commandType, sourceSystem, truncate(sourceReference, 200),
                requestHash, now);
        c.initialize(GovernedEntity.Lifecycle.ACTIVE, actor.auditName(), now);
        return commands.save(c);
    }

    /**
     * Posts a transaction: checks every line against the locked balances, writes the transaction and its ledger
     * lines, and applies the deltas. Lines on the same balance are applied in order (a status change from and to
     * different balances, a move within one balance never happens).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Posting post(InventoryCommand command, InventoryTransaction.Type type, String reasonCode, Long reversalOf, List<Line> lines) {
        List<Line> real = lines.stream().filter(l -> !l.zero()).toList();
        if (real.isEmpty()) {
            throw new ApiException.BusinessRule("NOTHING_TO_POST", "The command does not change any quantity");
        }
        Actor actor = currentActor.get();
        Instant now = clock.instant();
        String tenantId = command.getTenantId();
        for (Line l : real) {
            requireValid(l);
        }
        InventoryTransaction tx = new InventoryTransaction(tenantId, command.getId(), numbers.next("TX"), type, reasonCode, now,
                truncate(actor.auditName(), 200), reversalOf);
        tx.initialize(GovernedEntity.Lifecycle.ACTIVE, actor.auditName(), now);
        transactions.saveAndFlush(tx);
        List<InventoryLedger> written = new ArrayList<>();
        int n = 1;
        for (Line l : real) {
            StockBalance b = l.balance();
            InventoryLedger line = new InventoryLedger(tenantId, tx.getId(), n++, b, l.onHand(), l.allocated(), l.held());
            line.initialize(GovernedEntity.Lifecycle.ACTIVE, actor.auditName(), now);
            b.apply(l.onHand(), l.allocated(), l.held());
            b.touch(actor.auditName(), now);
            written.add(ledger.save(line));
        }
        balances.flush();
        ledger.flush();
        return new Posting(tx, written);
    }

    /** Refuses a line whose result is not a valid balance, saying exactly what is missing. */
    static void requireValid(Line l) {
        StockBalance b = l.balance();
        BigDecimal onHand = b.getOnHand().add(l.onHand());
        BigDecimal allocated = b.getAllocated().add(l.allocated());
        BigDecimal held = b.getHeld().add(l.held());
        if (onHand.signum() < 0 || allocated.signum() < 0 || held.signum() < 0 || allocated.add(held).compareTo(onHand) > 0) {
            BigDecimal need = l.onHand().signum() < 0 ? l.onHand().negate() : l.allocated().add(l.held());
            throw new ApiException.BusinessRule("INSUFFICIENT_STOCK", "Balance #" + b.getId() + " (" + b.getItemRef() + " at "
                    + b.getLocationRef() + ") has on hand " + plain(b.getOnHand()) + ", allocated " + plain(b.getAllocated()) + ", held "
                    + plain(b.getHeld()) + " - available " + plain(b.available()) + "; this needs " + plain(need));
        }
    }

    public static String plain(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().toPlainString();
    }

    /** View of one ledger line for events and the API (balance identity resolved by the caller). */
    public static Map<String, Object> deltas(InventoryLedger l) {
        return Map.of("onHand", l.getDeltaOnHand(), "allocated", l.getDeltaAllocated(), "held", l.getDeltaHeld());
    }

    private static byte[] uuidBytes() {
        java.util.UUID u = java.util.UUID.randomUUID();
        return java.nio.ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
