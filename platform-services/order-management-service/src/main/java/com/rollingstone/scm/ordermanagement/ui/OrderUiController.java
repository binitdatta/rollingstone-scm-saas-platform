package com.rollingstone.scm.ordermanagement.ui;

import java.math.BigDecimal;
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

import com.rollingstone.scm.ordermanagement.common.error.ApiException;
import com.rollingstone.scm.ordermanagement.engine.CommandRunner;
import com.rollingstone.scm.ordermanagement.engine.FulfillmentService;
import com.rollingstone.scm.ordermanagement.engine.InventoryDispatcher;
import com.rollingstone.scm.ordermanagement.engine.OrderQueries;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.AddressBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.CancelLineBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.GroupBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.HoldBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.LineBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.OrderBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.ShipBody;
import com.rollingstone.scm.ordermanagement.engine.OrderRequests.ShipLineBody;
import com.rollingstone.scm.ordermanagement.engine.OrderService;
import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.SalesChannel;
import com.rollingstone.scm.ordermanagement.order.FulfillmentOrder;
import com.rollingstone.scm.ordermanagement.order.OrderHeader;
import com.rollingstone.scm.ordermanagement.tenant.TenantContext;
import com.rollingstone.scm.ordermanagement.ui.UiSupport.Flash;

/**
 * Order pages: the order list, a new order, one order with every step it can take (place, holds, cancel, release,
 * reallocate, resend, close), fulfillment orders with the stand-in shipment, backorders and failed commands. Every
 * button calls the same service as the REST API, so rules, roles and audit are the same; a page only offers what the
 * caller's role and the record's state allow.
 */
@Controller
public class OrderUiController {

    private static final int FORM_LINES = 5;

    private final OrderSetupUiController setup;
    private final OrderQueries queries;
    private final OrderService orders;
    private final FulfillmentService fulfillment;
    private final InventoryDispatcher dispatcher;
    private final SalesChannel.Repository channels;

    public OrderUiController(OrderSetupUiController setup, OrderQueries queries, OrderService orders, FulfillmentService fulfillment,
                             InventoryDispatcher dispatcher, SalesChannel.Repository channels) {
        this.setup = setup;
        this.queries = queries;
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.dispatcher = dispatcher;
        this.channels = channels;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(OrderSetupUiController.SCOPE);
    }

    // ------------------------------------------------------------------ orders

    @GetMapping("/ui/orders")
    public String list(@RequestParam(required = false) String status, @RequestParam(required = false) String channel,
                       @RequestParam(required = false) String customer, @RequestParam(required = false) String q,
                       @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.orders(tenant, text(status), text(channel), text(customer), text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("channel", channel);
        model.addAttribute("customer", customer);
        model.addAttribute("q", q);
        model.addAttribute("statuses", OrderHeader.Status.values());
        model.addAttribute("channels", activeChannels(model));
        return "ui/orders";
    }

    @GetMapping("/ui/orders/new")
    public String form(HttpSession session, Model model) {
        setup.scope(session, model);
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("formLines", FORM_LINES);
        model.addAttribute("channels", activeChannels(model));
        model.addAttribute("orderTypes", OrderRequests.ORDER_TYPES);
        model.addAttribute("methods", OrderRequests.FULFILLMENT_METHODS);
        model.addAttribute("levels", OrderRequests.SERVICE_LEVELS);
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
                lines.add(new LineBody(i, item.trim(), decimal(form.getFirst("qty" + i), "line " + i + " quantity"),
                        required(form.getFirst("uom" + i), "line " + i + " unit"), decimal(form.getFirst("price" + i), "line " + i + " unit price"), 1));
            }
            if (lines.isEmpty()) {
                throw new ApiException.BadRequest("MISSING_PARAMETER", "Enter at least one line (item, quantity, unit, price)");
            }
            AddressBody shipTo = new AddressBody(required(form.getFirst("shipName"), "Ship-to name"), required(form.getFirst("shipLine1"), "Ship-to street"),
                    text(form.getFirst("shipLine2")), required(form.getFirst("shipCity"), "Ship-to city"), text(form.getFirst("shipSubdivision")),
                    text(form.getFirst("shipPostalCode")), upper(required(form.getFirst("shipCountry"), "Ship-to country")));
            GroupBody group = new GroupBody(1, upper(text(form.getFirst("shipFrom"))), text(form.getFirst("method")), text(form.getFirst("serviceLevel")),
                    upper(text(form.getFirst("destination"))), null, null);
            OrderBody body = new OrderBody(text(form.getFirst("orderNumber")), required(form.getFirst("channelCode"), "Channel"),
                    required(form.getFirst("customerAccountNumber"), "Customer account"), upper(required(form.getFirst("legalEntityCode"), "Legal entity")),
                    text(form.getFirst("orderType")), upper(required(form.getFirst("currencyCode"), "Currency")),
                    optionalDecimal(form.getFirst("taxTotal"), "Tax"), optionalDecimal(form.getFirst("freightTotal"), "Freight"),
                    optionalDecimal(form.getFirst("discountTotal"), "Discount"), text(form.getFirst("comment")), shipTo, null, List.of(group), lines);
            CommandRunner.Result r = orders.create(tenant(session), body, form.getFirst("formKey"), "UI");
            Map<String, Object> v = queries.orderById(r.id());
            redirect.addFlashAttribute("flash", Flash.success("Order " + v.get("orderNumber")
                    + (r.replayed() ? " was already created by this form (idempotent replay)" : " saved as a DRAFT: check it, then place it")));
            return "redirect:/ui/orders/" + v.get("orderNumber");
        } catch (ApiException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            return UiSupport.redirectWithError(redirect, e, "/ui/orders/new");
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("values", form.toSingleValueMap());
            redirect.addFlashAttribute("flash", Flash.error(violations(e)));
            return "redirect:/ui/orders/new";
        }
    }

    @GetMapping("/ui/orders/{number}")
    public String detail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("o", queries.order(tenant, number));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        model.addAttribute("holdTypes", OrderRequests.HOLD_TYPES);
        return "ui/order";
    }

    @PostMapping("/ui/orders/{number}/place")
    public String place(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            orders.place(tenant(session), number, text(comment));
            Map<String, Object> o = queries.order(tenant(session), number);
            return "Order " + number + " placed: inventory answered, the order is " + o.get("status")
                    + (Boolean.TRUE.equals(o.get("onHold")) ? " and ON HOLD (credit)" : "");
        });
    }

    @PostMapping("/ui/orders/{number}/cancel")
    public String cancel(@PathVariable String number, @RequestParam(required = false) String reasonCode, @RequestParam(required = false) String comment,
                         HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            orders.cancel(tenant(session), number, upper(text(reasonCode)), text(comment));
            return "Order " + number + " cancelled; reserved stock is given back to inventory";
        });
    }

    @PostMapping("/ui/orders/{number}/cancel-line")
    public String cancelLine(@PathVariable String number, @RequestParam String lineNumber, @RequestParam(required = false) String quantity,
                             @RequestParam(required = false) String reasonCode, @RequestParam(required = false) String comment,
                             @RequestParam String formKey, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            CommandRunner.Result r = orders.cancelLine(tenant(session), number, new CancelLineBody(integer(lineNumber, "Line"),
                    optionalDecimal(quantity, "Quantity"), upper(required(reasonCode, "Reason")), text(comment)), formKey, "UI");
            return r.replayed() ? "This cancellation was already recorded (idempotent replay)" : "Line " + lineNumber + " cancelled";
        });
    }

    @PostMapping("/ui/orders/{number}/holds")
    public String hold(@PathVariable String number, @RequestParam String holdType, @RequestParam(required = false) String reasonCode,
                       @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            orders.hold(tenant(session), number, new HoldBody(holdType, upper(required(reasonCode, "Reason")), text(comment)));
            return "Order " + number + " is on a " + holdType + " hold: nothing is released to the warehouse until it is lifted";
        });
    }

    @PostMapping("/ui/orders/{number}/holds/{type}/release")
    public String releaseHold(@PathVariable String number, @PathVariable String type, @RequestParam(required = false) String comment,
                              HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            orders.releaseHold(tenant(session), number, type, text(comment));
            return "The " + type + " hold on " + number + " is lifted";
        });
    }

    @PostMapping("/ui/orders/{number}/release")
    public String release(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            int n = fulfillment.release(tenant(session), number, text(comment)).size();
            return n + " fulfillment order(s) released to the warehouse";
        });
    }

    @PostMapping("/ui/orders/{number}/reallocate")
    public String reallocate(@PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            int n = fulfillment.reallocate(tenant(session), number);
            return n + " backorder(s) asked of inventory again; the order is now " + queries.order(tenant(session), number).get("status");
        });
    }

    @PostMapping("/ui/orders/{number}/resend")
    public String resend(@PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> dispatcher.resend(tenant(session), number) + " command(s) sent to inventory again");
    }

    @PostMapping("/ui/orders/{number}/close")
    public String close(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/orders/" + number, () -> {
            orders.close(tenant(session), number, text(comment));
            return "Order " + number + " closed";
        });
    }

    // ------------------------------------------------------------------ fulfillment orders

    @GetMapping("/ui/fulfillments")
    public String fulfillments(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                               @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.fulfillments(tenant, text(status), null, text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("q", q);
        model.addAttribute("statuses", FulfillmentOrder.Status.values());
        return "ui/fulfillments";
    }

    @GetMapping("/ui/fulfillments/{number}")
    public String fulfillmentOrder(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("f", queries.fulfillment(tenant, number));
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/fulfillment";
    }

    @PostMapping("/ui/fulfillments/{number}/ship")
    public String ship(@PathVariable String number, @RequestParam MultiValueMap<String, String> form, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/fulfillments/" + number, () -> {
            List<ShipLineBody> lines = new ArrayList<>();
            for (String k : form.keySet()) {
                if (k.startsWith("ship_") && !blank(form.getFirst(k))) {
                    BigDecimal q = decimal(form.getFirst(k), "quantity of line " + k.substring(5));
                    if (q.signum() > 0) {
                        lines.add(new ShipLineBody(integer(k.substring(5), "line"), q));
                    }
                }
            }
            if (lines.isEmpty()) {
                throw new ApiException.BadRequest("MISSING_PARAMETER", "Enter the quantity shipped of at least one line");
            }
            CommandRunner.Result r = fulfillment.ship(tenant(session), number, new ShipBody(lines, text(form.getFirst("trackingNumber"))),
                    form.getFirst("formKey"), "UI");
            return r.replayed() ? "This shipment was already recorded (idempotent replay)"
                    : "Shipment recorded on " + number + "; inventory takes the stock off hand";
        });
    }

    // ------------------------------------------------------------------ follow-up lists

    @GetMapping("/ui/backorders")
    public String backorders(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.backorders(tenant, page, 25));
        return "ui/backorders";
    }

    @GetMapping("/ui/failed")
    public String failed(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.failedCommands(tenant, page, 25));
        return "ui/failed";
    }

    // ------------------------------------------------------------------ helpers

    private List<String> activeChannels(Model model) {
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        return channels.findByTenantIdOrderByCode(s.tenantId()).stream().filter(c -> c.getLifecycleStatus() == GovernedEntity.Lifecycle.ACTIVE)
                .map(SalesChannel::getCode).toList();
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

    private static String upper(String s) {
        return s == null ? null : s.toUpperCase(java.util.Locale.ROOT);
    }

    private static String required(String s, String name) {
        if (blank(s)) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", name + " is required");
        }
        return s.trim();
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
