package com.rollingstone.scm.shipping.ui;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.HttpSession;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.shipping.common.error.ApiException;
import com.rollingstone.scm.shipping.transport.LoadQueries;
import com.rollingstone.scm.shipping.transport.LoadRequests.AnswerBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.CountBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.DeliveryBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.DepartBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.InvoiceBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.PackageBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.PlanBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.ReplanBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.TenderBody;
import com.rollingstone.scm.shipping.transport.LoadRequests.TrackingBody;
import com.rollingstone.scm.shipping.transport.LoadService;
import com.rollingstone.scm.shipping.transport.TransportLoad;

import static com.rollingstone.scm.shipping.ui.ShippingUiController.command;
import static com.rollingstone.scm.shipping.ui.ShippingUiController.text;

/** The transport pages: what waits for a truck, the loads, one load from planning to the paid invoice. The same LoadService as the REST API. */
@Controller
public class TransportUiController {

    private final HomeUiController home;
    private final LoadQueries queries;
    private final LoadService loads;

    public TransportUiController(HomeUiController home, LoadQueries queries, LoadService loads) {
        this.home = home;
        this.queries = queries;
        this.loads = loads;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(HomeUiController.SCOPE);
    }

    private static String page(String number) {
        return "/ui/loads/" + number;
    }

    @GetMapping("/ui/loads/plan")
    public String waiting(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        model.addAttribute("page", queries.waiting(tenant, null, page, 50));
        model.addAttribute("today", LocalDate.now());
        model.addAttribute("formId", UUID.randomUUID()); // a double click sends the same form twice: one load
        return "ui/load-plan";
    }

    @PostMapping("/ui/loads/plan")
    public String plan(@RequestParam(required = false) List<String> shipmentNumbers, @RequestParam(required = false) String pickupDate,
                       @RequestParam(required = false) String pallets, @RequestParam(required = false) String formId,
                       HttpSession session, RedirectAttributes redirect) {
        String[] target = {"/ui/loads/plan"};
        return command(redirect, () -> target[0], () -> {
            if (shipmentNumbers == null || shipmentNumbers.isEmpty()) {
                throw new ApiException.BusinessRule("NOTHING_CHOSEN", "Tick the shipments that go on the truck");
            }
            Object n = queries.loadById(loads.plan(tenant(session), formId, new PlanBody(shipmentNumbers, day(pickupDate, "pick-up day"), whole(pallets, "pallets"))).id()).get("loadNumber");
            target[0] = page(n.toString());
            return "Load " + n + " planned: compare the prices and offer it to a carrier";
        });
    }

    @GetMapping("/ui/loads")
    public String list(@RequestParam(required = false) String status, @RequestParam(required = false) String work, @RequestParam(required = false) String carrier,
                       @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        model.addAttribute("page", queries.loads(tenant, text(status), text(carrier), text(q), text(work), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("work", work);
        model.addAttribute("carrier", carrier);
        model.addAttribute("q", q);
        model.addAttribute("statuses", TransportLoad.Status.values());
        return "ui/loads";
    }

    @GetMapping("/ui/loads/{number}")
    public String load(@PathVariable String number, @RequestParam(required = false) String fuelIndex, HttpSession session, Model model) {
        String tenant = home.scope(session, model);
        var l = queries.load(tenant, number);
        model.addAttribute("l", l);
        model.addAttribute("today", LocalDate.now());
        model.addAttribute("fuelIndex", fuelIndex);
        if ("PLANNED".equals(l.get("status"))) {
            try {
                model.addAttribute("quotes", loads.quotes(tenant, number, decimal(fuelIndex, "diesel price")));
            } catch (ApiException e) {
                model.addAttribute("quotesError", e.getMessage());
            }
        }
        return "ui/load";
    }

    @PostMapping("/ui/loads/{number}/pickup")
    public String replan(@PathVariable String number, @RequestParam(required = false) String pickupDate, @RequestParam(required = false) String pallets,
                         HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.replan(tenant(session), number, new ReplanBody(day(pickupDate, "pick-up day"), whole(pallets, "pallets")));
            return "Changed; the prices below are for the new plan";
        });
    }

    @PostMapping("/ui/loads/{number}/tender")
    public String tender(@PathVariable String number, @RequestParam(required = false) String carrierCode, @RequestParam(required = false) String serviceCode,
                         @RequestParam(required = false) String fuelIndex, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.tender(tenant(session), number, new TenderBody(carrierCode, serviceCode, decimal(fuelIndex, "diesel price"), null));
            return "Offered to " + carrierCode + ": record the answer when it comes";
        });
    }

    @PostMapping("/ui/loads/{number}/tenders/{tenderNumber}/accept")
    public String accept(@PathVariable String number, @PathVariable int tenderNumber, @RequestParam(required = false) String carrierReference,
                         HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.answer(tenant(session), number, tenderNumber, new AnswerBody(true, carrierReference, null));
            return number + " is booked; the dock can load it";
        });
    }

    @PostMapping("/ui/loads/{number}/tenders/{tenderNumber}/decline")
    public String decline(@PathVariable String number, @PathVariable int tenderNumber, @RequestParam(required = false) String reason,
                          HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.answer(tenant(session), number, tenderNumber, new AnswerBody(false, null, reason));
            return "The carrier declined: offer the load to another one";
        });
    }

    @PostMapping("/ui/loads/{number}/tenders/{tenderNumber}/withdraw")
    public String withdraw(@PathVariable String number, @PathVariable int tenderNumber, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.withdraw(tenant(session), number, tenderNumber, null);
            return "Offer taken back";
        });
    }

    @PostMapping("/ui/loads/{number}/cancel")
    public String cancel(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.cancel(tenant(session), number, comment);
            return number + " cancelled: its shipments wait for transport again";
        });
    }

    @PostMapping("/ui/loads/{number}/remove")
    public String remove(@PathVariable String number, @RequestParam String shipmentNumber, @RequestParam(required = false) String comment,
                         HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.takeOff(tenant(session), number, shipmentNumber, comment);
            return shipmentNumber + " stays behind and waits for transport again";
        });
    }

    @PostMapping("/ui/loads/{number}/packages")
    public String loadPackage(@PathVariable String number, @RequestParam(required = false) String packageCode, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            var v = queries.loadById(loads.loadPackage(tenant(session), number, new PackageBody(packageCode)));
            return packageCode.trim().toUpperCase(java.util.Locale.ROOT) + " is on the truck (" + v.get("loadedCount") + " of " + v.get("packageCount") + ")";
        });
    }

    @PostMapping("/ui/loads/{number}/depart")
    public String depart(@PathVariable String number, @RequestParam(required = false) String trailerNumber, @RequestParam(required = false) String sealNumber,
                         HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.depart(tenant(session), number, new DepartBody(trailerNumber, sealNumber));
            return number + " left: its shipments are shipped; the warehouse and order management are told";
        });
    }

    @PostMapping("/ui/loads/{number}/tracking")
    public String track(@PathVariable String number, @RequestParam(required = false) String eventType, @RequestParam(required = false) String place,
                        @RequestParam(required = false) String expectedDelivery, @RequestParam(required = false) String comment,
                        HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.track(tenant(session), number, new TrackingBody(eventType, place, text(expectedDelivery) == null ? null : day(expectedDelivery, "new day of delivery"), comment));
            return "Recorded";
        });
    }

    /** One row per shipment of the stop: the lists are in the same order. */
    @PostMapping("/ui/loads/{number}/stops/{stopNumber}/delivery")
    public String deliver(@PathVariable String number, @PathVariable int stopNumber, @RequestParam(required = false) String deliveredOn,
                          @RequestParam(required = false) String receivedBy, @RequestParam(required = false) List<String> shipmentNumber,
                          @RequestParam(required = false) List<String> received, @RequestParam(required = false) List<String> damaged,
                          @RequestParam(required = false) List<String> refused, @RequestParam(required = false) String comment,
                          HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            List<CountBody> counts = new ArrayList<>();
            for (int i = 0; shipmentNumber != null && i < shipmentNumber.size(); i++) {
                counts.add(new CountBody(shipmentNumber.get(i), whole(at(received, i), "received"), whole(at(damaged, i), "damaged"), whole(at(refused, i), "refused")));
            }
            var v = queries.loadById(loads.deliver(tenant(session), number, stopNumber, new DeliveryBody(day(deliveredOn, "day of delivery"), receivedBy, counts, comment)));
            return "Delivery of stop " + stopNumber + " recorded" + ("DELIVERED".equals(v.get("status")) ? ": the whole load is delivered" : "");
        });
    }

    @PostMapping("/ui/loads/{number}/problems/{id}/settle")
    public String settle(@PathVariable String number, @PathVariable long id, @RequestParam(required = false) String comment, HttpSession session,
                         RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.settle(tenant(session), number, id, comment);
            return "Settled";
        });
    }

    @PostMapping("/ui/loads/{number}/invoices")
    public String invoice(@PathVariable String number, @RequestParam(required = false) String invoiceNumber, @RequestParam(required = false) String amount,
                          @RequestParam(required = false) String currencyCode, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, page(number), () -> {
            loads.invoice(tenant(session), number, new InvoiceBody(invoiceNumber, decimal(amount, "amount"), currencyCode));
            return "Invoice entered and compared with the agreed price";
        });
    }

    @PostMapping("/ui/loads/{number}/invoices/decide")
    public String decide(@PathVariable String number, @RequestParam String invoiceNumber, @RequestParam String decision, @RequestParam(required = false) String comment,
                         HttpSession session, RedirectAttributes redirect) {
        boolean approve = "approve".equals(decision);
        return command(redirect, page(number), () -> {
            loads.decide(tenant(session), number, invoiceNumber, approve, comment);
            return "Invoice " + invoiceNumber + (approve ? " approved for payment" : " disputed: the carrier must send a corrected one");
        });
    }

    // ------------------------------------------------------------------ form fields

    private static String at(List<String> l, int i) {
        return l == null || i >= l.size() ? null : l.get(i);
    }

    private static LocalDate day(String s, String field) {
        if (text(s) == null) {
            throw new ApiException.BadRequest("INVALID_DATE", "Enter the " + field);
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (DateTimeParseException e) {
            throw new ApiException.BadRequest("INVALID_DATE", field + " must be a date");
        }
    }

    private static Integer whole(String s, String field) {
        if (text(s) == null) {
            return null;
        }
        try {
            return Integer.valueOf(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_NUMBER", field + " must be a whole number");
        }
    }

    private static BigDecimal decimal(String s, String field) {
        if (text(s) == null) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new ApiException.BadRequest("INVALID_NUMBER", field + " must be a number");
        }
    }
}
