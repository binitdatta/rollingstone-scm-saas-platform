package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.ordermanagement.change.BusinessAudit;
import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.security.Permission;
import com.rollingstone.scm.ordermanagement.config.ScmOrderProperties;
import com.rollingstone.scm.ordermanagement.engine.BodyCheck;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.engine.Numbers;
import com.rollingstone.scm.ordermanagement.engine.OrderJournal;
import com.rollingstone.scm.ordermanagement.engine.OrderState;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.order.FulfillmentEvent;
import com.rollingstone.scm.ordermanagement.order.FulfillmentLine;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.order.OrderLine;
import com.rollingstone.scm.ordermanagement.order.OrderLineSerial;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization.Status;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ChangeDispositionBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.CorrectBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.GradeBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.LineBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReasonBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReceiveBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReceivedLine;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.RefundBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.ReturnBody;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests.TransportBody;

/**
 * Customer returns, from the request to the refund. Who does what:
 * <ol>
 *   <li>customer service asks for the return of shipped goods; the return policy authorizes it at once, or an order
 *       manager other than the requester decides;</li>
 *   <li>the warehouse receives what arrives; inventory books it in status RETURNED, where nobody can sell it;</li>
 *   <li>a supervisor or quality inspector grades it and decides: restock, repair, back to the vendor, scrap (not by
 *       the person who received it); inventory books that too;</li>
 *   <li>when everything of a receipt is graded its refund is worked out, and an order manager or finance analyst other
 *       than the requester of the return pays or rejects it.</li>
 * </ol>
 * Inventory is told through a command log written with the change ({@link ReturnDispatcher}), never from in here.
 */
@Service
public class ReturnService {

    private final CommandRunner runner;
    private final ReturnLedger ledger;
    private final ReturnDispatcher dispatcher;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final BodyCheck check;
    private final PaymentProvider payments;
    private final ScmOrderProperties.Dispatch config;
    private final OrderHeader.Repository orders;
    private final OrderLine.Repository orderLines;
    private final SalesChannel.Repository channels;
    private final FulfillmentOrder.Repository fulfillments;
    private final FulfillmentLine.Repository fulfillmentLines;
    private final FulfillmentEvent.Repository fulfillmentEvents;
    private final ReturnPolicy.Repository policies;
    private final ReturnAuthorization.Repository returns;
    private final ReturnLine.Repository lines;
    private final ReturnEligibility.Repository eligibility;
    private final ReturnApproval.Repository approvals;
    private final ReturnTransport.Repository transports;
    private final ReturnReceipt.Repository receipts;
    private final ReturnReceiptLine.Repository receiptLines;
    private final ReturnSerial.Repository serials;
    private final OrderLineSerial.Repository shippedUnits;
    private final ReturnInspection.Repository inspections;
    private final ReturnDisposition.Repository dispositions;
    private final ReturnCommand.Repository commands;
    private final RefundRequest.Repository refunds;
    private final RefundLine.Repository refundLines;
    private final RefundResult.Repository refundResults;

    public ReturnService(CommandRunner runner, ReturnLedger ledger, ReturnDispatcher dispatcher, RemoteServices remote, Numbers numbers, BodyCheck check,
                         PaymentProvider payments, ScmOrderProperties properties, OrderHeader.Repository orders, OrderLine.Repository orderLines,
                         SalesChannel.Repository channels, FulfillmentOrder.Repository fulfillments, FulfillmentLine.Repository fulfillmentLines,
                         FulfillmentEvent.Repository fulfillmentEvents, ReturnPolicy.Repository policies, ReturnAuthorization.Repository returns,
                         ReturnLine.Repository lines, ReturnEligibility.Repository eligibility, ReturnApproval.Repository approvals,
                         ReturnTransport.Repository transports, ReturnReceipt.Repository receipts, ReturnReceiptLine.Repository receiptLines,
                         ReturnSerial.Repository serials, ReturnInspection.Repository inspections, ReturnDisposition.Repository dispositions,
                         ReturnCommand.Repository commands, RefundRequest.Repository refunds, RefundLine.Repository refundLines,
                         RefundResult.Repository refundResults, OrderLineSerial.Repository shippedUnits) {
        this.runner = runner;
        this.ledger = ledger;
        this.dispatcher = dispatcher;
        this.remote = remote;
        this.numbers = numbers;
        this.check = check;
        this.payments = payments;
        this.config = properties.dispatch();
        this.orders = orders;
        this.orderLines = orderLines;
        this.channels = channels;
        this.fulfillments = fulfillments;
        this.fulfillmentLines = fulfillmentLines;
        this.fulfillmentEvents = fulfillmentEvents;
        this.policies = policies;
        this.returns = returns;
        this.lines = lines;
        this.eligibility = eligibility;
        this.approvals = approvals;
        this.transports = transports;
        this.receipts = receipts;
        this.receiptLines = receiptLines;
        this.serials = serials;
        this.inspections = inspections;
        this.dispositions = dispositions;
        this.commands = commands;
        this.refunds = refunds;
        this.refundLines = refundLines;
        this.refundResults = refundResults;
        this.shippedUnits = shippedUnits;
    }

    // ------------------------------------------------------------------ 1 the request

    /** One line of an order as returns see it; quantities in the base unit. */
    public record Returnable(OrderLine line, BigDecimal shipped, BigDecimal returned, Instant shippedAt, java.time.LocalDate deliveredOn,
                             Instant countsFrom, String facility, ReturnMath.LineMoney money) {
        public BigDecimal open() {
            return shipped.subtract(returned).max(BigDecimal.ZERO);
        }

        public BigDecimal ordered() {
            return OrderState.toBase(line, line.getOrderedQty());
        }
    }

    /** Every line of the order: what shipped (when, from where), what is already coming back, what it cost. */
    public List<Returnable> returnable(OrderHeader o) {
        String t = o.getTenantId();
        List<OrderLine> ls = orderLines.findByTenantIdAndOrderIdOrderByLineNumber(t, o.getId());
        List<ReturnMath.LineMoney> money = ReturnMath.shares(ls.stream().map(l -> l.getUnitPrice().multiply(l.getOrderedQty())).toList(),
                o.getDiscountTotal(), o.getTaxTotal(), o.getFreightTotal(), ReturnMath.decimals(o.getCurrencyCode()));
        Map<Long, Instant> shippedAt = new HashMap<>();
        Map<Long, Instant> countsFrom = new HashMap<>();
        Map<Long, java.time.LocalDate> deliveredOn = new HashMap<>();
        Map<Long, String> facility = new HashMap<>();
        for (FulfillmentOrder f : fulfillments.findByTenantIdAndOrderIdOrderById(t, o.getId())) {
            Map<Long, Long> orderLineOf = new HashMap<>();
            fulfillmentLines.findByTenantIdAndFulfillmentIdOrderById(t, f.getId()).forEach(fl -> orderLineOf.put(fl.getId(), fl.getOrderLineId()));
            for (FulfillmentEvent e : fulfillmentEvents.findByTenantIdAndFulfillmentIdOrderById(t, f.getId())) {
                Long line = orderLineOf.get(e.getFulfillmentLineId());
                if ("SHIPPED".equals(e.getEventType()) && line != null) {
                    // the last part counts; goods with a signed delivery count from the end of that day, wherever on Earth it was
                    Instant from = f.getDeliveredOn() == null ? e.getOccurredAt()
                            : f.getDeliveredOn().plusDays(1).atStartOfDay(java.time.ZoneOffset.ofHours(-12)).toInstant();
                    shippedAt.merge(line, e.getOccurredAt(), (a, b) -> a.isAfter(b) ? a : b);
                    countsFrom.merge(line, from, (a, b) -> a.isAfter(b) ? a : b);
                    if (f.getDeliveredOn() != null) {
                        deliveredOn.merge(line, f.getDeliveredOn(), (a, b) -> a.isAfter(b) ? a : b);
                    }
                    facility.put(line, f.getFacilityRef());
                }
            }
        }
        Map<Long, BigDecimal> back = new HashMap<>();
        List<ReturnAuthorization> rs = returns.findByTenantIdAndOrderIdOrderById(t, o.getId());
        Map<Long, Status> status = new HashMap<>();
        rs.forEach(r -> status.put(r.getId(), r.getStatus()));
        if (!rs.isEmpty()) {
            for (ReturnLine rl : lines.findByTenantIdAndAuthorizationIdInOrderById(t, status.keySet())) {
                back.merge(rl.getOrderLineId(), comingBack(status.get(rl.getAuthorizationId()), rl), BigDecimal::add);
            }
        }
        List<Returnable> out = new ArrayList<>();
        for (int i = 0; i < ls.size(); i++) {
            OrderLine l = ls.get(i);
            out.add(new Returnable(l, OrderState.toBase(l, l.getFulfilledQty()), back.getOrDefault(l.getId(), BigDecimal.ZERO), shippedAt.get(l.getId()),
                    deliveredOn.get(l.getId()), countsFrom.get(l.getId()), facility.get(l.getId()), money.get(i)));
        }
        return out;
    }

    /** What a return takes from the returnable quantity of its order line. */
    static BigDecimal comingBack(Status s, ReturnLine l) {
        return switch (s) {
            case REJECTED, CANCELLED -> BigDecimal.ZERO;
            case REQUESTED -> l.getRequestedQty();
            default -> l.getAuthorizedQty(); // closing a return short lowers it to what arrived
        };
    }

    /** The policy for the order's channel, else the one for all channels. */
    public ReturnPolicy policyFor(OrderHeader o) {
        String channel = channels.findByTenantIdAndId(o.getTenantId(), o.getChannelId()).map(SalesChannel::getCode).orElse(null);
        List<ReturnPolicy> active = policies.findByTenantIdAndLifecycleStatusOrderById(o.getTenantId(), GovernedEntity.Lifecycle.ACTIVE);
        return active.stream().filter(p -> p.getChannelCode() != null && p.getChannelCode().equals(channel)).findFirst()
                .or(() -> active.stream().filter(p -> p.getChannelCode() == null).findFirst()).orElse(null);
    }

    public CommandRunner.Result request(String tenant, ReturnBody raw, String key, String source) {
        ReturnBody b = check.valid(raw);
        return runner.run(tenant, Permission.RETURN_REQUEST, "return-request", key, source, b.orderNumber(), b, ctx -> {
            String t = ctx.tenantId();
            OrderHeader found = orders.findByTenantIdAndOrderNumber(t, b.orderNumber().trim()).orElseThrow(() -> new ApiException.NotFound("Order", b.orderNumber()));
            RemoteServices.ReturnTerms agreed = remote.returnTerms(t, found.getCustomerRef()); // before the lock: it may take a moment
            OrderHeader o = orders.lockById(found.getId());
            ReturnPolicy p = policyFor(o);
            if (p == null) {
                throw new ApiException.BusinessRule("NO_RETURN_POLICY", "There is no active return policy for this order's channel: set one up first");
            }
            int days = days(p, agreed);
            String policyName = agreed.code() == null ? p.getCode() : p.getCode() + " and the customer's " + agreed.code();
            Map<Integer, Returnable> byNumber = new LinkedHashMap<>();
            returnable(o).forEach(r -> byNumber.put(r.line().getLineNumber(), r));
            String facility = b.facilityCode();
            BigDecimal value = BigDecimal.ZERO;
            Set<Integer> seen = new HashSet<>();
            List<BigDecimal> quantities = new ArrayList<>();
            int decimals = ReturnMath.decimals(o.getCurrencyCode());
            for (LineBody l : b.lines()) {
                String where = "line " + l.orderLineNumber() + ": ";
                Returnable r = byNumber.get(l.orderLineNumber());
                if (r == null) {
                    throw new ApiException.BusinessRule("UNKNOWN_ORDER_LINE", where + "order " + o.getOrderNumber() + " has no such line");
                }
                if (!seen.add(l.orderLineNumber())) {
                    throw new ApiException.BusinessRule("DUPLICATE_LINE", where + "named twice; add the quantities up");
                }
                if (!ReturnRequests.REASONS.containsKey(l.reasonCode())) {
                    throw new ApiException.BusinessRule("UNKNOWN_RETURN_REASON", where + "reasonCode must be one of " + ReturnRequests.REASONS.keySet());
                }
                BigDecimal q = base(r.line(), l, where);
                if (r.shipped().signum() <= 0) {
                    throw new ApiException.BusinessRule("NOT_SHIPPED", where + r.line().getItemRef() + " has not shipped yet: cancel it instead of returning it");
                }
                if (q.compareTo(r.open()) > 0) {
                    throw new ApiException.BusinessRule("MORE_THAN_RETURNABLE", where + "only " + OrderJournal.plain(r.open()) + " "
                            + r.line().getBaseUomCode() + " of " + r.line().getItemRef() + " can still come back (" + OrderJournal.plain(r.shipped())
                            + " shipped, " + OrderJournal.plain(r.returned()) + " already returned or on the way)");
                }
                quantities.add(q);
                ReturnMath.Refund m = ReturnMath.refund(r.money(), r.ordered(), BigDecimal.ZERO, q, false, BigDecimal.ZERO, decimals);
                value = value.add(m.goods()).add(m.tax());
                facility = facility == null ? r.facility() : facility;
            }
            if (facility == null) {
                throw new ApiException.BusinessRule("FACILITY_REQUIRED", "facilityCode: say where the goods will arrive");
            }
            remote.requireFacility(t, facility, "facilityCode");

            // several small returns of one order count together, or the limit would mean nothing
            BigDecimal together = returns.findByTenantIdAndOrderIdOrderById(t, o.getId()).stream()
                    .filter(r -> r.getStatus() != Status.REJECTED && r.getStatus() != Status.CANCELLED)
                    .map(ReturnAuthorization::getValueAmount).reduce(value, BigDecimal::add);
            ReturnAuthorization a = new ReturnAuthorization(t, numbers.next("RMA"), o.getId(), o.getOrderNumber(), o.getCustomerRef(), p.getId(), "CUSTOMER",
                    ctx.now(), facility, o.getOrganizationRef(), o.getCurrencyCode(), value, days, p.getRestockingFeePct(), trim(b.comment()), agreed.code());
            a.setStatus(Status.REQUESTED);
            ledger.open(ctx, a);
            returns.saveAndFlush(a);

            boolean byPolicy = true;
            List<Map<String, Object>> lv = new ArrayList<>();
            for (int i = 0; i < b.lines().size(); i++) {
                LineBody l = b.lines().get(i);
                Returnable r = byNumber.get(l.orderLineNumber());
                ReturnLine rl = new ReturnLine(t, a.getId(), i + 1, r.line().getId(), r.line().getLineNumber(), r.line().getItemRef(), quantities.get(i),
                        r.line().getBaseUomCode(), l.reasonCode(), trim(l.comment()));
                rl.setAuthorizedQty(BigDecimal.ZERO);
                rl.setReceivedQty(BigDecimal.ZERO);
                rl.setGradedQty(BigDecimal.ZERO);
                ledger.open(ctx, rl);
                lines.saveAndFlush(rl);
                List<String> codes = new ArrayList<>();
                List<String> why = new ArrayList<>();
                judge(p, days, o.getCurrencyCode(), together, r.countsFrom(), r.deliveredOn() != null, ctx.now(), codes, why);
                byPolicy &= codes.isEmpty();
                ReturnEligibility e = new ReturnEligibility(t, rl.getId(), OrderJournal.bytes(UUID.randomUUID()), codes.isEmpty() ? "ELIGIBLE" : "NEEDS_APPROVAL",
                        codes.isEmpty() ? "WITHIN_POLICY" : codes.getFirst(),
                        codes.isEmpty() ? "Within policy " + policyName : String.join("; ", why), ctx.now());
                ledger.open(ctx, e);
                eligibility.save(e);
                lv.add(Map.of("lineNumber", rl.getLineNumber(), "orderLineNumber", rl.getOrderLineNumber(), "itemCode", rl.getItemRef(),
                        "quantity", OrderJournal.plain(rl.getRequestedQty()), "uomCode", rl.getUom(), "reasonCode", rl.getReasonCode()));
            }
            if (b.carrierCode() != null || b.trackingNumber() != null) {
                transport(ctx, a, b.carrierCode(), b.trackingNumber());
            }
            ledger.record(ctx, a, null, "ReturnRequested", BusinessAudit.Operation.CREATE, "return.request", null, a.getComment(),
                    Map.of("value", OrderJournal.plain(value), "currencyCode", a.getCurrencyCode(), "policyCode", p.getCode(), "lines", lv));
            if (byPolicy) {
                authorize(ctx, a, "policy " + p.getCode(), "Within policy " + policyName);
            }
            return a.getId();
        });
    }

    /** The days agreed with the customer win over those of the channel's policy. */
    static int days(ReturnPolicy p, RemoteServices.ReturnTerms agreed) {
        return agreed.code() == null ? p.getReturnDays() : agreed.days();
    }

    /** Why an order manager has to decide about a line; nothing added = the policy allows it. */
    static void judge(ReturnPolicy p, int days, String currency, BigDecimal value, Instant from, boolean delivered, Instant now, List<String> codes, List<String> why) {
        if (days == 0 || from == null || now.isAfter(from.plus(Duration.ofDays(days)))) {
            codes.add("OUTSIDE_WINDOW");
            why.add(days == 0 ? "No returns are agreed" : from == null ? "It is not known when this shipped" : (delivered ? "Delivered by " : "Shipped ") + from.toString().substring(0, 10) + ", more than "
                    + days + " days ago");
        }
        if (!p.getLimitCurrency().equals(currency)) {
            codes.add("OTHER_CURRENCY");
            why.add("The order is in " + currency + ", the policy's limit in " + p.getLimitCurrency());
        } else if (value.compareTo(p.getAutoApproveLimit()) > 0) {
            codes.add("ABOVE_LIMIT");
            why.add("Returns of this order are worth " + OrderJournal.plain(value) + " " + currency + ", more than the limit of "
                    + OrderJournal.plain(p.getAutoApproveLimit()));
        }
    }

    private static BigDecimal base(OrderLine l, LineBody b, String where) {
        String uom = b.uomCode() == null ? l.getBaseUomCode() : b.uomCode();
        if (uom.equals(l.getBaseUomCode())) {
            return b.quantity();
        }
        if (uom.equals(l.getUomCode())) {
            return OrderState.toBase(l, b.quantity());
        }
        throw new ApiException.BusinessRule("UNKNOWN_UNIT", where + "uomCode must be " + l.getBaseUomCode()
                + (l.getUomCode().equals(l.getBaseUomCode()) ? "" : " or " + l.getUomCode()));
    }

    private void authorize(CommandRunner.Ctx ctx, ReturnAuthorization a, String approver, String comment) {
        for (ReturnLine l : lines.findByTenantIdAndAuthorizationIdOrderByLineNumber(ctx.tenantId(), a.getId())) {
            l.setAuthorizedQty(l.getRequestedQty());
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
        }
        decision(ctx, a, "APPROVED", approver, comment);
        a.setStatus(Status.AUTHORIZED);
        ledger.record(ctx, a, Status.REQUESTED, "ReturnAuthorized", BusinessAudit.Operation.APPROVE, "return.approve", "APPROVED", comment, Map.of("approver", approver));
    }

    private void decision(CommandRunner.Ctx ctx, ReturnAuthorization a, String decision, String approver, String comment) {
        ReturnApproval x = new ReturnApproval(ctx.tenantId(), a.getId(), 1, decision, approver, ctx.now(), comment);
        ledger.open(ctx, x);
        approvals.save(x);
    }

    public Long approve(String tenant, String rma, String comment) {
        return runner.decide(tenant, Permission.RETURN_APPROVE, rma, rma, ctx -> {
            ReturnAuthorization a = requested(ctx, rma, "approve");
            authorize(ctx, a, ctx.who(), trim(comment));
            return a.getId();
        });
    }

    public Long reject(String tenant, String rma, ReasonBody raw) {
        ReasonBody b = check.valid(raw);
        return runner.decide(tenant, Permission.RETURN_APPROVE, rma, b, ctx -> {
            ReturnAuthorization a = requested(ctx, rma, "reject");
            decision(ctx, a, "REJECTED", ctx.who(), trim(b.comment()));
            a.setStatus(Status.REJECTED);
            a.setClosedAt(ctx.now());
            ledger.record(ctx, a, Status.REQUESTED, "ReturnRejected", BusinessAudit.Operation.REJECT, "return.reject", "REJECTED", trim(b.comment()), Map.of());
            return a.getId();
        });
    }

    private ReturnAuthorization requested(CommandRunner.Ctx ctx, String rma, String step) {
        ReturnAuthorization a = ledger.lock(ctx, rma);
        if (a.getStatus() != Status.REQUESTED) {
            throw new ApiException.Conflict("RETURN_NOT_REQUESTED", "Return " + rma + " is " + a.getStatus() + ": there is nothing to " + step);
        }
        if (ctx.actor().wrote(a.getCreatedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES", "You asked for this return; somebody else must " + step + " it");
        }
        return a;
    }

    /** Nothing has arrived and nothing will: the goods stay with the customer. */
    public Long cancel(String tenant, String rma, ReasonBody raw) {
        ReasonBody b = check.valid(raw);
        return runner.decide(tenant, Permission.RETURN_REQUEST, rma, b, ctx -> {
            ReturnAuthorization a = ledger.lock(ctx, rma);
            if (a.getStatus() != Status.REQUESTED && a.getStatus() != Status.AUTHORIZED) {
                throw new ApiException.Conflict("RETURN_NOT_CANCELLABLE", "Return " + rma + " is " + a.getStatus()
                        + (a.getStatus() == Status.RECEIVING ? ": goods have arrived; say that nothing more is coming instead" : ""));
            }
            Status before = a.getStatus();
            a.setStatus(Status.CANCELLED);
            a.setClosedAt(ctx.now());
            ledger.record(ctx, a, before, "ReturnCancelled", BusinessAudit.Operation.UPDATE, "return.cancel", "CANCELLED", trim(b.comment()), Map.of());
            return a.getId();
        });
    }

    public Long track(String tenant, String rma, TransportBody raw) {
        TransportBody b = check.valid(raw);
        return runner.decide(tenant, Permission.RETURN_REQUEST, rma, b, ctx -> {
            ReturnAuthorization a = ledger.lock(ctx, rma);
            if (a.getStatus() != Status.REQUESTED && a.getStatus() != Status.AUTHORIZED && a.getStatus() != Status.RECEIVING) {
                throw new ApiException.Conflict("RETURN_NOT_OPEN", "Return " + rma + " is " + a.getStatus() + ": nothing is on its way any more");
            }
            transport(ctx, a, b.carrierCode(), b.trackingNumber());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("carrierCode", b.carrierCode());
            m.put("trackingNumber", b.trackingNumber().trim());
            ledger.record(ctx, a, a.getStatus(), "ReturnInTransit", BusinessAudit.Operation.UPDATE, "return.transport", null, null, m);
            return a.getId();
        });
    }

    private void transport(CommandRunner.Ctx ctx, ReturnAuthorization a, String carrier, String tracking) {
        ReturnTransport t = transports.findByTenantIdAndAuthorizationId(ctx.tenantId(), a.getId()).orElse(null);
        if (t == null) {
            t = new ReturnTransport(ctx.tenantId(), a.getId());
            ledger.open(ctx, t);
        } else {
            t.touch(ctx.who(), ctx.now());
        }
        t.setCarrierRef(carrier);
        t.setTrackingNumber(trim(tracking));
        t.setStatus("IN_TRANSIT");
        transports.saveAndFlush(t);
    }

    // ------------------------------------------------------------------ 2 the arrival

    public CommandRunner.Result receive(String tenant, String rma, ReceiveBody raw, String key, String source) {
        ReceiveBody b = check.valid(raw);
        CommandRunner.Result r = runner.run(tenant, Permission.RETURN_RECEIVE, "return-receive:" + rma, key, source, rma, b, ctx -> {
            String t = ctx.tenantId();
            ReturnAuthorization a = ledger.lock(ctx, rma);
            if (a.getStatus() != Status.AUTHORIZED && a.getStatus() != Status.RECEIVING) {
                throw new ApiException.Conflict("RETURN_NOT_RECEIVABLE", "Return " + rma + " is " + a.getStatus()
                        + (a.getStatus() == Status.REQUESTED ? ": an order manager has to approve it first" : ": nothing more is expected"));
            }
            Map<Integer, ReturnLine> byNumber = new LinkedHashMap<>();
            lines.findByTenantIdAndAuthorizationIdOrderByLineNumber(t, a.getId()).forEach(l -> byNumber.put(l.getLineNumber(), l));
            ReturnReceipt receipt = new ReturnReceipt(t, a.getId(), OrderJournal.bytes(UUID.randomUUID()), numbers.next("RR"), a.getFacilityRef(), ctx.now());
            receipt.setStatus(ReturnReceipt.Status.RECEIVED);
            ledger.open(ctx, receipt);
            receipts.saveAndFlush(receipt);
            List<Map<String, Object>> lv = new ArrayList<>();
            for (ReceivedLine x : b.lines()) {
                String where = "line " + x.lineNumber() + ": ";
                ReturnLine l = byNumber.get(x.lineNumber());
                if (l == null) {
                    throw new ApiException.BusinessRule("UNKNOWN_RETURN_LINE", where + "return " + rma + " has no such line");
                }
                BigDecimal open = l.getAuthorizedQty().subtract(l.getReceivedQty());
                if (x.quantity().compareTo(open) > 0) {
                    throw new ApiException.BusinessRule("MORE_THAN_AUTHORIZED", where + "only " + OrderJournal.plain(open) + " " + l.getUom() + " of "
                            + l.getItemRef() + " still expected; the customer needs another return for the rest");
                }
                List<String> sn = clean(x.serialNumbers());
                String lot = trim(x.lotCode());
                controls(t, l, x.quantity(), lot, sn, where);
                sn = ours(t, l, sn, -1L, where);
                ReturnReceiptLine rl = new ReturnReceiptLine(t, receipt.getId(), l.getId(), x.quantity());
                rl.setGradedQty(BigDecimal.ZERO);
                rl.setLotRef(lot);
                rl.setLocationRef(x.locationCode());
                rl.setStatus(ReturnReceiptLine.Status.SENDING);
                ledger.open(ctx, rl);
                receiptLines.saveAndFlush(rl);
                serials(ctx, rl, l, sn);
                l.setReceivedQty(l.getReceivedQty().add(x.quantity()));
                l.touch(ctx.who(), ctx.now());
                lines.saveAndFlush(l);
                command(ctx, a, rl, null, ReturnCommand.Operation.RECEIVE, x.quantity());
                lv.add(Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "quantity", OrderJournal.plain(x.quantity()), "uomCode", l.getUom(),
                        "locationCode", x.locationCode()));
            }
            transports.findByTenantIdAndAuthorizationId(t, a.getId()).ifPresent(tr -> {
                tr.setStatus("ARRIVED");
                tr.touch(ctx.who(), ctx.now());
                transports.saveAndFlush(tr);
            });
            ledger.record(ctx, a, a.getStatus(), "ReturnReceived", BusinessAudit.Operation.UPDATE, "return.receive", null, null,
                    Map.of("receiptNumber", receipt.getReceiptNumber(), "lines", lv));
            ledger.progress(ctx, a);
            return a.getId();
        });
        dispatcher.sendReturn(r.id());
        return r;
    }

    /** Lot and serial numbers are asked for at the dock, not after the parcel has gone: 422 names what is missing. */
    private void controls(String t, ReturnLine l, BigDecimal qty, String lot, List<String> sn, String where) {
        RemoteServices.ItemControls c = remote.itemControls(t, l.getItemRef());
        if (!c.checked()) {
            return;
        }
        if (c.lotControlled() && lot == null) {
            throw new ApiException.BusinessRule("LOT_REQUIRED", where + l.getItemRef() + " is kept by lot: say which lot came back (it is on the label)");
        }
        if (!c.lotControlled() && lot != null) {
            throw new ApiException.BusinessRule("ITEM_NOT_LOT_CONTROLLED", where + l.getItemRef() + " is not kept by lot: leave the lot empty");
        }
        if (c.serialControlled() && qty.compareTo(BigDecimal.valueOf(sn.size())) != 0) {
            throw new ApiException.BusinessRule("SERIALS_REQUIRED", where + l.getItemRef() + " has serial numbers: " + OrderJournal.plain(qty)
                    + " needed, " + sn.size() + " given");
        }
        if (!c.serialControlled() && !sn.isEmpty()) {
            throw new ApiException.BusinessRule("ITEM_NOT_SERIAL_CONTROLLED", where + l.getItemRef() + " has no serial numbers");
        }
    }

    /** The units must be ones that left on this order line, and each comes back once. Returns them as they were written when they left. */
    private List<String> ours(String t, ReturnLine l, List<String> sn, Long receiptLineId, String where) {
        if (sn.isEmpty()) {
            return sn;
        }
        List<String> left = shippedUnits.findByTenantIdAndOrderLineIdInOrderById(t, List.of(l.getOrderLineId())).stream().map(OrderLineSerial::getSerialNumber).toList();
        OrderLine ol = orderLines.findByTenantIdAndId(t, l.getOrderLineId()).orElseThrow();
        boolean complete = OrderState.toBase(ol, ol.getFulfilledQty()).compareTo(BigDecimal.valueOf(left.size())) <= 0;
        List<String> out = match(sn, left, complete, where + l.getItemRef());
        List<String> again = serials.cameBack(t, l.getOrderLineId(), receiptLineId, out);
        if (!again.isEmpty()) {
            throw new ApiException.BusinessRule("SERIAL_ALREADY_RETURNED", where + l.getItemRef() + " " + again.get(0) + " came back on this order already");
        }
        return out;
    }

    /** complete: every unit that left is known. Goods that left before serial numbers were recorded cannot be compared. */
    static List<String> match(List<String> given, List<String> left, boolean complete, String what) {
        List<String> out = new ArrayList<>();
        for (String s : given) {
            String known = left.stream().filter(s::equalsIgnoreCase).findFirst().orElse(null);
            if (known == null && complete) {
                throw new ApiException.BusinessRule("SERIAL_NOT_SHIPPED", what + " " + s + " did not leave on this order; these did: "
                        + String.join(", ", left.subList(0, Math.min(20, left.size()))) + (left.size() > 20 ? " ..." : ""));
            }
            if (out.contains(known == null ? s : known)) {
                throw new ApiException.BusinessRule("DUPLICATE_SERIAL", "serialNumbers: " + s + " is listed twice");
            }
            out.add(known == null ? s : known);
        }
        return out;
    }

    private void serials(CommandRunner.Ctx ctx, ReturnReceiptLine rl, ReturnLine l, List<String> sn) {
        for (String s : sn) {
            ReturnSerial x = new ReturnSerial(ctx.tenantId(), rl.getId(), l.getItemRef(), s);
            ledger.open(ctx, x);
            serials.save(x);
        }
    }

    /** Inventory refused an arrival: put its location, lot or serial numbers right and send it again. */
    public Long correct(String tenant, String rma, long receiptLineId, CorrectBody raw) {
        CorrectBody b = check.valid(raw);
        Long id = runner.decide(tenant, Permission.RETURN_RECEIVE, rma, b, ctx -> {
            ReturnAuthorization a = ledger.lock(ctx, rma);
            ReturnReceiptLine rl = receiptLine(ctx, a, receiptLineId, ReturnReceiptLine.Status.FAILED, "ARRIVAL_NOT_FAILED", "only an arrival inventory refused is corrected");
            ReturnLine l = lines.findByTenantIdAndId(ctx.tenantId(), rl.getLineId()).orElseThrow();
            List<ReturnSerial> old = serials.findByTenantIdAndReceiptLineIdOrderById(ctx.tenantId(), rl.getId());
            List<String> sn = b.serialNumbers() == null || clean(b.serialNumbers()).isEmpty() ? old.stream().map(ReturnSerial::getSerialNumber).toList() : clean(b.serialNumbers());
            String lot = trim(b.lotCode());
            controls(ctx.tenantId(), l, rl.getReceivedQty(), lot, sn, "line " + l.getLineNumber() + ": ");
            sn = ours(ctx.tenantId(), l, sn, rl.getId(), "line " + l.getLineNumber() + ": ");
            serials.deleteAll(old);
            serials.flush();
            serials(ctx, rl, l, sn);
            replaceFailed(ctx, a, rl, null);
            rl.setLocationRef(b.locationCode());
            rl.setLotRef(lot);
            rl.setStatus(ReturnReceiptLine.Status.SENDING);
            rl.touch(ctx.who(), ctx.now());
            receiptLines.saveAndFlush(rl);
            command(ctx, a, rl, null, ReturnCommand.Operation.RECEIVE, rl.getReceivedQty());
            ledger.record(ctx, a, a.getStatus(), "ReturnReceiptCorrected", BusinessAudit.Operation.UPDATE, "return.receipt-correct", null, null,
                    Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "locationCode", b.locationCode()));
            return a.getId();
        });
        dispatcher.sendReturn(id);
        return id;
    }

    /** The arrival was entered wrongly and inventory never booked it: take it back, so it can be entered again. */
    public Long withdraw(String tenant, String rma, long receiptLineId, ReasonBody raw) {
        ReasonBody b = check.valid(raw);
        return runner.decide(tenant, Permission.RETURN_RECEIVE, rma, b, ctx -> {
            ReturnAuthorization a = ledger.lock(ctx, rma);
            ReturnReceiptLine rl = receiptLine(ctx, a, receiptLineId, ReturnReceiptLine.Status.FAILED, "ARRIVAL_NOT_FAILED", "only an arrival inventory refused is taken back");
            replaceFailed(ctx, a, rl, null);
            rl.setStatus(ReturnReceiptLine.Status.WITHDRAWN);
            rl.touch(ctx.who(), ctx.now());
            receiptLines.saveAndFlush(rl);
            ReturnLine l = lines.findByTenantIdAndId(ctx.tenantId(), rl.getLineId()).orElseThrow();
            l.setReceivedQty(l.getReceivedQty().subtract(rl.getReceivedQty()));
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            ledger.record(ctx, a, a.getStatus(), "ReturnReceiptWithdrawn", BusinessAudit.Operation.UPDATE, "return.receipt-withdraw", null, trim(b.comment()),
                    Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "quantity", OrderJournal.plain(rl.getReceivedQty())));
            ReturnReceipt r = ledger.receipt(rl);
            if (receiptLines.findByTenantIdAndReceiptIdOrderById(ctx.tenantId(), r.getId()).stream().allMatch(x -> x.getStatus() == ReturnReceiptLine.Status.WITHDRAWN)) {
                r.setStatus(ReturnReceipt.Status.WITHDRAWN);
                r.touch(ctx.who(), ctx.now());
                receipts.saveAndFlush(r);
            } else {
                settleReceipt(ctx, a, r); // the rest may have been graded already
            }
            ledger.progress(ctx, a);
            return a.getId();
        });
    }

    /** Nothing more is coming: what has not arrived stays with the customer and is not refunded. */
    public Long finish(String tenant, String rma, ReasonBody raw) {
        ReasonBody b = check.valid(raw);
        return runner.decide(tenant, Permission.RETURN_APPROVE, rma, b, ctx -> {
            ReturnAuthorization a = ledger.lock(ctx, rma);
            if (a.getStatus() != Status.RECEIVING) {
                throw new ApiException.Conflict("RETURN_NOT_RECEIVING", "Return " + rma + " is " + a.getStatus()
                        + (a.getStatus() == Status.AUTHORIZED ? ": nothing arrived yet, cancel it instead" : ""));
            }
            for (ReturnLine l : lines.findByTenantIdAndAuthorizationIdOrderByLineNumber(ctx.tenantId(), a.getId())) {
                if (l.getAuthorizedQty().compareTo(l.getReceivedQty()) != 0) {
                    l.setAuthorizedQty(l.getReceivedQty());
                    l.touch(ctx.who(), ctx.now());
                    lines.saveAndFlush(l);
                }
            }
            ledger.record(ctx, a, a.getStatus(), "ReturnFinishedShort", BusinessAudit.Operation.UPDATE, "return.finish", null, trim(b.comment()), Map.of());
            ledger.progress(ctx, a);
            return a.getId();
        });
    }

    // ------------------------------------------------------------------ 3 the grading

    public CommandRunner.Result grade(String tenant, String rma, GradeBody raw, String key, String source) {
        GradeBody b = check.valid(raw);
        CommandRunner.Result r = runner.run(tenant, Permission.RETURN_GRADE, "return-grade:" + rma, key, source, rma, b, ctx -> {
            String t = ctx.tenantId();
            ReturnAuthorization a = ledger.lock(ctx, rma);
            String grade = b.grade().trim().toUpperCase(Locale.ROOT);
            if (!ReturnRequests.GRADES.contains(grade)) {
                throw new ApiException.BusinessRule("UNKNOWN_GRADE", "grade must be one of " + ReturnRequests.GRADES);
            }
            ReturnReceiptLine rl = receiptLine(ctx, a, b.receiptLineId(), ReturnReceiptLine.Status.IN_STOCK, "ARRIVAL_NOT_IN_STOCK",
                    "goods are graded once inventory has them in stock, and only once");
            ReturnDisposition.Type type = allowed(ctx, rl, grade, b.disposition(), b.disposalMethod());
            BigDecimal open = rl.getReceivedQty().subtract(rl.getGradedQty());
            if (b.quantity().compareTo(open) > 0) {
                throw new ApiException.BusinessRule("MORE_THAN_RECEIVED", "quantity: only " + OrderJournal.plain(open) + " still wait for grading");
            }
            ReturnLine l = lines.findByTenantIdAndId(t, rl.getLineId()).orElseThrow();
            List<ReturnSerial> chosen = choose(ctx, rl, b.quantity(), clean(b.serialNumbers()));
            ReturnInspection i = new ReturnInspection(t, rl.getId(), OrderJournal.bytes(UUID.randomUUID()), ctx.now(), ctx.who(), grade, b.quantity(), trim(b.comment()), "DONE");
            ledger.open(ctx, i);
            inspections.saveAndFlush(i);
            ReturnDisposition d = disposition(ctx, a, rl, i, type, b.disposalMethod(), b.evidence(), chosen);
            rl.setGradedQty(rl.getGradedQty().add(b.quantity()));
            if (rl.getGradedQty().compareTo(rl.getReceivedQty()) == 0) {
                rl.setStatus(ReturnReceiptLine.Status.GRADED);
            }
            rl.touch(ctx.who(), ctx.now());
            receiptLines.saveAndFlush(rl);
            l.setGradedQty(l.getGradedQty().add(b.quantity()));
            l.touch(ctx.who(), ctx.now());
            lines.saveAndFlush(l);
            ledger.record(ctx, a, a.getStatus(), "ReturnGraded", BusinessAudit.Operation.UPDATE, "return.grade", null, trim(b.comment()),
                    Map.of("lineNumber", l.getLineNumber(), "itemCode", l.getItemRef(), "quantity", OrderJournal.plain(b.quantity()), "uomCode", l.getUom(),
                            "grade", grade, "disposition", d.getDispositionType().name()));
            settleReceipt(ctx, a, ledger.receipt(rl));
            return a.getId();
        });
        dispatcher.sendReturn(r.id());
        return r;
    }

    /** Inventory refused what was decided (the lot is recalled, say): decide again about the same goods. */
    public Long changeDisposition(String tenant, String rma, long dispositionId, ChangeDispositionBody raw) {
        ChangeDispositionBody b = check.valid(raw);
        Long id = runner.decide(tenant, Permission.RETURN_GRADE, rma, b, ctx -> {
            String t = ctx.tenantId();
            ReturnAuthorization a = ledger.lock(ctx, rma);
            ReturnDisposition old = dispositions.findByTenantIdAndId(t, dispositionId).orElseThrow(() -> new ApiException.NotFound("Disposition", dispositionId));
            ReturnReceiptLine rl = receiptLine(ctx, a, old.getReceiptLineId(), null, null, null);
            if (old.getStatus() != ReturnDisposition.Status.FAILED) {
                throw new ApiException.Conflict("DISPOSITION_NOT_FAILED", "Disposition #" + dispositionId + " is " + old.getStatus()
                        + ": only one that inventory refused is decided again");
            }
            ReturnInspection i = inspections.findByTenantIdAndId(t, old.getInspectionId()).orElseThrow();
            ReturnDisposition.Type type = allowed(ctx, rl, i.getGrade(), b.disposition(), b.disposalMethod());
            replaceFailed(ctx, a, rl, old.getId());
            old.setStatus(ReturnDisposition.Status.REPLACED);
            old.touch(ctx.who(), ctx.now());
            dispositions.saveAndFlush(old);
            ReturnDisposition d = disposition(ctx, a, rl, i, type, b.disposalMethod(), b.evidence(), serials.findByTenantIdAndDispositionIdOrderById(t, old.getId()));
            ledger.record(ctx, a, a.getStatus(), "ReturnDispositionChanged", BusinessAudit.Operation.UPDATE, "return.disposition-change", null, null,
                    Map.of("from", old.getDispositionType().name(), "disposition", d.getDispositionType().name(), "quantity", OrderJournal.plain(d.getQuantity())));
            return a.getId();
        });
        dispatcher.sendReturn(id);
        return id;
    }

    private ReturnDisposition.Type allowed(CommandRunner.Ctx ctx, ReturnReceiptLine rl, String grade, String disposition, String method) {
        ReturnDisposition.Type type;
        try {
            type = ReturnDisposition.Type.valueOf(disposition.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ApiException.BusinessRule("UNKNOWN_DISPOSITION", "disposition must be one of " + List.of(ReturnDisposition.Type.values()));
        }
        if (type == ReturnDisposition.Type.RESTOCK && !ReturnRequests.SELLABLE_GRADES.contains(grade)) {
            throw new ApiException.BusinessRule("GRADE_NOT_SELLABLE", "Grade " + grade + " cannot go back on sale; only A and B can");
        }
        String m = trim(method);
        if (type == ReturnDisposition.Type.SCRAP) {
            if (m == null || !ReturnRequests.DISPOSAL_METHODS.contains(m.toUpperCase(Locale.ROOT))) {
                throw new ApiException.BusinessRule("DISPOSAL_METHOD_REQUIRED", "disposalMethod: say how scrap is disposed of, one of " + ReturnRequests.DISPOSAL_METHODS);
            }
            if (ctx.actor().wrote(rl.getCreatedBy())) {
                throw new ApiException.Forbidden("FOUR_EYES", "You received these goods; somebody else must decide to scrap them");
            }
        } else if (m != null) {
            throw new ApiException.BusinessRule("DISPOSAL_METHOD_ONLY_FOR_SCRAP", "disposalMethod belongs to SCRAP only");
        }
        return type;
    }

    private List<ReturnSerial> choose(CommandRunner.Ctx ctx, ReturnReceiptLine rl, BigDecimal qty, List<String> wanted) {
        List<ReturnSerial> open = serials.findByTenantIdAndReceiptLineIdOrderById(ctx.tenantId(), rl.getId()).stream().filter(s -> s.getDispositionId() == null).toList();
        if (open.isEmpty()) {
            if (!wanted.isEmpty()) {
                throw new ApiException.BusinessRule("ITEM_NOT_SERIAL_CONTROLLED", "serialNumbers: these goods have none");
            }
            return List.of();
        }
        if (wanted.isEmpty() && qty.compareTo(BigDecimal.valueOf(open.size())) == 0) {
            return open;
        }
        List<ReturnSerial> chosen = open.stream().filter(s -> wanted.contains(s.getSerialNumber())).toList();
        if (chosen.size() != wanted.size() || qty.compareTo(BigDecimal.valueOf(chosen.size())) != 0) {
            throw new ApiException.BusinessRule("SERIALS_REQUIRED", "serialNumbers: name the " + OrderJournal.plain(qty) + " you grade, out of "
                    + open.stream().map(ReturnSerial::getSerialNumber).limit(20).toList());
        }
        return chosen;
    }

    private ReturnDisposition disposition(CommandRunner.Ctx ctx, ReturnAuthorization a, ReturnReceiptLine rl, ReturnInspection i, ReturnDisposition.Type type,
                                          String method, String evidence, List<ReturnSerial> sn) {
        ReturnDisposition d = new ReturnDisposition(ctx.tenantId(), rl.getId(), i.getId(), OrderJournal.bytes(UUID.randomUUID()), type, i.getQuantity(),
                trim(method) == null ? null : method.trim().toUpperCase(Locale.ROOT), type == ReturnDisposition.Type.SCRAP ? trim(evidence) : null);
        d.setStatus(ReturnDisposition.Status.SENDING);
        ledger.open(ctx, d);
        dispositions.saveAndFlush(d);
        for (ReturnSerial s : sn) {
            s.setDispositionId(d.getId());
            s.touch(ctx.who(), ctx.now());
            serials.save(s);
        }
        command(ctx, a, rl, d.getId(), type == ReturnDisposition.Type.SCRAP ? ReturnCommand.Operation.SCRAP : ReturnCommand.Operation.REGRADE, i.getQuantity());
        return d;
    }

    // ------------------------------------------------------------------ 4 the refund

    /** Everything that arrived together is graded: work out its refund, once. */
    private void settleReceipt(CommandRunner.Ctx ctx, ReturnAuthorization a, ReturnReceipt r) {
        if (r.getStatus() != ReturnReceipt.Status.RECEIVED || !ledger.fullyGraded(r)) {
            return;
        }
        String t = ctx.tenantId();
        r.setStatus(ReturnReceipt.Status.GRADED);
        r.touch(ctx.who(), ctx.now());
        receipts.saveAndFlush(r);
        Map<Long, BigDecimal> back = new LinkedHashMap<>();
        for (ReturnReceiptLine rl : receiptLines.findByTenantIdAndReceiptIdOrderById(t, r.getId())) {
            if (rl.getStatus() != ReturnReceiptLine.Status.WITHDRAWN) {
                back.merge(rl.getLineId(), rl.getReceivedQty(), BigDecimal::add);
            }
        }
        OrderHeader o = orders.findByTenantIdAndId(t, a.getOrderId()).orElseThrow();
        Map<Long, Returnable> byLine = new HashMap<>();
        returnable(o).forEach(x -> byLine.put(x.line().getId(), x));
        int decimals = ReturnMath.decimals(a.getCurrencyCode());
        Map<ReturnLine, ReturnMath.Refund> parts = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map.Entry<Long, BigDecimal> e : back.entrySet()) {
            ReturnLine l = lines.findByTenantIdAndId(t, e.getKey()).orElseThrow();
            Returnable x = byLine.get(l.getOrderLineId());
            ReturnMath.Refund m = ReturnMath.refund(x.money(), x.ordered(), refunds.refundedQty(t, l.getOrderLineId()), e.getValue(),
                    ReturnRequests.REASONS.getOrDefault(l.getReasonCode(), false), a.getRestockingFeePct(), decimals);
            parts.put(l, m);
            total = total.add(m.total());
        }
        if (total.signum() <= 0) { // goods that cost nothing: there is nothing to pay back
            return;
        }
        RefundRequest f = new RefundRequest(t, a.getId(), OrderJournal.bytes(UUID.randomUUID()), numbers.next("RF"), r.getId(), a.getCurrencyCode(), total);
        f.setAmount(total);
        f.setStatus(RefundRequest.Status.PROPOSED);
        ledger.open(ctx, f);
        refunds.saveAndFlush(f);
        parts.forEach((l, m) -> {
            RefundLine x = new RefundLine(t, f.getId(), l.getId(), back.get(l.getId()), m.goods(), m.tax(), m.freight(), m.fee());
            ledger.open(ctx, x);
            refundLines.save(x);
        });
        ledger.record(ctx, a, a.getStatus(), "RefundProposed", BusinessAudit.Operation.UPDATE, "refund.propose", null, null,
                Map.of("refundNumber", f.getRefundNumber(), "amount", OrderJournal.plain(total), "currencyCode", f.getCurrency(), "receiptNumber", r.getReceiptNumber()));
    }

    public Long payRefund(String tenant, String refundNumber, RefundBody raw) {
        RefundBody b = raw == null ? new RefundBody(null, null) : check.valid(raw);
        return runner.decide(tenant, Permission.REFUND_APPROVE, refundNumber, b, ctx -> {
            RefundRequest[] hold = new RefundRequest[1];
            ReturnAuthorization a = proposed(ctx, refundNumber, hold);
            RefundRequest f = hold[0];
            BigDecimal amount = b.amount() == null ? f.getCalculatedAmount() : b.amount();
            if (amount.compareTo(f.getCalculatedAmount()) > 0) {
                throw new ApiException.BusinessRule("REFUND_TOO_HIGH", "amount: at most " + OrderJournal.plain(f.getCalculatedAmount()) + " " + f.getCurrency());
            }
            if (amount.stripTrailingZeros().scale() > ReturnMath.decimals(f.getCurrency())) {
                throw new ApiException.BusinessRule("INVALID_AMOUNT", "amount: " + f.getCurrency() + " has " + ReturnMath.decimals(f.getCurrency()) + " decimals");
            }
            if (amount.compareTo(f.getCalculatedAmount()) < 0 && trim(b.comment()) == null) {
                throw new ApiException.BusinessRule("COMMENT_REQUIRED", "comment: say why the customer gets less than worked out");
            }
            PaymentProvider.Answer p = payments.refund(OrderJournal.uuid(f.getRefundUuid()), a.getOrderNumber(), amount, f.getCurrency());
            f.setAmount(amount);
            f.setPaymentRef(p.reference());
            decideRefund(ctx, f, RefundRequest.Status.PAID, trim(b.comment()));
            RefundResult x = new RefundResult(ctx.tenantId(), f.getId(), OrderJournal.bytes(UUID.randomUUID()), p.reference(), p.result(), ctx.now());
            ledger.open(ctx, x);
            refundResults.save(x);
            ledger.record(ctx, a, a.getStatus(), "RefundPaid", BusinessAudit.Operation.APPROVE, "refund.pay", null, trim(b.comment()),
                    Map.of("refundNumber", f.getRefundNumber(), "amount", OrderJournal.plain(amount), "calculated", OrderJournal.plain(f.getCalculatedAmount()),
                            "currencyCode", f.getCurrency(), "paymentReference", p.reference()));
            ledger.progress(ctx, a);
            return a.getId();
        });
    }

    public Long rejectRefund(String tenant, String refundNumber, ReasonBody raw) {
        ReasonBody b = check.valid(raw);
        return runner.decide(tenant, Permission.REFUND_APPROVE, refundNumber, b, ctx -> {
            RefundRequest[] hold = new RefundRequest[1];
            ReturnAuthorization a = proposed(ctx, refundNumber, hold);
            RefundRequest f = hold[0];
            f.setAmount(BigDecimal.ZERO);
            decideRefund(ctx, f, RefundRequest.Status.REJECTED, trim(b.comment()));
            ledger.record(ctx, a, a.getStatus(), "RefundRejected", BusinessAudit.Operation.REJECT, "refund.reject", null, trim(b.comment()),
                    Map.of("refundNumber", f.getRefundNumber(), "calculated", OrderJournal.plain(f.getCalculatedAmount()), "currencyCode", f.getCurrency()));
            ledger.progress(ctx, a);
            return a.getId();
        });
    }

    private ReturnAuthorization proposed(CommandRunner.Ctx ctx, String refundNumber, RefundRequest[] out) {
        List<Object[]> k = refunds.keys(ctx.tenantId(), refundNumber);
        if (k.isEmpty()) {
            throw new ApiException.NotFound("Refund", refundNumber);
        }
        Long returnId = (Long) k.getFirst()[1];
        ReturnAuthorization a = ledger.lock(returnId, returns.orderIdOf(returnId));
        RefundRequest f = refunds.findByTenantIdAndId(ctx.tenantId(), (Long) k.getFirst()[0]).orElseThrow();
        if (f.getStatus() != RefundRequest.Status.PROPOSED) {
            throw new ApiException.Conflict("REFUND_DECIDED", "Refund " + refundNumber + " is already " + f.getStatus());
        }
        if (ctx.actor().wrote(a.getCreatedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES", "You asked for this return; somebody else must decide about its refund");
        }
        out[0] = f;
        return a;
    }

    private void decideRefund(CommandRunner.Ctx ctx, RefundRequest f, RefundRequest.Status s, String comment) {
        f.setStatus(s);
        f.setDecidedBy(ctx.who());
        f.setDecidedAt(ctx.now());
        f.setComment(comment);
        f.touch(ctx.who(), ctx.now());
        refunds.saveAndFlush(f);
    }

    // ------------------------------------------------------------------ helpers

    private ReturnReceiptLine receiptLine(CommandRunner.Ctx ctx, ReturnAuthorization a, Long id, ReturnReceiptLine.Status wanted, String code, String rule) {
        ReturnReceiptLine rl = receiptLines.findByTenantIdAndId(ctx.tenantId(), id).orElse(null);
        if (rl == null || !ledger.receipt(rl).getAuthorizationId().equals(a.getId())) {
            throw new ApiException.NotFound("Arrival of return " + a.getRmaNumber(), id);
        }
        if (wanted != null && rl.getStatus() != wanted) {
            throw new ApiException.Conflict(code, "Arrival #" + id + " is " + rl.getStatus() + ": " + rule);
        }
        return rl;
    }

    private void command(CommandRunner.Ctx ctx, ReturnAuthorization a, ReturnReceiptLine rl, Long dispositionId, ReturnCommand.Operation op, BigDecimal qty) {
        ReturnCommand c = new ReturnCommand(ctx.tenantId(), a.getId(), rl.getId(), dispositionId, OrderJournal.bytes(UUID.randomUUID()), "INVENTORY", op, qty,
                ctx.who().length() > 255 ? ctx.who().substring(0, 255) : ctx.who(), ctx.now());
        c.setStatus(ReturnCommand.Status.PENDING);
        c.setAttempts(0);
        // the request that wrote it sends it at once; the background job takes over one retry interval later
        c.setNextAttemptAt(ctx.now().plus(config.firstRetry()));
        ledger.open(ctx, c);
        commands.saveAndFlush(c);
    }

    private void replaceFailed(CommandRunner.Ctx ctx, ReturnAuthorization a, ReturnReceiptLine rl, Long dispositionId) {
        for (Long id : commands.idsOf(a.getId(), ReturnCommand.Status.FAILED)) {
            ReturnCommand c = commands.lockById(id);
            if (c.getReceiptLineId().equals(rl.getId()) && Objects.equals(c.getDispositionId(), dispositionId)) {
                c.setStatus(ReturnCommand.Status.REPLACED);
                c.touch(ctx.who(), ctx.now());
                commands.saveAndFlush(c);
            }
        }
    }

    private static List<String> clean(List<String> sn) {
        if (sn == null) {
            return List.of();
        }
        List<String> out = sn.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (new HashSet<>(out).size() != out.size()) {
            throw new ApiException.BusinessRule("DUPLICATE_SERIAL", "serialNumbers: a serial number is listed twice");
        }
        return out;
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
