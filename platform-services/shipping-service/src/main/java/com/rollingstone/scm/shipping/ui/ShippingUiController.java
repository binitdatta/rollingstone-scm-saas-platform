package com.rollingstone.scm.shipping.ui;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Map;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.ConstraintViolationException;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.engine.ShippingQueries;
import com.rollingstone.scm.shipping.engine.ShippingRequests.CarrierBody;
import com.rollingstone.scm.shipping.engine.ShippingRequests.WeightBody;
import com.rollingstone.scm.shipping.engine.ShippingService;
import com.rollingstone.scm.shipping.shipment.CarrierManifest;
import com.rollingstone.scm.shipping.shipment.Shipment;
import com.rollingstone.scm.shipping.ui.UiSupport.Flash;

/**
 * The shipping pages: shipments (list, one shipment with its packages, carrier, booking, labels and manifest), manifests
 * and the open shipping exceptions. Every form calls the same ShippingService as the REST API: same roles, same rules,
 * same history and events. Forms are shown only to the roles that may use them.
 */
@Controller
public class ShippingUiController {

    private final HomeUiController home;
    private final ShippingQueries queries;
    private final ShippingService shipping;

    public ShippingUiController(HomeUiController home, ShippingQueries queries, ShippingService shipping) {
        this.home = home;
        this.queries = queries;
        this.shipping = shipping;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(HomeUiController.SCOPE);
    }

    // ------------------------------------------------------------------ shipments

    @GetMapping("/ui/shipments")
    public String list(@RequestParam(required = false) String status, @RequestParam(required = false) String mode,
                       @RequestParam(required = false) String carrier, @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        model.addAttribute("page", queries.shipments(tenant, text(status), text(mode), null, text(carrier), text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("carrier", carrier);
        model.addAttribute("q", q);
        model.addAttribute("mode", mode);
        model.addAttribute("statuses", Shipment.Status.values());
        return "ui/shipments";
    }

    @GetMapping("/ui/shipments/{number}")
    public String detail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        Map<String, Object> s = queries.shipment(tenant, number);
        model.addAttribute("s", s);
        if (s.get("carrierCode") != null) {
            try {
                model.addAttribute("services", queries.carrierServices(tenant, (String) s.get("carrierCode")));
            } catch (ApiException e) {
                model.addAttribute("servicesError", e.getMessage());
            }
        }
        return "ui/shipment";
    }

    @GetMapping("/ui/shipments/by-outbound/{outboundNumber}")
    public String byOutbound(@PathVariable String outboundNumber, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        return "redirect:/ui/shipments/" + queries.shipmentOfOutbound(tenant, outboundNumber).get("shipmentNumber");
    }

    @PostMapping("/ui/shipments/{number}/carrier")
    public String carrier(@PathVariable String number, @RequestParam(required = false) String carrierCode,
                          @RequestParam(required = false) String serviceCode, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/shipments/" + number, () -> {
            shipping.chooseCarrier(tenant(session), number, new CarrierBody(carrierCode, serviceCode));
            return number + " goes with " + upper(carrierCode) + " / " + upper(serviceCode);
        });
    }

    @PostMapping("/ui/shipments/{number}/weigh")
    public String weigh(@PathVariable String number, @RequestParam String packageCode, @RequestParam(required = false) String weight,
                        @RequestParam(required = false) String weightUom, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/shipments/" + number, () -> {
            BigDecimal w = decimalOrNull(weight, "weight");
            shipping.weigh(tenant(session), number, packageCode, new WeightBody(w, weightUom));
            return "Package " + upper(packageCode) + " weighs " + (w == null ? "?" : w.stripTrailingZeros().toPlainString()) + " " + upper(weightUom);
        });
    }

    @PostMapping("/ui/shipments/{number}/book")
    public String book(@PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/shipments/" + number, () -> {
            shipping.book(tenant(session), number);
            return number + " booked: every package has a label with a tracking number";
        });
    }

    @PostMapping("/ui/shipments/{number}/void")
    public String voidBooking(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session,
                              RedirectAttributes redirect) {
        return command(redirect, "/ui/shipments/" + number, () -> {
            shipping.voidBooking(tenant(session), number, comment);
            return "Booking of " + number + " voided: its labels are void and the shipment is OPEN again";
        });
    }

    @PostMapping("/ui/shipments/{number}/manifest")
    public String manifest(@PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/shipments/" + number, () -> {
            long id = shipping.manifest(tenant(session), number);
            return number + " is on manifest " + queries.shipmentById(id).get("manifestNumber");
        });
    }

    @PostMapping("/ui/shipments/{number}/exceptions/{exceptionId}/resolve")
    public String resolve(@PathVariable String number, @PathVariable long exceptionId, @RequestParam(required = false) String comment,
                          HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/shipments/" + number, () -> {
            shipping.resolveException(tenant(session), number, exceptionId, comment);
            return "Exception " + exceptionId + " resolved";
        });
    }

    // ------------------------------------------------------------------ manifests

    @GetMapping("/ui/manifests")
    public String manifests(@RequestParam(required = false) String status, @RequestParam(required = false) String carrier,
                            @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        model.addAttribute("page", queries.manifests(tenant, text(status), text(carrier), null, page, 25));
        model.addAttribute("status", status);
        model.addAttribute("carrier", carrier);
        model.addAttribute("statuses", CarrierManifest.Status.values());
        return "ui/manifests";
    }

    @GetMapping("/ui/manifests/{number}")
    public String manifest(@PathVariable String number, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        model.addAttribute("m", queries.manifest(tenant, number));
        return "ui/manifest";
    }

    @PostMapping("/ui/manifests/{number}/close")
    public String close(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session,
                        RedirectAttributes redirect) {
        return command(redirect, "/ui/manifests/" + number, () -> {
            long id = shipping.closeManifest(tenant(session), number, comment);
            Object n = queries.manifestById(id).get("shipmentCount");
            return "Manifest " + number.trim().toUpperCase(Locale.ROOT) + " closed: " + n + " shipment(s) shipped; the warehouse and order management are told";
        });
    }

    // ------------------------------------------------------------------ exceptions

    @GetMapping("/ui/exceptions")
    public String exceptions(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        model.addAttribute("page", queries.openExceptions(tenant, page, 25));
        return "ui/exceptions";
    }

    // ------------------------------------------------------------------ helpers

    interface Action {
        String run();
    }

    static String command(RedirectAttributes redirect, String target, Action command) {
        return command(redirect, () -> target, command);
    }

    /** The same when the command decides where to go next (a new load opens its own page). */
    static String command(RedirectAttributes redirect, Action target, Action command) {
        try {
            redirect.addFlashAttribute("flash", Flash.success(command.run()));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target.run());
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error("Please correct: " + String.join("; ", e.getConstraintViolations().stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().toList()) + " [VALIDATION_FAILED]"));
        }
        return "redirect:" + target.run();
    }

    static String text(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
    }

    private static BigDecimal decimalOrNull(String s, String field) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_NUMBER", field + " must be a number");
        }
    }
}
