package com.rollingstone.scm.ordermanagement.engine;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.rollingstone.scm.ordermanagement.config.ScmOrderProperties;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.order.InventoryCommand;
import com.rollingstone.scm.ordermanagement.order.NetworkReservation;
import com.rollingstone.scm.ordermanagement.order.OrderDeliveryGroup;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;

/**
 * Writes the command log inside the order change's transaction: a reservation (what is asked of inventory for one
 * line and delivery group) with its ALLOCATE command, and RELEASE / ISSUE commands on an existing reservation. Nothing
 * is sent here: {@link InventoryDispatcher} sends PENDING commands once the transaction has committed.
 */
@Component
public class CommandLog {

    private final NetworkReservation.Repository reservations;
    private final InventoryCommand.Repository commands;
    private final ScmOrderProperties.Dispatch config;

    public CommandLog(NetworkReservation.Repository reservations, InventoryCommand.Repository commands, ScmOrderProperties properties) {
        this.reservations = reservations;
        this.commands = commands;
        this.config = properties.dispatch();
    }

    /**
     * Ask inventory to reserve {@code qty} (line unit) of the line at the group's ship-from facility, for the order's
     * legal entity (the inventory owner). The reservation key (inventory's allocationKey) is new for every ask.
     */
    public NetworkReservation allocate(CommandRunner.Ctx ctx, OrderHeader o, OrderLine l, OrderDeliveryGroup g, BigDecimal qty) {
        BigDecimal base = OrderState.toBase(l, qty);
        String key = "OM-" + UUID.randomUUID().toString().replace("-", "");
        NetworkReservation r = new NetworkReservation(ctx.tenantId(), l.getId(), g.getId(), g.getShipFromFacilityRef(), o.getOrganizationRef(),
                l.getItemRef(), l.getBaseUomCode(), base, key);
        r.setReservedQty(BigDecimal.ZERO);
        r.setReleasedQty(BigDecimal.ZERO);
        r.setTransferredQty(BigDecimal.ZERO);
        r.setIssuedQty(BigDecimal.ZERO);
        r.setStatus(NetworkReservation.Status.PENDING);
        r.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        reservations.saveAndFlush(r);
        command(ctx, o, r, null, InventoryCommand.Type.ALLOCATE, base);
        return r;
    }

    /** Give back {@code base} (null = everything inventory still holds) of a reservation. */
    public InventoryCommand release(CommandRunner.Ctx ctx, OrderHeader o, NetworkReservation r, BigDecimal base) {
        return command(ctx, o, r, null, InventoryCommand.Type.RELEASE, base);
    }

    /** Take {@code base} of a reservation off hand: it was shipped on fulfillment line {@code fulfillmentLineId}. */
    public InventoryCommand issue(CommandRunner.Ctx ctx, OrderHeader o, NetworkReservation r, long fulfillmentLineId, BigDecimal base) {
        return command(ctx, o, r, fulfillmentLineId, InventoryCommand.Type.ISSUE, base);
    }

    private InventoryCommand command(CommandRunner.Ctx ctx, OrderHeader o, NetworkReservation r, Long fulfillmentLineId,
                                     InventoryCommand.Type type, BigDecimal base) {
        InventoryCommand c = new InventoryCommand(ctx.tenantId(), o.getId(), r.getId(), fulfillmentLineId, OrderJournal.bytes(UUID.randomUUID()),
                type, base, ctx.who().length() > 255 ? ctx.who().substring(0, 255) : ctx.who(), ctx.now());
        c.setStatus(InventoryCommand.Status.PENDING);
        c.setAttempts(0);
        // the request that wrote it sends it at once; the background job only takes over one retry interval later
        c.setNextAttemptAt(ctx.now().plus(config.firstRetry()));
        c.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        return commands.saveAndFlush(c);
    }
}
