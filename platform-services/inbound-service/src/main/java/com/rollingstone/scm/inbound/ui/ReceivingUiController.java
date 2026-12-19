package com.rollingstone.scm.inbound.ui;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import com.rollingstone.scm.inbound.asn.AsnHeader;
import com.rollingstone.scm.inbound.common.error.ApiException;
import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.engine.AsnService;
import com.rollingstone.scm.inbound.engine.CommandRunner;
import com.rollingstone.scm.inbound.engine.InboundOrderService;
import com.rollingstone.scm.inbound.engine.InboundQueries;
import com.rollingstone.scm.inbound.engine.InboundRequests.AsnBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.AsnLineBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.InboundOrderBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.OpenReceiptBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.PutawayBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ReasonBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ReceiptLineBody;
import com.rollingstone.scm.inbound.engine.InboundRequests.ResolveBody;
import com.rollingstone.scm.inbound.engine.PutawayService;
import com.rollingstone.scm.inbound.engine.ReceiptDispatcher;
import com.rollingstone.scm.inbound.engine.ReceivingService;
import com.rollingstone.scm.inbound.model.InboundOrderType;
import com.rollingstone.scm.inbound.receiving.InboundOrder;
import com.rollingstone.scm.inbound.receiving.PutawayWork;
import com.rollingstone.scm.inbound.receiving.Receipt;
import com.rollingstone.scm.inbound.receiving.ReceiptDiscrepancy;
import com.rollingstone.scm.inbound.tenant.TenantContext;
import com.rollingstone.scm.inbound.ui.UiSupport.Flash;

/**
 * Receiving pages: ASNs, inbound orders, receipts (with what inventory and purchasing answered), putaway tasks,
 * discrepancies and the commands that failed. Every button calls the same service as the REST API, so the rules,
 * roles and audit are the same; the page only offers what the caller's role and the record's state allow.
 */
@Controller
public class ReceivingUiController {

    private static final int FORM_LINES = 4;
    private static final List<String> TRANSPORT_MODES = List.of("TRUCK", "LTL", "PARCEL", "OCEAN", "AIR", "RAIL");

    private final InboundUiController setup;
    private final InboundQueries queries;
    private final AsnService asns;
    private final InboundOrderService orders;
    private final ReceivingService receiving;
    private final PutawayService putaway;
    private final ReceiptDispatcher dispatcher;
    private final InboundOrderType.Repository types;

    public ReceivingUiController(InboundUiController setup, InboundQueries queries, AsnService asns, InboundOrderService orders,
                                 ReceivingService receiving, PutawayService putaway, ReceiptDispatcher dispatcher, InboundOrderType.Repository types) {
        this.setup = setup;
        this.queries = queries;
        this.asns = asns;
        this.orders = orders;
        this.receiving = receiving;
        this.putaway = putaway;
        this.dispatcher = dispatcher;
        this.types = types;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(InboundUiController.SCOPE);
    }

    // ------------------------------------------------------------------ ASNs

    @GetMapping("/ui/asns")
    public String asnList(@RequestParam(required = false) String status, @RequestParam(required = false) String supplier,
                          @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.asns(tenant, blank(status) ? null : status, text(supplier), null, text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("supplier", supplier);
        model.addAttribute("q", q);
        model.addAttribute("statuses", AsnHeader.Status.values());
        return "ui/asns";
    }

    @GetMapping("/ui/asns/new")
    public String asnForm(HttpSession session, Model model) {
        setup.scope(session, model);
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("formLines", FORM_LINES);
        model.addAttribute("modes", TRANSPORT_MODES);
        if (!model.containsAttribute("values")) {
            model.addAttribute("values", Map.of());
        }
        return "ui/asn-form";
    }

    @PostMapping("/ui/asns")
    public String asnCreate(@RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        try {
            List<AsnLineBody> lines = new ArrayList<>();
            for (int i = 1; i <= FORM_LINES; i++) {
                String po = form.getFirst("po" + i);
                if (blank(po)) {
                    continue;
                }
                lines.add(new AsnLineBody(po.trim(), integer(form.getFirst("poLine" + i), "line " + i + " PO line"),
                        optionalInteger(form.getFirst("schedule" + i), "line " + i + " delivery"), decimal(form.getFirst("qty" + i), "line " + i + " quantity"),
                        text(form.getFirst("uom" + i)), text(form.getFirst("lot" + i)), date(form.getFirst("expiry" + i)), null));
            }
            AsnBody body = new AsnBody(text(form.getFirst("asnNumber")), text(form.getFirst("supplierCode")), text(form.getFirst("supplierSiteCode")),
                    text(form.getFirst("facilityCode")), text(form.getFirst("carrierCode")), text(form.getFirst("shipmentReference")),
                    text(form.getFirst("transportMode")), instant(form.getFirst("shippedAt")), instant(form.getFirst("expectedArrival")), lines, null);
            CommandRunner.Result r = asns.create(tenant(session), body, form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.asnById(r.id());
            redirect.addFlashAttribute("flash", Flash.success("ASN " + v.get("asnNumber")
                    + (r.replayed() ? " was already created by this form (idempotent replay)" : " announced: checked against the live purchase orders")));
            return "redirect:/ui/asns/" + v.get("asnNumber");
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, "/ui/asns/new");
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:/ui/asns/new";
        }
    }

    @GetMapping("/ui/asns/{number}")
    public String asnDetail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("a", queries.asn(tenant, number));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("orderTypes", activeTypes(model));
        return "ui/asn";
    }

    @PostMapping("/ui/asns/{number}/arrive")
    public String asnArrive(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/asns/" + number, () -> {
            asns.arrive(tenant(session), number, text(comment));
            return "ASN " + number + " arrived: the truck is at the dock";
        });
    }

    @PostMapping("/ui/asns/{number}/cancel")
    public String asnCancel(@PathVariable String number, @RequestParam(required = false) String reasonCode, @RequestParam(required = false) String comment,
                            HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/asns/" + number, () -> {
            asns.cancel(tenant(session), number, new ReasonBody(required(reasonCode, "reason code"), text(comment)));
            return "ASN " + number + " cancelled";
        });
    }

    // ------------------------------------------------------------------ inbound orders

    @GetMapping("/ui/inbound-orders")
    public String orderList(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                            @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.orders(tenant, blank(status) ? null : status, null, text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("q", q);
        model.addAttribute("statuses", InboundOrder.Status.values());
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("orderTypes", activeTypes(model));
        return "ui/inbound-orders";
    }

    /** Plan an inbound order from an ASN or straight from a purchase order (the form is on the list and on the ASN page). */
    @PostMapping("/ui/inbound-orders")
    public String orderCreate(@RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        String back = safeBack(form.getFirst("back"), "/ui/inbound-orders");
        try {
            InboundOrderBody body = new InboundOrderBody(text(form.getFirst("orderTypeCode")), text(form.getFirst("asnNumber")),
                    text(form.getFirst("poNumber")), text(form.getFirst("facilityCode")), text(form.getFirst("inboundNumber")), null);
            CommandRunner.Result r = orders.create(tenant(session), body, form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.orderById(r.id());
            redirect.addFlashAttribute("flash", Flash.success("Inbound order " + v.get("inboundNumber")
                    + (r.replayed() ? " was already planned by this form (idempotent replay)" : " planned from " + v.get("sourceNumber"))));
            return "redirect:/ui/inbound-orders/" + v.get("inboundNumber");
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, back);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:" + back;
        }
    }

    @GetMapping("/ui/inbound-orders/{number}")
    public String orderDetail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("o", queries.order(tenant, number));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/inbound-order";
    }

    @PostMapping("/ui/inbound-orders/{number}/receipts")
    public String openReceipt(@PathVariable String number, @RequestParam(required = false) String dockCode, @RequestParam(required = false) String formKey,
                              HttpSession session, RedirectAttributes redirect) {
        try {
            CommandRunner.Result r = receiving.open(tenant(session), number, new OpenReceiptBody(text(dockCode)), formKey, "UI");
            Map<String, Object> v = queries.receiptById(r.id());
            redirect.addFlashAttribute("flash", Flash.success("Receipt " + v.get("receiptNumber") + " opened: count what came off the truck"));
            return "redirect:/ui/receipts/" + v.get("receiptNumber");
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, "/ui/inbound-orders/" + number);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:/ui/inbound-orders/" + number;
        }
    }

    @PostMapping("/ui/inbound-orders/{number}/{action:cancel|close}")
    public String orderAction(@PathVariable String number, @PathVariable String action, @RequestParam(required = false) String comment,
                              HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/inbound-orders/" + number, () -> {
            if ("cancel".equals(action)) {
                orders.cancel(tenant(session), number, text(comment));
                return "Inbound order " + number + " cancelled";
            }
            orders.close(tenant(session), number, text(comment));
            return "Inbound order " + number + " closed (shortages are recorded as discrepancies)";
        });
    }

    // ------------------------------------------------------------------ receipts

    @GetMapping("/ui/receipts")
    public String receiptList(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                              @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.receipts(tenant, blank(status) ? null : status, text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("q", q);
        model.addAttribute("statuses", Receipt.Status.values());
        return "ui/receipts";
    }

    @GetMapping("/ui/receipts/{number}")
    public String receiptDetail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        Map<String, Object> r = queries.receipt(tenant, number);
        model.addAttribute("r", r);
        model.addAttribute("o", queries.order(tenant, (String) r.get("inboundNumber")));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        if (!model.containsAttribute("values")) {
            model.addAttribute("values", Map.of());
        }
        return "ui/receipt";
    }

    @PostMapping("/ui/receipts/{number}/lines")
    public String addLine(@PathVariable String number, @RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        String target = "/ui/receipts/" + number;
        try {
            ReceiptLineBody body = new ReceiptLineBody(integer(form.getFirst("orderLineNumber"), "order line"), decimal(form.getFirst("quantity"), "quantity"),
                    optionalDecimal(form.getFirst("rejectedQty"), "rejected"), text(form.getFirst("receivingLocationCode")), text(form.getFirst("lotCode")),
                    date(form.getFirst("expiresOn")), text(form.getFirst("lpn")), text(form.getFirst("asnPackageCode")));
            CommandRunner.Result r = receiving.addLine(tenant(session), number, body, form.getFirst("formKey"), "UI");
            redirect.addFlashAttribute("flash", Flash.success(r.replayed() ? "This count was already recorded (idempotent replay)"
                    : "Counted " + body.quantity().stripTrailingZeros().toPlainString() + " on order line " + body.orderLineNumber()));
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
        }
        return "redirect:" + target;
    }

    @PostMapping("/ui/receipts/{number}/lines/{line}/remove")
    public String removeLine(@PathVariable String number, @PathVariable int line, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/receipts/" + number, () -> {
            receiving.removeLine(tenant(session), number, line);
            return "Line " + line + " removed";
        });
    }

    @PostMapping("/ui/receipts/{number}/{action:confirm|cancel|resend}")
    public String receiptAction(@PathVariable String number, @PathVariable String action, @RequestParam(required = false) String comment,
                                HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/receipts/" + number, () -> switch (action) {
            case "confirm" -> {
                receiving.confirm(tenant(session), number, text(comment));
                yield "Receipt " + number + " confirmed: stock sent to inventory, the receipt to the purchase order (see each line's status)";
            }
            case "cancel" -> {
                receiving.cancel(tenant(session), number, text(comment));
                yield "Receipt " + number + " cancelled";
            }
            default -> {
                int n = dispatcher.resendReceipt(tenant(session), number);
                yield n + " failed command(s) sent again";
            }
        });
    }

    @GetMapping("/ui/receipt-commands/failed")
    public String failed(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.failedCommands(tenant, page, 25));
        return "ui/failed";
    }

    // ------------------------------------------------------------------ putaway

    @GetMapping("/ui/putaway-tasks")
    public String taskList(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                           @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.tasks(tenant, blank(status) ? null : status, text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("q", q);
        model.addAttribute("statuses", PutawayWork.Status.values());
        return "ui/putaway-tasks";
    }

    @GetMapping("/ui/putaway-tasks/{number}")
    public String taskDetail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("w", queries.task(tenant, number));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/putaway-task";
    }

    @PostMapping("/ui/putaway-tasks/{number}/confirm")
    public String taskConfirm(@PathVariable String number, @RequestParam(required = false) String toLocationCode,
                              @RequestParam(required = false) String quantity, @RequestParam(required = false) String formKey,
                              HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/putaway-tasks/" + number, () -> {
            CommandRunner.Result r = putaway.confirm(tenant(session), number,
                    new PutawayBody(required(toLocationCode, "destination location"), optionalDecimal(quantity, "quantity")), formKey, "UI");
            Map<String, Object> w = queries.taskByConfirmation(r.id());
            return r.replayed() ? "This scan was already recorded (idempotent replay)"
                    : "Move to " + toLocationCode.trim() + " sent to inventory; the task is now " + w.get("status");
        });
    }

    @PostMapping("/ui/putaway-tasks/{number}/resend")
    public String taskResend(@PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/putaway-tasks/" + number, () -> dispatcher.resendPutaway(tenant(session), number) + " failed move(s) sent again");
    }

    // ------------------------------------------------------------------ discrepancies

    @GetMapping("/ui/discrepancies")
    public String discrepancies(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, HttpSession session,
                                Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.discrepancies(tenant, blank(status) ? null : status, page, 25));
        model.addAttribute("status", status);
        model.addAttribute("statuses", ReceiptDiscrepancy.Status.values());
        return "ui/discrepancies";
    }

    @PostMapping("/ui/discrepancies/{id}/resolve")
    public String resolve(@PathVariable long id, @RequestParam(required = false) String resolution, @RequestParam(required = false) String resolutionCode,
                          @RequestParam(required = false) String note, @RequestParam(required = false) String back, HttpSession session,
                          RedirectAttributes redirect) {
        return command(redirect, safeBack(back, "/ui/discrepancies"), () -> {
            putaway.resolve(tenant(session), id, new ResolveBody(required(resolution, "resolution"), text(resolutionCode), text(note)));
            return "Discrepancy " + id + " is now " + resolution;
        });
    }

    // ------------------------------------------------------------------ helpers

    private List<String> activeTypes(Model model) {
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        return types.findByTenantIdAndLifecycleStatus(s.tenantId(), GovernedEntity.Lifecycle.ACTIVE).stream().map(InboundOrderType::getCode).sorted().toList();
    }

    @FunctionalInterface
    interface Action {
        String run();
    }

    private static String command(RedirectAttributes redirect, String target, Action command) {
        try {
            redirect.addFlashAttribute("flash", Flash.success(command.run()));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
        }
        return "redirect:" + target;
    }

    private static String safeBack(String back, String fallback) {
        return back != null && back.startsWith("/ui/") && !back.startsWith("//") ? back : fallback;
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

    private static String required(String s, String name) {
        if (blank(s)) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", name + " is required");
        }
        return s.trim();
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

    /** A datetime-local field (yyyy-MM-ddTHH:mm), read as UTC. */
    private static Instant instant(String s) {
        if (blank(s)) {
            return null;
        }
        try {
            return LocalDateTime.parse(s.trim()).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", "'" + s + "' is not a date and time");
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
        return optionalInteger(s, name);
    }

    private static Integer optionalInteger(String s, String name) {
        if (blank(s)) {
            return null;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", name + ": '" + s + "' is not a whole number");
        }
    }
}
