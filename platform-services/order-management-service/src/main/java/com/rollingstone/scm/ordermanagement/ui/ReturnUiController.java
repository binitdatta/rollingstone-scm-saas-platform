package com.rollingstone.scm.ordermanagement.ui;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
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

import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.common.security.CurrentActor;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.remote.RemoteServices;
import com.rollingstone.scm.ordermanagement.returns.ReturnAuthorization;
import com.rollingstone.scm.ordermanagement.returns.ReturnDispatcher;
import com.rollingstone.scm.ordermanagement.returns.ReturnDisposition;
import com.rollingstone.scm.ordermanagement.returns.ReturnQueries;
import com.rollingstone.scm.ordermanagement.returns.ReturnRequests;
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
import com.rollingstone.scm.ordermanagement.returns.ReturnService;
import com.rollingstone.scm.ordermanagement.ui.UiSupport.Flash;

/**
 * Return pages: the list with what waits for whom, the request (from an order), and one return with every step it can
 * take next. The same services as the REST API decide; a page only offers what the caller may do now.
 */
@Controller
public class ReturnUiController {

    private final OrderSetupUiController setup;
    private final ReturnService returns;
    private final ReturnQueries queries;
    private final ReturnDispatcher dispatcher;
    private final RemoteServices remote;
    private final CurrentActor currentActor;

    public ReturnUiController(OrderSetupUiController setup, ReturnService returns, ReturnQueries queries, ReturnDispatcher dispatcher,
                              RemoteServices remote, CurrentActor currentActor) {
        this.setup = setup;
        this.returns = returns;
        this.queries = queries;
        this.dispatcher = dispatcher;
        this.remote = remote;
        this.currentActor = currentActor;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(OrderSetupUiController.SCOPE);
    }

    @GetMapping("/ui/returns")
    public String list(@RequestParam(required = false) String status, @RequestParam(required = false) String work, @RequestParam(required = false) String facility,
                       @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.list(tenant, status, facility, work, q, page, 25));
        model.addAttribute("status", status);
        model.addAttribute("work", work);
        model.addAttribute("facility", facility);
        model.addAttribute("q", q);
        model.addAttribute("statuses", ReturnAuthorization.Status.values());
        return "ui/returns";
    }

    @GetMapping("/ui/returns/new")
    public String form(@RequestParam(required = false) String order, HttpSession session, Model model, RedirectAttributes redirect) {
        String tenant = setup.scope(session, model);
        if (text(order) != null) {
            try {
                model.addAttribute("r", queries.returnable(tenant, order.trim()));
            } catch (ApiException e) {
                return UiSupport.redirectWithError(redirect, e, "/ui/returns/new");
            }
        }
        model.addAttribute("order", text(order));
        model.addAttribute("reasons", ReturnRequests.REASONS);
        model.addAttribute("formKey", UUID.randomUUID().toString());
        if (!model.containsAttribute("values")) {
            model.addAttribute("values", Map.of());
        }
        return "ui/return-form";
    }

    @PostMapping("/ui/returns")
    public String create(@RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        String order = text(form.getFirst("orderNumber"));
        String back = "/ui/returns/new" + (order == null ? "" : "?order=" + org.springframework.web.util.UriUtils.encode(order, java.nio.charset.StandardCharsets.UTF_8));
        try {
            List<LineBody> lines = new ArrayList<>();
            for (String k : form.keySet()) {
                if (k.startsWith("qty_") && text(form.getFirst(k)) != null) {
                    int n = Integer.parseInt(k.substring(4));
                    BigDecimal q = decimal(form.getFirst(k), "Line " + n + " quantity");
                    if (q.signum() == 0) {
                        continue;
                    }
                    lines.add(new LineBody(n, q, null, required(form.getFirst("reason_" + n), "Line " + n + " reason"), text(form.getFirst("comment_" + n))));
                }
            }
            if (lines.isEmpty()) {
                throw new ApiException.BadRequest("MISSING_PARAMETER", "Enter the quantity of at least one line");
            }
            CommandRunner.Result r = returns.request(tenant(session), new ReturnBody(order, upper(text(form.getFirst("facilityCode"))), upper(text(form.getFirst("carrierCode"))),
                    text(form.getFirst("trackingNumber")), text(form.getFirst("comment")), lines), form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.byId(r.id());
            redirect.addFlashAttribute("flash", Flash.success("Return " + v.get("rmaNumber") + ("AUTHORIZED".equals(v.get("status"))
                    ? " is authorized by the return policy: the customer may send the goods"
                    : " is requested: an order manager has to decide about it")));
            return "redirect:/ui/returns/" + v.get("rmaNumber");
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, back);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:" + back;
        } catch (NumberFormatException e) {
            return UiSupport.redirectWithError(redirect, new ApiException.BadRequest("INVALID_PARAMETER", "A line number is not a number"), back);
        }
    }

    @GetMapping("/ui/returns/{rma}")
    public String detail(@PathVariable String rma, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        Map<String, Object> r = queries.get(tenant, rma);
        model.addAttribute("r", r);
        model.addAttribute("mine", currentActor.get().wrote((String) r.get("requestedBy")));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("grades", ReturnRequests.GRADES);
        model.addAttribute("dispositions", ReturnDisposition.Type.values());
        model.addAttribute("methods", ReturnRequests.DISPOSAL_METHODS);
        model.addAttribute("usualLocation", queries.usualLocation(tenant, (String) r.get("facilityCode")));
        model.addAttribute("controls", controls((String) ((com.rollingstone.scm.ordermanagement.tenant.TenantContext.Scope) model.getAttribute("scope")).tenantId(), r));
        boolean atTheDock = Boolean.TRUE.equals(model.getAttribute("canReceive")) && List.of("AUTHORIZED", "RECEIVING").contains((String) r.get("status"));
        model.addAttribute("shippedLots", atTheDock ? queries.shippedLots(tenant, rma) : Map.of());
        return "ui/return";
    }

    /** Which lines need a lot or serial numbers; when item data cannot be reached the page asks for both. */
    @SuppressWarnings("unchecked")
    private Map<String, RemoteServices.ItemControls> controls(String tenantId, Map<String, Object> r) {
        Map<String, RemoteServices.ItemControls> out = new LinkedHashMap<>();
        boolean needed = List.of("AUTHORIZED", "RECEIVING").contains((String) r.get("status")) || Boolean.TRUE.equals(r.get("failed"));
        for (Map<String, Object> l : (List<Map<String, Object>>) r.get("lines")) {
            out.computeIfAbsent((String) l.get("itemCode"), item -> {
                if (!needed) {
                    return new RemoteServices.ItemControls(false, false, false);
                }
                try {
                    return remote.itemControls(tenantId, item);
                } catch (ApiException e) {
                    return new RemoteServices.ItemControls(true, true, false);
                }
            });
        }
        return out;
    }

    @PostMapping("/ui/returns/{rma}/approve")
    public String approve(@PathVariable String rma, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.approve(tenant(session), rma, text(comment));
            return "Return " + rma + " is authorized: the customer may send the goods";
        });
    }

    @PostMapping("/ui/returns/{rma}/reject")
    public String reject(@PathVariable String rma, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.reject(tenant(session), rma, new ReasonBody(required(comment, "The reason")));
            return "Return " + rma + " is rejected";
        });
    }

    @PostMapping("/ui/returns/{rma}/cancel")
    public String cancel(@PathVariable String rma, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.cancel(tenant(session), rma, new ReasonBody(required(comment, "The reason")));
            return "Return " + rma + " is cancelled; the goods can be returned again later";
        });
    }

    @PostMapping("/ui/returns/{rma}/transport")
    public String transport(@PathVariable String rma, @RequestParam(required = false) String carrierCode, @RequestParam(required = false) String trackingNumber,
                            HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.track(tenant(session), rma, new TransportBody(upper(text(carrierCode)), required(trackingNumber, "The tracking number")));
            return "Tracking number saved";
        });
    }

    @PostMapping("/ui/returns/{rma}/receive")
    public String receive(@PathVariable String rma, @RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            List<ReceivedLine> lines = new ArrayList<>();
            for (String k : form.keySet()) {
                if (k.startsWith("qty_") && text(form.getFirst(k)) != null) {
                    String n = k.substring(4);
                    BigDecimal q = decimal(form.getFirst(k), "Line " + n + " quantity");
                    if (q.signum() == 0) {
                        continue;
                    }
                    lines.add(new ReceivedLine(integer(n), q, upper(required(form.getFirst("location_" + n), "Line " + n + " location")), text(form.getFirst("lot_" + n)),
                            list(form.getFirst("serials_" + n))));
                }
            }
            if (lines.isEmpty()) {
                throw new ApiException.BadRequest("MISSING_PARAMETER", "Enter what arrived of at least one line");
            }
            CommandRunner.Result r = returns.receive(tenant(session), rma, new ReceiveBody(lines), form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.byId(r.id());
            return r.replayed() ? "This arrival was already recorded by this form" : Boolean.TRUE.equals(v.get("failed"))
                    ? Flash.error("Arrival recorded, but inventory refused it: see below") : Boolean.TRUE.equals(v.get("waitingForInventory"))
                    ? "Arrival recorded; inventory is told as soon as it answers" : "Arrival recorded: inventory has the goods in status RETURNED, they wait for grading";
        });
    }

    @PostMapping("/ui/returns/{rma}/arrivals/{id}/correct")
    public String correct(@PathVariable String rma, @PathVariable long id, @RequestParam(required = false) String locationCode, @RequestParam(required = false) String lotCode,
                          @RequestParam(required = false) String serialNumbers, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            Long r = returns.correct(tenant(session), rma, id, new CorrectBody(upper(required(locationCode, "The location")), text(lotCode), list(serialNumbers)));
            return Boolean.TRUE.equals(queries.byId(r).get("failed")) ? Flash.error("Corrected and sent again, but inventory still refuses: see below") : "Corrected and sent to inventory again";
        });
    }

    @PostMapping("/ui/returns/{rma}/arrivals/{id}/withdraw")
    public String withdraw(@PathVariable String rma, @PathVariable long id, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.withdraw(tenant(session), rma, id, new ReasonBody(required(comment, "The reason")));
            return "The arrival is taken back; enter what really arrived";
        });
    }

    @PostMapping("/ui/returns/{rma}/finish")
    public String finish(@PathVariable String rma, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.finish(tenant(session), rma, new ReasonBody(required(comment, "The reason")));
            return "Nothing more is expected for " + rma;
        });
    }

    @PostMapping("/ui/returns/{rma}/grade")
    public String grade(@PathVariable String rma, @RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            String disposition = required(form.getFirst("disposition"), "What happens to the goods");
            CommandRunner.Result r = returns.grade(tenant(session), rma, new GradeBody(Long.valueOf(integer(form.getFirst("receiptLineId"))),
                    decimal(form.getFirst("quantity"), "Quantity"), required(form.getFirst("grade"), "The grade"), disposition, text(form.getFirst("disposalMethod")),
                    text(form.getFirst("evidence")), list(form.getFirst("serialNumbers")), text(form.getFirst("comment"))), form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.byId(r.id());
            return r.replayed() ? "This grade was already recorded by this form"
                    : Boolean.TRUE.equals(v.get("failed")) ? Flash.error("Graded, but inventory refused what was decided: see below")
                    : "Graded" + (Boolean.TRUE.equals(v.get("refundToDecide")) ? ": the refund is worked out and waits for a decision" : "");
        });
    }

    @PostMapping("/ui/returns/{rma}/dispositions/{id}/change")
    public String change(@PathVariable String rma, @PathVariable long id, @RequestParam(required = false) String disposition,
                         @RequestParam(required = false) String disposalMethod, @RequestParam(required = false) String evidence, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            Long r = returns.changeDisposition(tenant(session), rma, id, new ChangeDispositionBody(required(disposition, "What happens to the goods"), text(disposalMethod), text(evidence)));
            return Boolean.TRUE.equals(queries.byId(r).get("failed")) ? Flash.error("Decided again, but inventory still refuses: see below") : "Decided again; inventory has booked it";
        });
    }

    @PostMapping("/ui/returns/{rma}/resend")
    public String resend(@PathVariable String rma, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            int n = dispatcher.resend(tenant(session), rma);
            return Boolean.TRUE.equals(queries.get(tenant(session), rma).get("failed")) ? Flash.error("Sent again, but inventory still refuses: see below") : n + " command(s) sent to inventory again";
        });
    }

    @PostMapping("/ui/returns/{rma}/refunds/{number}/pay")
    public String pay(@PathVariable String rma, @PathVariable String number, @RequestParam(required = false) String amount, @RequestParam(required = false) String comment,
                      HttpSession session, RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.payRefund(tenant(session), number, new RefundBody(text(amount) == null ? null : decimal(amount, "Amount"), text(comment)));
            return "Refund " + number + " is paid";
        });
    }

    @PostMapping("/ui/returns/{rma}/refunds/{number}/reject")
    public String rejectRefund(@PathVariable String rma, @PathVariable String number, @RequestParam(required = false) String comment, HttpSession session,
                               RedirectAttributes redirect) {
        return command(redirect, rma, () -> {
            returns.rejectRefund(tenant(session), number, new ReasonBody(required(comment, "The reason")));
            return "Refund " + number + " is rejected: nothing is paid back";
        });
    }

    // ------------------------------------------------------------------ helpers

    @FunctionalInterface
    private interface Action {
        /** What to tell the person: a text when it went well, or a {@link Flash} of another kind. */
        Object run();
    }

    private static String command(RedirectAttributes redirect, String rma, Action action) {
        String target = "/ui/returns/" + rma;
        try {
            Object said = action.run();
            redirect.addFlashAttribute("flash", said instanceof Flash f ? f : Flash.success((String) said));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
        }
        return "redirect:" + target;
    }

    private static String violations(ConstraintViolationException e) {
        return "Please correct: " + String.join("; ", e.getConstraintViolations().stream().map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().toList())
                + " [VALIDATION_FAILED]";
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(String s) {
        return s == null ? null : s.toUpperCase(java.util.Locale.ROOT);
    }

    private static String required(String s, String name) {
        if (text(s) == null) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", name + " is required");
        }
        return s.trim();
    }

    private static BigDecimal decimal(String s, String name) {
        try {
            return new BigDecimal(required(s, name));
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", name + ": '" + s + "' is not a number");
        }
    }

    private static int integer(String s) {
        try {
            return Integer.parseInt(required(s, "The line"));
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_PARAMETER", "'" + s + "' is not a whole number");
        }
    }

    /** Serial numbers typed or scanned into one box: separated by spaces, commas or new lines. */
    private static List<String> list(String s) {
        return text(s) == null ? List.of() : Arrays.stream(s.trim().split("[\\s,;]+")).filter(x -> !x.isBlank()).toList();
    }
}
