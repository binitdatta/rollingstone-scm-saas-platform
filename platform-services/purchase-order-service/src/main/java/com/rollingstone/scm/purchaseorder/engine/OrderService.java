package com.rollingstone.scm.purchaseorder.engine;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.rollingstone.scm.purchaseorder.change.BusinessAudit;
import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.common.json.JsonSupport;
import com.rollingstone.scm.purchaseorder.common.security.Permission;
import com.rollingstone.scm.purchaseorder.common.web.ETags;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.AckBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.AckLineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ChangeBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ChangeLineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.LineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.PurchaseOrderType;
import com.rollingstone.scm.purchaseorder.order.DeliverySchedule;
import com.rollingstone.scm.purchaseorder.order.PoAcknowledgment;
import com.rollingstone.scm.purchaseorder.order.PoAcknowledgmentLine;
import com.rollingstone.scm.purchaseorder.order.PoApproval;
import com.rollingstone.scm.purchaseorder.order.PoCancellation;
import com.rollingstone.scm.purchaseorder.order.PoReceiptDiscrepancy;
import com.rollingstone.scm.purchaseorder.order.PoReceiptEvent;
import com.rollingstone.scm.purchaseorder.order.PoRevision;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrder.Status;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderAddress;
import com.rollingstone.scm.purchaseorder.order.PurchaseOrderLine;
import com.rollingstone.scm.purchaseorder.remote.RemoteServices;

/**
 * The life of an order:
 * <pre>
 * DRAFT --submit--> PENDING_APPROVAL --approve (all stages)--> APPROVED --issue--> ISSUED --acknowledge--> ACKNOWLEDGED
 *   ^                 |  (type without approval: straight to APPROVED)              |                       |
 *   +----reject-------+                                                             +--receipts--> PARTIALLY_RECEIVED --> RECEIVED --close--> CLOSED
 * APPROVED / ISSUED / ACKNOWLEDGED --change--> new revision, PENDING_APPROVAL (or APPROVED) again, then issue again
 * anything before the first receipt --cancel--> CANCELLED;  PARTIALLY_RECEIVED within tolerance --close--> CLOSED
 * </pre>
 * Approval: stage 1 by procurement-buyer or -manager, stage 2 (grand total above the type's threshold) by a
 * procurement-manager. Nobody approves an order they bought or submitted, nor both stages.
 */
@Service
public class OrderService {

    private final CommandRunner runner;
    private final OrderJournal journal;
    private final OrderBuilder builder;
    private final OrderViews views;
    private final RemoteServices remote;
    private final Numbers numbers;
    private final JsonSupport json;
    private final PurchaseOrder.Repository orders;
    private final PurchaseOrderType.Repository types;
    private final PurchaseOrderLine.Repository lines;
    private final DeliverySchedule.Repository schedules;
    private final PurchaseOrderAddress.Repository addresses;
    private final PoApproval.Repository approvals;
    private final PoRevision.Repository revisions;
    private final PoAcknowledgment.Repository acks;
    private final PoAcknowledgmentLine.Repository ackLines;
    private final PoCancellation.Repository cancellations;
    private final PoReceiptEvent.Repository receipts;
    private final PoReceiptDiscrepancy.Repository discrepancies;

    public OrderService(CommandRunner runner, OrderJournal journal, OrderBuilder builder, OrderViews views, RemoteServices remote, Numbers numbers,
                        JsonSupport json, PurchaseOrder.Repository orders, PurchaseOrderType.Repository types, PurchaseOrderLine.Repository lines,
                        DeliverySchedule.Repository schedules, PurchaseOrderAddress.Repository addresses, PoApproval.Repository approvals,
                        PoRevision.Repository revisions, PoAcknowledgment.Repository acks, PoAcknowledgmentLine.Repository ackLines,
                        PoCancellation.Repository cancellations, PoReceiptEvent.Repository receipts,
                        PoReceiptDiscrepancy.Repository discrepancies) {
        this.runner = runner;
        this.journal = journal;
        this.builder = builder;
        this.views = views;
        this.remote = remote;
        this.numbers = numbers;
        this.json = json;
        this.orders = orders;
        this.types = types;
        this.lines = lines;
        this.schedules = schedules;
        this.addresses = addresses;
        this.approvals = approvals;
        this.revisions = revisions;
        this.acks = acks;
        this.ackLines = ackLines;
        this.cancellations = cancellations;
        this.receipts = receipts;
        this.discrepancies = discrepancies;
    }

    // ------------------------------------------------------------------ create and edit

    /** A new DRAFT order (Idempotency-Key: a retry returns the same order). The caller is its buyer. */
    public CommandRunner.Result create(String tenant, OrderBody b, String key, String source) {
        return runner.run(tenant, Permission.BUY, "po.create", key, source, b.poNumber(), b, ctx -> {
            String number = b.poNumber() == null ? numbers.next("PO") : b.poNumber().trim().toUpperCase(Locale.ROOT);
            if (orders.existsByTenantIdAndPoNumber(ctx.tenantId(), number)) {
                throw new ApiException.Conflict("PO_NUMBER_EXISTS", "There is already a purchase order " + number);
            }
            OrderBuilder.Draft d = builder.check(ctx, b);
            PurchaseOrder po = new PurchaseOrder(ctx.tenantId(), number);
            builder.applyHeader(po, d.header());
            po.setBuyerSubject(OrderJournal.cut(ctx.who(), 200));
            po.setStatus(Status.DRAFT);
            po.setRevisionNumber(1);
            po.setSubtotal(BigDecimal.ZERO);
            po.setTaxTotal(BigDecimal.ZERO);
            po.setChargeTotal(BigDecimal.ZERO);
            po.setDiscountTotal(BigDecimal.ZERO);
            po.setGrandTotal(BigDecimal.ZERO);
            po.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            orders.saveAndFlush(po);
            journal.opened(ctx, po);
            builder.write(ctx, po, d);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderCreated", BusinessAudit.Operation.CREATE, "orders.created", null, null);
            return po.getId();
        });
    }

    /** Replaces the whole content of a DRAFT (If-Match: the version you read). */
    public long update(String tenant, String number, String ifMatch, OrderBody b) {
        long expected = ETags.requireVersion(ifMatch);
        return runner.decide(tenant, Permission.BUY, number, b, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            ETags.check("Purchase order " + po.getPoNumber(), expected, po.version());
            OrderJournal.require(po, "editing", Status.DRAFT);
            if (b.poNumber() != null && !b.poNumber().trim().equalsIgnoreCase(po.getPoNumber())) {
                throw new ApiException.BusinessRule("PO_NUMBER_IMMUTABLE", "The number of a purchase order never changes");
            }
            OrderBuilder.Draft d = builder.check(ctx, b);
            builder.clear(po);
            builder.applyHeader(po, d.header());
            builder.write(ctx, po, d);
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderUpdated", BusinessAudit.Operation.UPDATE, "orders.updated", null, null);
            return po.getId();
        });
    }

    // ------------------------------------------------------------------ submit and approve

    /** DRAFT -> PENDING_APPROVAL (or APPROVED for types without approval), after the supplier and sourcing checks. */
    public long submit(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.BUY, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "submitting", Status.DRAFT);
            journal.requireNoHold(po, "submit it");
            checkOrderable(ctx, po);
            if (!approvals.findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(ctx.tenantId(), po.getId(), po.getRevisionNumber()).isEmpty()) {
                po.setRevisionNumber(po.getRevisionNumber() + 1);
            }
            startApproval(ctx, po, "SUBMITTED", "PurchaseOrderSubmitted", comment, Map.of());
            return po.getId();
        });
    }

    /** Creates the approval stages of the current revision and moves the order on; or approves it when the type needs none. */
    private void startApproval(CommandRunner.Ctx ctx, PurchaseOrder po, String reason, String event, String comment, Map<String, Object> extra) {
        PurchaseOrderType type = types.findById(po.getOrderTypeId()).orElseThrow();
        po.setSubmittedBy(OrderJournal.cut(ctx.who(), 255));
        Map<String, Object> data = new LinkedHashMap<>(extra);
        if (!type.isRequiresApproval()) {
            journal.status(ctx, po, Status.APPROVED, "NO_APPROVAL_REQUIRED");
            journal.save(ctx, po);
            data.put("approvalRequired", false);
            journal.event(ctx, po, event, BusinessAudit.Operation.UPDATE, "orders.submitted", comment, data);
            return;
        }
        boolean second = type.getApprovalThreshold() != null && po.getGrandTotal().compareTo(type.getApprovalThreshold()) > 0;
        for (int stage = 1; stage <= (second ? 2 : 1); stage++) {
            PoApproval a = new PoApproval(ctx.tenantId(), po.getId(), po.getRevisionNumber(), stage);
            a.setDecision(PoApproval.Decision.PENDING);
            a.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            approvals.save(a);
        }
        journal.status(ctx, po, Status.PENDING_APPROVAL, reason);
        journal.save(ctx, po);
        data.put("approvalRequired", true);
        data.put("approvalStages", second ? 2 : 1);
        data.put("approvalThreshold", OrderRules.plain(type.getApprovalThreshold()));
        journal.event(ctx, po, event, BusinessAudit.Operation.UPDATE, "orders.submitted", comment, data);
    }

    /**
     * Before an order goes to approval: the supplier may be ordered from today (QUALIFIED, contract in force), every
     * sourced item is still sourced and approved, quantities respect its minimum and multiple, no delivery is in the past.
     */
    private void checkOrderable(CommandRunner.Ctx ctx, PurchaseOrder po) {
        RemoteServices.SupplierInfo s = remote.supplier(ctx.tenantId(), po.getSupplierRef(), "supplierCode");
        if (!s.canOrder()) {
            throw new ApiException.BusinessRule("SUPPLIER_CANNOT_ORDER", "Supplier " + po.getSupplierRef() + " cannot be ordered from today: "
                    + (s.whyNot().isEmpty() ? "supplier-service says so" : String.join("; ", s.whyNot())));
        }
        LocalDate today = LocalDate.ofInstant(ctx.now(), ZoneOffset.UTC);
        List<String> problems = new ArrayList<>();
        for (PurchaseOrderLine l : lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId())) {
            String at = "line " + l.getLineNumber() + ": ";
            if (s.known() && l.getSupplierItemRef() != null) {
                RemoteServices.SourcedItem src = s.sourcesOf(l.getItemRef()).stream()
                        .filter(x -> x.supplierSku().equals(l.getSupplierItemRef())).findFirst().orElse(null);
                if (src == null) {
                    problems.add(at + po.getSupplierRef() + " no longer sources " + l.getItemRef() + " as " + l.getSupplierItemRef());
                    continue;
                }
                if (!src.approved()) {
                    problems.add(at + "source " + src.supplierSku() + " is not approved");
                }
                if (src.minimumOrderQty() != null && l.getOrderedQty().compareTo(src.minimumOrderQty()) < 0) {
                    problems.add(at + OrderRules.text(l.getOrderedQty()) + " " + l.getUomCode() + " is below the minimum order of "
                            + OrderRules.text(src.minimumOrderQty()));
                }
                if (src.orderMultiple() != null && src.orderMultiple().signum() > 0
                        && l.getOrderedQty().remainder(src.orderMultiple()).signum() != 0) {
                    problems.add(at + OrderRules.text(l.getOrderedQty()) + " is not a multiple of " + OrderRules.text(src.orderMultiple()));
                }
            }
        }
        for (DeliverySchedule sc : schedules.findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(ctx.tenantId(), po.getId())) {
            if (sc.getRequestedDeliveryDate().isBefore(today)) {
                problems.add("a delivery on " + sc.getRequestedDeliveryDate() + " is in the past");
            }
        }
        if (!problems.isEmpty()) {
            throw new ApiException.BusinessRule("ORDER_NOT_ORDERABLE", "Purchase order " + po.getPoNumber() + " cannot be submitted: "
                    + String.join("; ", problems));
        }
    }

    /** Approves the next pending stage; the order is APPROVED when no stage is left. */
    public long approve(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.APPROVE, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "approval", Status.PENDING_APPROVAL);
            journal.requireNoHold(po, "approve it");
            PoApproval stage = pendingStage(ctx, po);
            decide(ctx, po, stage, PoApproval.Decision.APPROVED, comment);
            boolean more = approvals.findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(ctx.tenantId(), po.getId(), po.getRevisionNumber())
                    .stream().anyMatch(a -> a.getDecision() == PoApproval.Decision.PENDING);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("stage", stage.getStageNumber());
            if (!more) {
                journal.status(ctx, po, Status.APPROVED, "APPROVED");
            }
            journal.save(ctx, po);
            journal.event(ctx, po, more ? "PurchaseOrderApprovalRecorded" : "PurchaseOrderApproved", BusinessAudit.Operation.APPROVE,
                    more ? "orders.approval-recorded" : "orders.approved", comment, data);
            return po.getId();
        });
    }

    /** Rejects the pending stage: the order goes back to DRAFT for the buyer (a comment is required). */
    public long reject(String tenant, String number, String comment) {
        requireComment(comment, "Say why the order is rejected");
        return runner.decide(tenant, Permission.APPROVE, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "rejection", Status.PENDING_APPROVAL);
            PoApproval stage = pendingStage(ctx, po);
            decide(ctx, po, stage, PoApproval.Decision.REJECTED, comment);
            journal.status(ctx, po, Status.DRAFT, "REJECTED");
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderRejected", BusinessAudit.Operation.REJECT, "orders.rejected", comment,
                    Map.of("stage", stage.getStageNumber()));
            return po.getId();
        });
    }

    private PoApproval pendingStage(CommandRunner.Ctx ctx, PurchaseOrder po) {
        return approvals.findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(ctx.tenantId(), po.getId(), po.getRevisionNumber()).stream()
                .filter(a -> a.getDecision() == PoApproval.Decision.PENDING).findFirst()
                .orElseThrow(() -> new ApiException.Conflict("INVALID_TRANSITION", "Purchase order " + po.getPoNumber() + " has no pending approval"));
    }

    /** Four eyes: not the buyer, not the submitter; stage 2 needs a procurement manager who did not approve stage 1. */
    private void decide(CommandRunner.Ctx ctx, PurchaseOrder po, PoApproval stage, PoApproval.Decision decision, String comment) {
        if (ctx.actor().wrote(po.getBuyerSubject()) || ctx.actor().wrote(po.getSubmittedBy())) {
            throw new ApiException.Forbidden("FOUR_EYES_REQUIRED", "You bought or submitted purchase order " + po.getPoNumber()
                    + "; someone else must decide it");
        }
        if (stage.getStageNumber() > 1) {
            if (!Permission.APPROVE_HIGH_VALUE.allows(ctx.actor())) {
                throw new ApiException.Forbidden("HIGH_VALUE_APPROVER_REQUIRED", "Purchase order " + po.getPoNumber() + " is above its type's "
                        + "approval threshold; stage " + stage.getStageNumber() + " needs " + Permission.APPROVE_HIGH_VALUE.roleNames());
            }
            boolean approvedBefore = approvals.findByTenantIdAndPoIdAndRevisionNumberOrderByStageNumber(ctx.tenantId(), po.getId(),
                    po.getRevisionNumber()).stream().anyMatch(a -> a.getStageNumber() < stage.getStageNumber() && ctx.actor().wrote(a.getApproverSubject()));
            if (approvedBefore) {
                throw new ApiException.Forbidden("FOUR_EYES_REQUIRED", "You approved stage 1 of purchase order " + po.getPoNumber()
                        + "; a different procurement manager must approve stage " + stage.getStageNumber());
            }
        }
        stage.setDecision(decision);
        stage.setApproverSubject(OrderJournal.cut(ctx.who(), 200));
        stage.setDecidedAt(ctx.now());
        stage.setComments(comment);
        stage.touch(ctx.who(), ctx.now());
        approvals.save(stage);
    }

    // ------------------------------------------------------------------ issue and acknowledge

    /** APPROVED -> ISSUED: what the supplier receives is kept as an immutable revision (JSON + SHA-256). */
    public long issue(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.BUY, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "issuing", Status.APPROVED);
            journal.requireNoHold(po, "issue it");
            boolean first = revisions.findByTenantIdAndPoIdOrderByRevisionNumber(ctx.tenantId(), po.getId()).isEmpty();
            Map<String, Object> snapshot = views.detail(po);
            for (String k : List.of("approvals", "holds", "revisions", "acknowledgments", "cancellations", "receipts", "discrepancies", "history",
                    "version", "createdAt", "createdBy", "updatedAt", "updatedBy", "submittedBy", "id")) {
                snapshot.remove(k);
            }
            snapshot.put("status", Status.ISSUED.name());
            String text = json.write(snapshot);
            byte[] sha = JsonSupport.sha256(json.canonical(text));
            PoRevision r = new PoRevision(ctx.tenantId(), po.getId(), po.getRevisionNumber(), first ? "ORIGINAL" : "CHANGE",
                    OrderJournal.cut(ctx.who(), 200), ctx.now(), text, sha);
            r.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            revisions.save(r);
            journal.status(ctx, po, Status.ISSUED, first ? "ISSUED" : "REISSUED");
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderIssued", BusinessAudit.Operation.UPDATE, "orders.issued", comment,
                    Map.of("revisionSha256", java.util.HexFormat.of().formatHex(sha), "firstIssue", first));
            return po.getId();
        });
    }

    /**
     * Records the supplier's acknowledgment of the issued revision. ACCEPTED / PARTIAL move ISSUED to ACKNOWLEDGED and
     * set the confirmed delivery dates it gives; REJECTED and CHANGE_PROPOSED leave the order ISSUED for the buyer to
     * act on (change it, ask for cancellations, or cancel it).
     */
    public long acknowledge(String tenant, String number, AckBody b, String source) {
        return runner.decide(tenant, Permission.BUY, number, b, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "an acknowledgment", Status.ISSUED, Status.ACKNOWLEDGED);
            PoAcknowledgment.Status status = OrderRules.parse(PoAcknowledgment.Status.class, b.status(), "status");
            String system = source == null || source.isBlank() ? "API" : source.trim().toUpperCase(Locale.ROOT);
            if (acks.existsByTenantIdAndPoIdAndSourceSystemAndAckReference(ctx.tenantId(), po.getId(), system, b.ackReference())) {
                throw new ApiException.Conflict("ACK_ALREADY_RECORDED", "Acknowledgment " + b.ackReference() + " from " + system
                        + " is already recorded on " + po.getPoNumber());
            }
            Map<Integer, PurchaseOrderLine> byNumber = new HashMap<>();
            lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId()).forEach(l -> byNumber.put(l.getLineNumber(), l));
            List<AckLineBody> given = b.lines() == null ? List.of() : b.lines();
            if (status == PoAcknowledgment.Status.PARTIAL && given.isEmpty()) {
                throw new ApiException.BusinessRule("ACK_LINES_REQUIRED", "A PARTIAL acknowledgment says per line what is accepted");
            }
            Set<Integer> seen = new HashSet<>();
            for (AckLineBody al : given) {
                PurchaseOrderLine l = byNumber.get(al.lineNumber());
                if (l == null) {
                    throw new ApiException.BusinessRule("UNKNOWN_LINE", "lines: " + po.getPoNumber() + " has no line " + al.lineNumber());
                }
                if (!seen.add(al.lineNumber())) {
                    throw new ApiException.BusinessRule("DUPLICATE_LINE_NUMBER", "lines: line " + al.lineNumber() + " is given twice");
                }
                if (al.acceptedQty().add(OrderRules.nz(al.rejectedQty())).compareTo(l.netOrdered()) > 0) {
                    throw new ApiException.BusinessRule("ACK_QUANTITY_EXCEEDS_LINE", "line " + al.lineNumber() + ": accepted + rejected is more than the "
                            + OrderRules.text(l.netOrdered()) + " " + l.getUomCode() + " ordered");
                }
            }
            PoAcknowledgment ack = new PoAcknowledgment(ctx.tenantId(), po.getId(), po.getRevisionNumber(), b.ackReference(), status,
                    b.receivedAt() == null ? ctx.now() : b.receivedAt(), system);
            ack.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            acks.saveAndFlush(ack);
            boolean accepts = status == PoAcknowledgment.Status.ACCEPTED || status == PoAcknowledgment.Status.PARTIAL;
            for (AckLineBody al : given) {
                PurchaseOrderLine l = byNumber.get(al.lineNumber());
                PoAcknowledgmentLine x = new PoAcknowledgmentLine(ctx.tenantId(), po.getId(), ack.getId(), l.getId(), al.acceptedQty(),
                        OrderRules.nz(al.rejectedQty()), al.proposedUnitPrice(), al.proposedDeliveryDate(), al.reasonCode());
                x.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                ackLines.save(x);
                if (accepts && al.proposedDeliveryDate() != null) {
                    for (DeliverySchedule s : schedules.findByTenantIdAndPoLineIdOrderByScheduleNumber(ctx.tenantId(), l.getId())) {
                        if (s.getStatus() == DeliverySchedule.Status.OPEN || s.getStatus() == DeliverySchedule.Status.PARTIAL) {
                            s.setConfirmedDeliveryDate(al.proposedDeliveryDate());
                            s.touch(ctx.who(), ctx.now());
                        }
                    }
                }
            }
            if (accepts && po.getStatus() == Status.ISSUED) {
                journal.status(ctx, po, Status.ACKNOWLEDGED, "SUPPLIER_" + status.name());
            }
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderAcknowledged", BusinessAudit.Operation.UPDATE, "orders.acknowledged", null,
                    Map.of("ackReference", b.ackReference(), "ackStatus", status.name(), "sourceSystem", system));
            return po.getId();
        });
    }

    // ------------------------------------------------------------------ change

    /**
     * Changes an approved or issued order before anything is received: quantities (lines with one delivery),
     * prices, discounts, delivery dates, new lines. The order gets a new revision and goes through approval again;
     * an issued order must be issued again afterwards. Confirmed delivery dates of changed lines are cleared.
     */
    public long change(String tenant, String number, ChangeBody b) {
        boolean nothing = (b.lines() == null || b.lines().isEmpty()) && (b.addLines() == null || b.addLines().isEmpty());
        if (nothing) {
            throw new ApiException.BusinessRule("NOTHING_TO_CHANGE", "Give lines to change or addLines");
        }
        return runner.decide(tenant, Permission.BUY, number, b, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "a change", Status.APPROVED, Status.ISSUED, Status.ACKNOWLEDGED);
            journal.requireNoHold(po, "change it");
            Status before = po.getStatus();
            LocalDate today = LocalDate.ofInstant(ctx.now(), ZoneOffset.UTC);
            Map<Integer, PurchaseOrderLine> byNumber = new HashMap<>();
            lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId()).forEach(l -> byNumber.put(l.getLineNumber(), l));
            List<String> changed = new ArrayList<>();
            for (ChangeLineBody c : b.lines() == null ? List.<ChangeLineBody>of() : b.lines()) {
                PurchaseOrderLine l = byNumber.get(c.lineNumber());
                if (l == null) {
                    throw new ApiException.BusinessRule("UNKNOWN_LINE", "lines: " + po.getPoNumber() + " has no line " + c.lineNumber());
                }
                if (l.getStatus() == PurchaseOrderLine.Status.CANCELLED) {
                    throw new ApiException.BusinessRule("LINE_CANCELLED", "line " + c.lineNumber() + " is cancelled");
                }
                List<DeliverySchedule> sched = schedules.findByTenantIdAndPoLineIdOrderByScheduleNumber(ctx.tenantId(), l.getId());
                if (c.quantity() != null && c.quantity().compareTo(l.getOrderedQty()) != 0) {
                    if (sched.size() != 1 || l.getCancelledQty().signum() > 0) {
                        throw new ApiException.BusinessRule("CHANGE_NEEDS_SINGLE_SCHEDULE", "line " + c.lineNumber()
                                + ": the quantity of a line with several deliveries or cancellations cannot be changed; ask for a cancellation or add a line");
                    }
                    l.setOrderedQty(c.quantity());
                    sched.getFirst().setScheduledQty(c.quantity());
                }
                if (c.unitPrice() != null) {
                    l.setUnitPrice(c.unitPrice());
                }
                if (c.discountAmount() != null) {
                    l.setDiscountAmount(OrderRules.money(c.discountAmount()));
                }
                if (l.getDiscountAmount().compareTo(OrderRules.money(l.netOrdered().multiply(l.getUnitPrice()))) > 0) {
                    throw new ApiException.BusinessRule("DISCOUNT_TOO_LARGE", "line " + c.lineNumber() + ": the discount is more than quantity x price");
                }
                for (DeliverySchedule s : sched) {
                    if (c.deliveryDate() != null && s.getStatus() != DeliverySchedule.Status.CANCELLED) {
                        if (c.deliveryDate().isBefore(today)) {
                            throw new ApiException.BusinessRule("DELIVERY_DATE_IN_PAST", "line " + c.lineNumber() + ": " + c.deliveryDate() + " is in the past");
                        }
                        s.setRequestedDeliveryDate(c.deliveryDate());
                        if (s.getRequestedShipDate() != null && s.getRequestedShipDate().isAfter(c.deliveryDate())) {
                            s.setRequestedShipDate(null);
                        }
                    }
                    s.setConfirmedDeliveryDate(null);
                    s.touch(ctx.who(), ctx.now());
                }
                l.touch(ctx.who(), ctx.now());
                changed.add(String.valueOf(c.lineNumber()));
            }
            List<LineBody> add = b.addLines() == null ? List.of() : b.addLines();
            if (!add.isEmpty()) {
                PurchaseOrderType type = types.findById(po.getOrderTypeId()).orElseThrow();
                List<RemoteServices.Ref> refs = new ArrayList<>();
                add.forEach(l -> {
                    refs.add(RemoteServices.Ref.item(l.itemCode(), "addLines.itemCode"));
                    if (l.schedules() != null) {
                        l.schedules().forEach(s -> refs.add(RemoteServices.Ref.facility(s.facilityCode(), "addLines.schedules.facilityCode")));
                    }
                    refs.add(RemoteServices.Ref.facility(l.facilityCode(), "addLines.facilityCode"));
                });
                remote.requireActive(ctx.tenantId(), refs);
                OrderBuilder.Header h = new OrderBuilder.Header(type, po.getOrganizationRef(), po.getLegalEntityRef(),
                        remote.supplier(ctx.tenantId(), po.getSupplierRef(), "supplierCode"), po.getSupplierSiteRef(), po.getCurrencyCode(),
                        po.getPaymentTermCode(), po.getIncotermCode(), po.getOrderDate());
                Map<String, Long> shipTo = new HashMap<>();
                addresses.findByTenantIdAndPoIdOrderById(ctx.tenantId(), po.getId()).stream()
                        .filter(a -> a.getAddressRole() == PurchaseOrderAddress.Role.SHIP_TO).forEach(a -> shipTo.put(a.getAddressCode(), a.getId()));
                int next = byNumber.keySet().stream().max(Integer::compare).orElse(0) + 1;
                for (LineBody l : add) {
                    int n = l.lineNumber() == null ? next : l.lineNumber();
                    if (byNumber.containsKey(n)) {
                        throw new ApiException.BusinessRule("DUPLICATE_LINE_NUMBER", "addLines: line " + n + " already exists");
                    }
                    PurchaseOrderLine created = builder.writeLine(ctx, po, type, builder.line(ctx, h, l, n, shipTo.keySet()), shipTo);
                    byNumber.put(n, created);
                    next = Math.max(next, n) + 1;
                    changed.add(n + " (new)");
                }
            }
            lines.flush();
            builder.recompute(ctx, po);
            po.setRevisionNumber(po.getRevisionNumber() + 1);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("reasonCode", b.reasonCode());
            data.put("previousStatus", before.name());
            data.put("changedLines", String.join(", ", changed));
            startApproval(ctx, po, OrderJournal.cut("CHANGED:" + b.reasonCode(), 64), "PurchaseOrderChanged", b.comment(), data);
            return po.getId();
        });
    }

    // ------------------------------------------------------------------ cancel and close

    /** Cancels a whole order before anything was received (an issued one tells the supplier through the event). */
    public long cancel(String tenant, String number, String comment) {
        requireComment(comment, "Say why the order is cancelled");
        return runner.decide(tenant, Permission.BUY, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            if (po.getStatus() == Status.PARTIALLY_RECEIVED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Goods were received on " + po.getPoNumber()
                        + "; cancel the rest line by line (cancellation requests) and close the order");
            }
            OrderJournal.require(po, "cancelling", Status.DRAFT, Status.PENDING_APPROVAL, Status.APPROVED, Status.ISSUED, Status.ACKNOWLEDGED);
            Status before = po.getStatus();
            for (PurchaseOrderLine l : lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId())) {
                l.setCancelledQty(l.getOrderedQty());
                l.setStatus(PurchaseOrderLine.Status.CANCELLED);
                l.touch(ctx.who(), ctx.now());
            }
            for (DeliverySchedule s : schedules.findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(ctx.tenantId(), po.getId())) {
                s.setCancelledQty(s.getScheduledQty());
                s.setStatus(DeliverySchedule.Status.CANCELLED);
                s.touch(ctx.who(), ctx.now());
            }
            for (PoCancellation c : cancellations.findByTenantIdAndPoIdOrderById(ctx.tenantId(), po.getId())) {
                if (c.getStatus() == PoCancellation.Status.REQUESTED) {
                    c.setStatus(PoCancellation.Status.REJECTED);
                    c.touch(ctx.who(), ctx.now());
                }
            }
            lines.flush();
            builder.recompute(ctx, po);
            journal.status(ctx, po, Status.CANCELLED, "CANCELLED");
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderCancelled", BusinessAudit.Operation.UPDATE, "orders.cancelled", comment,
                    Map.of("previousStatus", before.name(), "supplierInformed", before == Status.ISSUED || before == Status.ACKNOWLEDGED));
            return po.getId();
        });
    }

    /**
     * Closes a received order. A partly received one closes only when every open line is short by no more than its
     * under-receipt tolerance; that shortage is recorded as a waived SHORTAGE discrepancy.
     */
    public long close(String tenant, String number, String comment) {
        return runner.decide(tenant, Permission.BUY, number, comment, ctx -> {
            PurchaseOrder po = journal.lock(ctx, number);
            OrderJournal.require(po, "closing", Status.RECEIVED, Status.PARTIALLY_RECEIVED);
            boolean pendingCancellation = cancellations.findByTenantIdAndPoIdOrderById(ctx.tenantId(), po.getId()).stream()
                    .anyMatch(c -> c.getStatus() == PoCancellation.Status.REQUESTED);
            if (pendingCancellation) {
                throw new ApiException.Conflict("CANCELLATION_PENDING", "A cancellation request on " + po.getPoNumber() + " waits for a decision");
            }
            List<PurchaseOrderLine> all = lines.findByTenantIdAndPoIdOrderByLineNumber(ctx.tenantId(), po.getId());
            List<String> problems = new ArrayList<>();
            for (PurchaseOrderLine l : all) {
                if (l.getStatus() == PurchaseOrderLine.Status.CANCELLED || l.openQty().signum() == 0) {
                    continue;
                }
                BigDecimal tolerance = l.netOrdered().multiply(l.getUnderReceiptPct()).divide(BigDecimal.valueOf(100));
                if (l.openQty().compareTo(tolerance) > 0) {
                    problems.add("line " + l.getLineNumber() + ": " + OrderRules.text(l.openQty()) + " of " + OrderRules.text(l.netOrdered()) + " "
                            + l.getUomCode() + " still open (tolerance " + OrderRules.text(l.getUnderReceiptPct()) + " % = "
                            + OrderRules.text(tolerance) + ")");
                }
            }
            if (!problems.isEmpty()) {
                throw new ApiException.BusinessRule("ORDER_NOT_FULLY_RECEIVED", "Purchase order " + po.getPoNumber() + " cannot be closed: "
                        + String.join("; ", problems) + ". Ask for a cancellation of the rest first");
            }
            boolean shortClosed = false;
            for (PurchaseOrderLine l : all) {
                if (l.getStatus() == PurchaseOrderLine.Status.CANCELLED) {
                    continue;
                }
                if (l.openQty().signum() > 0) {
                    PoReceiptEvent last = receipts.findByTenantIdAndPoLineIdOrderByIdDesc(ctx.tenantId(), l.getId()).stream().findFirst().orElse(null);
                    if (last != null) {
                        PoReceiptDiscrepancy d = new PoReceiptDiscrepancy(ctx.tenantId(), po.getId(), l.getId(), last.getId(),
                                PoReceiptDiscrepancy.Type.SHORTAGE, l.openQty());
                        d.setResolutionStatus(PoReceiptDiscrepancy.Resolution.WAIVED);
                        d.setResolutionNote("Closed short within the under-receipt tolerance of " + OrderRules.text(l.getUnderReceiptPct()) + " %");
                        d.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                        discrepancies.save(d);
                    }
                    shortClosed = true;
                }
                l.setStatus(PurchaseOrderLine.Status.CLOSED);
                l.touch(ctx.who(), ctx.now());
            }
            for (DeliverySchedule s : schedules.findByTenantIdAndPoIdOrderByPoLineIdAscScheduleNumberAsc(ctx.tenantId(), po.getId())) {
                if (s.getStatus() == DeliverySchedule.Status.OPEN || s.getStatus() == DeliverySchedule.Status.PARTIAL) {
                    s.setStatus(DeliverySchedule.Status.COMPLETE);
                    s.touch(ctx.who(), ctx.now());
                }
            }
            journal.status(ctx, po, Status.CLOSED, shortClosed ? "CLOSED_SHORT" : "CLOSED");
            journal.save(ctx, po);
            journal.event(ctx, po, "PurchaseOrderClosed", BusinessAudit.Operation.UPDATE, "orders.closed", comment, Map.of("closedShort", shortClosed));
            return po.getId();
        });
    }

    static void requireComment(String comment, String message) {
        if (comment == null || comment.isBlank()) {
            throw new ApiException.BusinessRule("COMMENT_REQUIRED", message);
        }
    }
}
