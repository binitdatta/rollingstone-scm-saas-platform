package com.rollingstone.scm.purchaseorder.ui;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.ConstraintViolationException;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.purchaseorder.common.error.ApiException;
import com.rollingstone.scm.purchaseorder.common.security.Actor;
import com.rollingstone.scm.purchaseorder.common.security.CurrentActor;
import com.rollingstone.scm.purchaseorder.engine.CommandRunner;
import com.rollingstone.scm.purchaseorder.engine.OrderControlService;
import com.rollingstone.scm.purchaseorder.engine.OrderQueries;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.AckBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.AckLineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.CancellationBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ChangeBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ChangeLineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.HoldBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.LineBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ReceiptBody;
import com.rollingstone.scm.purchaseorder.engine.OrderRequests.ResolveBody;
import com.rollingstone.scm.purchaseorder.engine.OrderService;
import com.rollingstone.scm.purchaseorder.engine.ReceiptService;
import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.PurchaseOrderType;
import com.rollingstone.scm.purchaseorder.tenant.TenantContext;
import com.rollingstone.scm.purchaseorder.ui.UiSupport.Flash;

/**
 * Order pages: the list, a new-order form, one order with every action its state allows, what waits for my approval,
 * expected receipts, cancellation requests and discrepancies. Every button calls the same service as the REST API.
 */
@Controller
public class OrderUiController {

    private static final int FORM_LINES = 4;

    private final PurchasingUiController setup;
    private final OrderQueries queries;
    private final OrderService orders;
    private final OrderControlService control;
    private final ReceiptService receipts;
    private final PurchaseOrderType.Repository types;
    private final CurrentActor currentActor;

    public OrderUiController(PurchasingUiController setup, OrderQueries queries, OrderService orders, OrderControlService control,
                             ReceiptService receipts, PurchaseOrderType.Repository types,
                             CurrentActor currentActor) {
        this.setup = setup;
        this.queries = queries;
        this.orders = orders;
        this.control = control;
        this.receipts = receipts;
        this.types = types;
        this.currentActor = currentActor;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(PurchasingUiController.SCOPE);
    }

    // ------------------------------------------------------------------ lists

    @GetMapping("/ui/orders")
    public String list(@RequestParam(required = false) String status, @RequestParam(required = false) String supplier,
                       @RequestParam(required = false) String item, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.list(tenant, status, supplier, null, item, q, page, 25));
        model.addAttribute("item", item);
        model.addAttribute("status", status);
        model.addAttribute("supplier", supplier);
        model.addAttribute("q", q);
        model.addAttribute("statuses", com.rollingstone.scm.purchaseorder.order.PurchaseOrder.Status.values());
        return "ui/orders";
    }

    @GetMapping("/ui/orders/awaiting-approval")
    public String awaiting(HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("rows", queries.awaitingMyApproval(tenant));
        return "ui/awaiting";
    }

    @GetMapping("/ui/expected-receipts")
    public String expected(@RequestParam(required = false) String facility, @RequestParam(required = false) String item,
                           @RequestParam(required = false) String from,
                           @RequestParam(required = false) String to, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("facility", facility);
        model.addAttribute("item", item);
        model.addAttribute("from", from);
        model.addAttribute("to", to);
        try {
            model.addAttribute("page", queries.expected(tenant, facility, item, date(from), date(to), page, 25));
        } catch (ApiException e) {
            model.addAttribute("flash", Flash.error(e.getMessage() + " [" + e.errorCode() + "]"));
            model.addAttribute("page", queries.expected(tenant, facility, item, null, null, page, 25));
        }
        return "ui/expected";
    }

    @GetMapping("/ui/cancellation-requests")
    public String cancellations(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, HttpSession session,
                                Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("status", status);
        model.addAttribute("page", queries.cancellations(tenant, status, page, 25));
        return "ui/cancellations";
    }

    @GetMapping("/ui/discrepancies")
    public String discrepancies(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, HttpSession session,
                                Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("status", status);
        model.addAttribute("page", queries.discrepancies(tenant, status, page, 25));
        return "ui/discrepancies";
    }

    // ------------------------------------------------------------------ new order

    @GetMapping("/ui/orders/new")
    public String newForm(HttpSession session, Model model) {
        setup.scope(session, model);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        model.addAttribute("types", types.findByTenantIdAndLifecycleStatus(s.tenantId(), GovernedEntity.Lifecycle.ACTIVE).stream()
                .map(PurchaseOrderType::getCode).sorted().toList());
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("formLines", FORM_LINES);
        if (!model.containsAttribute("values")) {
            model.addAttribute("values", Map.of());
        }
        return "ui/order-form";
    }

    @PostMapping("/ui/orders")
    public String create(@RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        try {
            List<LineBody> lines = new ArrayList<>();
            for (int i = 1; i <= FORM_LINES; i++) {
                String item = form.getFirst("item" + i);
                if (blank(item)) {
                    continue;
                }
                lines.add(new LineBody(i, item.trim(), text(form.getFirst("sku" + i)), null, decimal(form.getFirst("qty" + i), "line " + i + " quantity"),
                        text(form.getFirst("uom" + i)), optionalDecimal(form.getFirst("price" + i), "line " + i + " price"), null, null, null,
                        text(form.getFirst("facility" + i)), date(form.getFirst("delivery" + i))));
            }
            OrderBody body = new OrderBody(text(form.getFirst("poNumber")), text(form.getFirst("orderTypeCode")), text(form.getFirst("organizationCode")),
                    text(form.getFirst("legalEntityCode")), text(form.getFirst("supplierCode")), text(form.getFirst("supplierSiteCode")),
                    text(form.getFirst("currencyCode")), text(form.getFirst("paymentTermCode")), text(form.getFirst("incotermCode")),
                    date(form.getFirst("orderDate")), lines, null, null);
            CommandRunner.Result r = orders.create(tenant(session), body, form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.byId(tenant(session), r.id());
            redirect.addFlashAttribute("flash", Flash.success("Purchase order " + v.get("poNumber")
                    + (r.replayed() ? " was already created by this form (idempotent replay)" : " created as DRAFT, total " + v.get("grandTotal") + " "
                    + v.get("currencyCode"))));
            return "redirect:/ui/orders/" + v.get("poNumber");
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, "/ui/orders/new");
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:/ui/orders/new";
        }
    }

    // ------------------------------------------------------------------ one order

    @GetMapping("/ui/orders/{number}")
    public String detail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        Map<String, Object> o = queries.get(tenant, number);
        model.addAttribute("o", o);
        // four eyes: the buyer and the submitter are not offered the approve / reject buttons (the service refuses them anyway)
        Actor a = currentActor.get();
        model.addAttribute("mine", a.wrote((String) o.get("buyer")) || a.wrote((String) o.get("submittedBy")));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("receiptId", UUID.randomUUID().toString());
        model.addAttribute("holdTypes", OrderControlService.HoldType.values());
        return "ui/order";
    }

    @GetMapping("/ui/orders/{number}/revisions/{revision}")
    public String revision(@PathVariable String number, @PathVariable int revision, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("r", queries.revision(tenant, number, revision));
        return "ui/revision";
    }

    @PostMapping("/ui/orders/{number}/{action:submit|approve|reject|issue|cancel|close}")
    public String transition(@PathVariable String number, @PathVariable String action, @RequestParam(required = false) String comment,
                             @RequestParam(required = false) String back, HttpSession session, RedirectAttributes redirect) {
        String c = blank(comment) ? null : comment.trim();
        String target = back != null && back.startsWith("/ui/") && !back.startsWith("//") ? back : "/ui/orders/" + number;
        return command(redirect, target, () -> {
            String t = tenant(session);
            long id = switch (action) {
                case "submit" -> orders.submit(t, number, c);
                case "approve" -> orders.approve(t, number, c);
                case "reject" -> orders.reject(t, number, c);
                case "issue" -> orders.issue(t, number, c);
                case "cancel" -> orders.cancel(t, number, c);
                default -> orders.close(t, number, c);
            };
            return number + ": " + action + " done - now " + queries.byId(t, id).get("status");
        });
    }

    @PostMapping("/ui/orders/{number}/acknowledge")
    public String acknowledge(@PathVariable String number, @RequestParam String ackReference, @RequestParam String status,
                              @RequestParam(required = false) String lineNumber, @RequestParam(required = false) String acceptedQty,
                              @RequestParam(required = false) String deliveryDate, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            List<AckLineBody> lines = blank(lineNumber) ? null : List.of(new AckLineBody(integer(lineNumber, "line"),
                    decimal(acceptedQty, "accepted quantity"), null, null, date(deliveryDate), null));
            orders.acknowledge(tenant(session), number, new AckBody(text(ackReference), status, null, lines), "UI");
            return number + ": acknowledgment " + ackReference.trim() + " (" + status + ") recorded";
        });
    }

    @PostMapping("/ui/orders/{number}/changes")
    public String change(@PathVariable String number, @RequestParam String lineNumber, @RequestParam(required = false) String quantity,
                         @RequestParam(required = false) String unitPrice, @RequestParam(required = false) String deliveryDate,
                         @RequestParam String reasonCode, @RequestParam(required = false) String comment, HttpSession session,
                         RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            ChangeLineBody l = new ChangeLineBody(integer(lineNumber, "line"), optionalDecimal(quantity, "quantity"), optionalDecimal(unitPrice, "price"),
                    null, date(deliveryDate));
            long id = orders.change(tenant(session), number, new ChangeBody(text(reasonCode), text(comment), List.of(l), null));
            Map<String, Object> v = queries.byId(tenant(session), id);
            return number + ": changed - revision " + v.get("revision") + ", now " + v.get("status");
        });
    }

    @PostMapping("/ui/orders/{number}/receipts")
    public String receive(@PathVariable String number, @RequestParam String receiptId, @RequestParam String lineNumber,
                          @RequestParam String quantity, @RequestParam String uomCode, @RequestParam(defaultValue = "RECEIPT") String movementType,
                          @RequestParam(required = false) String damagedQty, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            UUID id;
            try {
                id = UUID.fromString(receiptId);
            } catch (IllegalArgumentException e) {
                throw new ApiException.BadRequest("INVALID_PARAMETER", "receiptId is not a UUID");
            }
            ReceiptBody b = new ReceiptBody(id, "L" + lineNumber.trim(), integer(lineNumber, "line"), null, movementType,
                    decimal(quantity, "quantity"), text(uomCode), null, optionalDecimal(damagedQty, "damaged quantity"));
            CommandRunner.Result r = receipts.record(tenant(session), number, b, null, "UI");
            String now = (String) queries.get(tenant(session), number).get("status");
            return r.replayed() ? "This receipt was already recorded (same receipt id): counted once" : number + ": " + movementType + " of "
                    + quantity.trim() + " " + uomCode.trim() + " on line " + lineNumber.trim() + " recorded - order now " + now;
        });
    }

    @PostMapping("/ui/orders/{number}/cancellation-requests")
    public String requestCancellation(@PathVariable String number, @RequestParam String formKey, @RequestParam String lineNumber,
                                      @RequestParam String quantity, @RequestParam String reasonCode, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            CommandRunner.Result r = control.requestCancellation(tenant(session), number,
                    new CancellationBody(integer(lineNumber, "line"), decimal(quantity, "quantity"), text(reasonCode)), formKey, "UI");
            return r.replayed() ? "This request was already sent by this form" : number + ": cancellation of " + quantity.trim() + " on line "
                    + lineNumber.trim() + " requested; a procurement manager decides it";
        });
    }

    @PostMapping("/ui/orders/{number}/holds")
    public String hold(@PathVariable String number, @RequestParam String holdType, @RequestParam String reasonCode, HttpSession session,
                       RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            control.placeHold(tenant(session), number, new HoldBody(holdType, text(reasonCode)));
            return number + ": " + holdType + " hold placed";
        });
    }

    @PostMapping("/ui/orders/{number}/holds/{holdId}/release")
    public String release(@PathVariable String number, @PathVariable long holdId, @RequestParam(required = false) String comment,
                          HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            control.releaseHold(tenant(session), number, holdId, blank(comment) ? null : comment.trim());
            return number + ": hold " + holdId + " released";
        });
    }

    @PostMapping("/ui/cancellation-requests/{requestNumber}/{action:approve|reject}")
    public String decideCancellation(@PathVariable String requestNumber, @PathVariable String action, @RequestParam(required = false) String comment,
                                     HttpSession session, RedirectAttributes redirect) {
        String c = blank(comment) ? null : comment.trim();
        return command(redirect, "/ui/cancellation-requests", () -> {
            if (action.equals("approve")) {
                control.approveCancellation(tenant(session), requestNumber, c);
                return "Cancellation " + requestNumber + " approved and applied";
            }
            control.rejectCancellation(tenant(session), requestNumber, c);
            return "Cancellation " + requestNumber + " rejected";
        });
    }

    @PostMapping("/ui/discrepancies/{id}/resolve")
    public String resolve(@PathVariable long id, @RequestParam String resolution, @RequestParam(required = false) String note,
                          HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/discrepancies", () -> {
            control.resolveDiscrepancy(tenant(session), id, new ResolveBody(resolution, blank(note) ? null : note.trim()));
            return "Discrepancy " + id + " is now " + resolution;
        });
    }

    // ------------------------------------------------------------------ helpers

    private interface Command {
        String run();
    }

    private static String command(RedirectAttributes redirect, String target, Command command) {
        try {
            redirect.addFlashAttribute("flash", Flash.success(command.run()));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
        }
        return "redirect:" + target;
    }

    private static String violations(ConstraintViolationException e) {
        return "Please correct: " + String.join("; ", e.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().toList()) + " [VALIDATION_FAILED]";
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String text(String s) {
        return blank(s) ? null : s.trim();
    }

    private static LocalDate date(String s) {
        if (blank(s)) {
            return null;
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (DateTimeParseException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", "'" + s + "' is not a date (yyyy-mm-dd)");
        }
    }

    private static BigDecimal decimal(String s, String name) {
        if (blank(s)) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", name + " is required");
        }
        return optionalDecimal(s, name);
    }

    private static BigDecimal optionalDecimal(String s, String name) {
        if (blank(s)) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", name + ": '" + s + "' is not a number");
        }
    }

    private static int integer(String s, String name) {
        if (blank(s)) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", name + " is required");
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", name + ": '" + s + "' is not a whole number");
        }
    }
}
