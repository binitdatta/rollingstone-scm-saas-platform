package com.rollingstone.scm.warehouseoutbound.ui;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.ConstraintViolationException;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.security.CurrentActor;
import com.rollingstone.scm.warehouseoutbound.engine.CommandRunner;
import com.rollingstone.scm.warehouseoutbound.engine.InventoryDispatcher;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundQueries;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CancelBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CancelLineBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ClaimBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ConfirmBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.HandoffBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.HoldBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.ShortBody;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundService;
import com.rollingstone.scm.warehouseoutbound.engine.PickingService;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;
import com.rollingstone.scm.warehouseoutbound.ui.UiSupport.Flash;
import com.rollingstone.scm.warehouseoutbound.wave.Wave;
import com.rollingstone.scm.warehouseoutbound.wave.WaveService;

/**
 * Warehouse pages: outbound orders (release to picking, holds, cancel, hand-off, ship, resend), pick work (take it,
 * confirm picks into a tote, report short) and failed inventory commands. Every button calls the same service as the
 * REST API, so rules, roles and audit are the same; a page only offers what the caller's role and the record's state
 * allow.
 */
@Controller
public class OutboundUiController {

    private final SetupUiController setup;
    private final OutboundQueries queries;
    private final OutboundService outbound;
    private final PickingService picking;
    private final InventoryDispatcher dispatcher;
    private final CurrentActor currentActor;
    private final WaveService waves;

    public OutboundUiController(SetupUiController setup, OutboundQueries queries, OutboundService outbound, PickingService picking,
                                InventoryDispatcher dispatcher, CurrentActor currentActor, WaveService waves) {
        this.setup = setup;
        this.queries = queries;
        this.outbound = outbound;
        this.picking = picking;
        this.dispatcher = dispatcher;
        this.currentActor = currentActor;
        this.waves = waves;
    }

    private static String tenant(HttpSession session) {
        return (String) session.getAttribute(SetupUiController.SCOPE);
    }

    // ------------------------------------------------------------------ outbound orders

    @GetMapping("/ui/outbound")
    public String list(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                       @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.orders(tenant, text(status), text(facility), text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("facility", facility);
        model.addAttribute("q", q);
        model.addAttribute("statuses", OutboundOrder.Status.values());
        return "ui/outbound-orders";
    }

    @GetMapping("/ui/outbound/{number}")
    public String detail(@PathVariable String number, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        Map<String, Object> o = queries.order(tenant, number);
        model.addAttribute("o", o);
        model.addAttribute("wave", waves.waveOf(tenant, ((Number) o.get("id")).longValue()));
        model.addAttribute("holdTypes", OutboundRequests.HOLD_TYPES);
        return "ui/outbound-order";
    }

    @PostMapping("/ui/outbound/{number}/release")
    public String release(@PathVariable String number, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> {
            outbound.release(tenant(session), number, text(comment));
            return number + " released to picking: pick work is ready under Picking";
        });
    }

    @PostMapping("/ui/outbound/{number}/hold")
    public String hold(@PathVariable String number, @RequestParam String holdType, @RequestParam String reasonCode,
                       @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> {
            outbound.hold(tenant(session), number, new HoldBody(holdType, upper(reasonCode), text(comment)));
            return number + " is on " + holdType + " hold";
        });
    }

    @PostMapping("/ui/outbound/{number}/holds/{holdType}/release")
    public String releaseHold(@PathVariable String number, @PathVariable String holdType, @RequestParam(required = false) String comment,
                              HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> {
            outbound.releaseHold(tenant(session), number, holdType, text(comment));
            return holdType + " hold of " + number + " released";
        });
    }

    @PostMapping("/ui/outbound/{number}/cancel-line")
    public String cancelLine(@PathVariable String number, @RequestParam int lineNumber, @RequestParam(required = false) String quantity,
                             @RequestParam String reasonCode, @RequestParam(required = false) String comment, HttpSession session,
                             RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> {
            outbound.cancelLine(tenant(session), number, lineNumber, new CancelLineBody(decimalOrNull(quantity, "quantity"), upper(reasonCode), text(comment)));
            return "Line " + lineNumber + " of " + number + " cancelled; inventory gives the reservation back and order management backorders it";
        });
    }

    @PostMapping("/ui/outbound/{number}/cancel")
    public String cancel(@PathVariable String number, @RequestParam String reasonCode, @RequestParam(required = false) String comment,
                         HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> {
            outbound.cancel(tenant(session), number, new CancelBody(upper(reasonCode), text(comment)));
            return number + " cancelled";
        });
    }

    @PostMapping("/ui/outbound/{number}/handoff")
    public String handoff(@PathVariable String number, @RequestParam String barcode, @RequestParam(required = false) String location,
                          HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> {
            picking.handoff(tenant(session), barcode, new HandoffBody(upper(text(location))));
            return "Container " + barcode.trim().toUpperCase(Locale.ROOT) + " handed off to staging";
        });
    }

    @PostMapping("/ui/outbound/{number}/resend")
    public String resend(@PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/outbound/" + number, () -> dispatcher.resend(tenant(session), number) + " command(s) sent to inventory again");
    }

    // ------------------------------------------------------------------ waves

    @GetMapping("/ui/waves")
    public String waves(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                        @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("waiting", waves.facilities(tenant));
        model.addAttribute("page", waves.list(tenant, text(status), text(facility), text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("facility", facility);
        model.addAttribute("q", q);
        model.addAttribute("statuses", Wave.Status.values());
        return "ui/waves";
    }

    @GetMapping("/ui/waves/plan")
    public String planWave(@RequestParam String facility, HttpSession session, Model model, RedirectAttributes redirect) {
        String tenant = setup.scope(session, model);
        try {
            model.addAttribute("c", waves.candidates(tenant, facility));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, "/ui/waves");
        }
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/wave-plan";
    }

    /** The form key is the Idempotency-Key: pressing the button twice plans one wave. */
    @PostMapping("/ui/waves/plan")
    public String planWave(@RequestParam String facility, @RequestParam(required = false) List<String> orders, @RequestParam(required = false) String templateCode,
                           @RequestParam(required = false) String comment, @RequestParam String formKey, HttpSession session, RedirectAttributes redirect) {
        String[] made = new String[1];
        String back = command(redirect, "/ui/waves/plan?facility=" + java.net.URLEncoder.encode(facility, java.nio.charset.StandardCharsets.UTF_8), () -> {
            if (orders == null || orders.isEmpty()) {
                throw new ApiException.BadRequest("NOTHING_CHOSEN", "Tick at least one order for the wave");
            }
            CommandRunner.Result r = waves.plan(tenant(session), new WaveService.PlanBody(facility, upper(text(templateCode)), orders, null, text(comment)), formKey, "UI");
            Map<String, Object> w = waves.byId(r.id());
            made[0] = (String) w.get("waveNumber");
            return "Wave " + made[0] + " is planned. Nothing is picked before you release it";
        });
        return made[0] == null ? back : "redirect:/ui/waves/" + made[0];
    }

    @GetMapping("/ui/waves/{waveNumber}")
    public String wave(@PathVariable String waveNumber, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("w", waves.get(tenant, waveNumber));
        return "ui/wave";
    }

    @PostMapping("/ui/waves/{waveNumber}/release")
    public String releaseWave(@PathVariable String waveNumber, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/waves/" + waveNumber, () -> {
            Map<String, Object> w = waves.byId(waves.release(tenant(session), waveNumber, text(comment)));
            Map<?, ?> n = (Map<?, ?>) w.get("orderCounts");
            long refused = ((Number) n.get("REFUSED")).longValue();
            return n.get("RELEASED") + " order(s) of " + waveNumber + " released to picking" + (refused == 0 ? "" : "; " + refused + " refused, the reason is below");
        });
    }

    @PostMapping("/ui/waves/{waveNumber}/cancel")
    public String cancelWave(@PathVariable String waveNumber, @RequestParam(required = false) String comment, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/waves/" + waveNumber, () -> {
            waves.cancel(tenant(session), waveNumber, text(comment));
            return "Wave " + waveNumber + " cancelled; its orders wait for release again";
        });
    }

    @PostMapping("/ui/waves/{waveNumber}/orders/{number}/remove")
    public String removeFromWave(@PathVariable String waveNumber, @PathVariable String number, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/waves/" + waveNumber, () -> {
            waves.removeOrder(tenant(session), waveNumber, number, null);
            return number + " is out of the wave and waits for release again";
        });
    }

    // ------------------------------------------------------------------ pick work

    @GetMapping("/ui/pick-work")
    public String works(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                        @RequestParam(defaultValue = "false") boolean mine, @RequestParam(required = false) String worker,
                        @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        String who = mine ? currentActor.get().worker() : text(worker);
        model.addAttribute("page", queries.works(tenant, text(status), text(facility), who, text(q), page, 25));
        model.addAttribute("status", status);
        model.addAttribute("facility", facility);
        model.addAttribute("mine", mine);
        model.addAttribute("worker", worker);
        model.addAttribute("q", q);
        model.addAttribute("statuses", PickWork.Status.values());
        return "ui/pick-works";
    }

    @GetMapping("/ui/pick-work/{workNumber}")
    public String work(@PathVariable String workNumber, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("w", queries.work(tenant, workNumber));
        model.addAttribute("shortReasons", OutboundRequests.SHORT_REASONS);
        model.addAttribute("formKey", UUID.randomUUID().toString());
        return "ui/pick-work";
    }

    @PostMapping("/ui/pick-work/{workNumber}/claim")
    public String claim(@PathVariable String workNumber, @RequestParam(required = false) String worker, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/pick-work/" + workNumber, () -> {
            picking.claim(tenant(session), workNumber, new ClaimBody(text(worker)));
            return "Pick work " + workNumber + (text(worker) == null ? " is yours" : " assigned to " + worker.trim());
        });
    }

    @PostMapping("/ui/pick-work/{workNumber}/unassign")
    public String unassign(@PathVariable String workNumber, HttpSession session, RedirectAttributes redirect) {
        return command(redirect, "/ui/pick-work/" + workNumber, () -> {
            picking.unassign(tenant(session), workNumber);
            return "Pick work " + workNumber + " is open for anyone again";
        });
    }

    /** The form key is the Idempotency-Key: pressing Confirm twice (or reloading the POST) counts the pick once. */
    @PostMapping("/ui/pick-work/{workNumber}/confirm")
    public String confirm(@PathVariable String workNumber, @RequestParam Long pickLineId, @RequestParam String quantity,
                          @RequestParam String containerBarcode, @RequestParam(required = false) String lotCode,
                          @RequestParam(required = false) String lpn, @RequestParam(required = false) String serialNumbers, @RequestParam String formKey, HttpSession session, RedirectAttributes redirect) {
        boolean[] done = new boolean[1];
        String page = command(redirect, "/ui/pick-work/" + workNumber, () -> {
            BigDecimal q = decimalOrNull(quantity, "quantity");
            if (q == null) {
                throw new ApiException.BadRequest("MISSING_PARAMETER", "Enter the quantity picked");
            }
            CommandRunner.Result r = picking.confirm(tenant(session), workNumber,
                    new ConfirmBody(pickLineId, q, upper(text(containerBarcode)), text(lotCode), text(lpn), scans(serialNumbers)), formKey, "UI");
            done[0] = true;
            return r.replayed() ? "That pick was already confirmed (same form sent again) - counted once"
                    : "Picked " + q.stripTrailingZeros().toPlainString() + " into " + containerBarcode.trim().toUpperCase(Locale.ROOT)
                    + "; inventory issues it from the location";
        });
        if (!done[0]) { // refused: what was scanned stays in the form
            redirect.addFlashAttribute("typedSerials", serialNumbers);
            redirect.addFlashAttribute("typedQuantity", quantity);
            redirect.addFlashAttribute("typedLine", pickLineId);
        }
        return page;
    }

    @PostMapping("/ui/pick-work/{workNumber}/picks/{pickId}/serials")
    public String correctSerials(@PathVariable String workNumber, @PathVariable long pickId, @RequestParam String serialNumbers, HttpSession session,
                                 RedirectAttributes redirect) {
        return command(redirect, "/ui/pick-work/" + workNumber, () -> {
            picking.correctSerials(tenant(session), workNumber, pickId, new com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.SerialsBody(scans(serialNumbers)));
            return "Serial numbers corrected; the pick was sent to inventory again";
        });
    }

    @PostMapping("/ui/pick-work/{workNumber}/short")
    public String shortPick(@PathVariable String workNumber, @RequestParam Long pickLineId, @RequestParam(required = false) String quantity,
                            @RequestParam String reasonCode, @RequestParam(required = false) String comment, HttpSession session,
                            RedirectAttributes redirect) {
        return command(redirect, "/ui/pick-work/" + workNumber, () -> {
            picking.shortPick(tenant(session), workNumber, new ShortBody(pickLineId, decimalOrNull(quantity, "quantity"), upper(reasonCode), text(comment)));
            return "Short reported; inventory releases it and order management backorders it";
        });
    }

    // ------------------------------------------------------------------ failed commands

    @GetMapping("/ui/failed")
    public String failed(@RequestParam(defaultValue = "0") int page, HttpSession session, Model model) {
        String tenant = setup.scope(session, model);
        model.addAttribute("page", queries.failedCommands(tenant, page, 25));
        return "ui/failed";
    }

    // ------------------------------------------------------------------ helpers

    /** Serial numbers typed or scanned into one box: separated by spaces, commas or line ends. */
    private static java.util.List<String> scans(String s) {
        return s == null ? java.util.List.of() : java.util.Arrays.stream(s.split("[\\s,;]+")).filter(x -> !x.isBlank()).toList();
    }

    interface Action {
        String run();
    }

    private static String command(RedirectAttributes redirect, String target, Action command) {
        try {
            redirect.addFlashAttribute("flash", Flash.success(command.run()));
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, target);
        } catch (ConstraintViolationException e) {
            redirect.addFlashAttribute("flash", Flash.error("Please correct: " + String.join("; ", e.getConstraintViolations().stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage()).sorted().toList()) + " [VALIDATION_FAILED]"));
        }
        return "redirect:" + target;
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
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
