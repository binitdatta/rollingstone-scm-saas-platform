package com.rollingstone.scm.warehouseoutbound.engine;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.warehouseoutbound.config.ScmOutboundProperties;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.picking.PickInventoryCommand;

/**
 * Writes the command log inside the warehouse change's transaction: ISSUE for a pick confirmation (that quantity of
 * that balance leaves stock) and RELEASE for a short pick or a cancelled line (the reservation goes back, on one
 * balance when it is known). Nothing is sent here: {@link InventoryDispatcher} sends PENDING commands once the
 * transaction has committed.
 */
@Component
public class CommandLog {

    private final PickInventoryCommand.Repository commands;
    private final ScmOutboundProperties.Dispatch config;

    public CommandLog(PickInventoryCommand.Repository commands, ScmOutboundProperties properties) {
        this.commands = commands;
        this.config = properties.dispatch();
    }

    /** Take {@code qty} (base unit) of balance {@code balanceRef} of an allocation off hand: it was picked (confirmation). */
    public PickInventoryCommand issue(CommandRunner.Ctx ctx, long orderId, long lineId, String allocationKey, long balanceRef, BigDecimal qty,
                                      long confirmationId) {
        return command(ctx, PickInventoryCommand.Type.ISSUE, orderId, lineId, allocationKey, balanceRef, qty, confirmationId, null, null);
    }

    /** Give back {@code qty} of a reservation that will not be picked: a short pick (on its balance) or a cancellation. */
    public PickInventoryCommand release(CommandRunner.Ctx ctx, long orderId, long lineId, String allocationKey, Long balanceRef, BigDecimal qty,
                                        Long shortPickId, Long cancellationId) {
        return command(ctx, PickInventoryCommand.Type.RELEASE, orderId, lineId, allocationKey, balanceRef, qty, null, shortPickId, cancellationId);
    }

    private PickInventoryCommand command(CommandRunner.Ctx ctx, PickInventoryCommand.Type type, long orderId, long lineId, String allocationKey,
                                         Long balanceRef, BigDecimal qty, Long confirmationId, Long shortPickId, Long cancellationId) {
        String who = ctx.who().length() > 255 ? ctx.who().substring(0, 255) : ctx.who();
        PickInventoryCommand c = new PickInventoryCommand(ctx.tenantId(), confirmationId, shortPickId, cancellationId, orderId, lineId, allocationKey,
                balanceRef, qty, who, OutboundJournal.bytes(UUID.randomUUID()), type, ctx.now());
        c.setStatus(PickInventoryCommand.Status.PENDING);
        c.setAttempts(0);
        // the request that wrote it sends it at once; the background job only takes over one retry interval later
        c.setNextAttemptAt(ctx.now().plus(config.firstRetry()));
        c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        return commands.saveAndFlush(c);
    }
}
