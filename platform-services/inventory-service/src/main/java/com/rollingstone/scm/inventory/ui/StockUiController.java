package com.rollingstone.scm.inventory.ui;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpSession;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import com.rollingstone.scm.inventory.catalog.handlers.HandlingUnitHandler;
import com.rollingstone.scm.inventory.common.error.ApiException;
import com.rollingstone.scm.inventory.common.security.Actor;
import com.rollingstone.scm.inventory.common.security.CurrentActor;
import com.rollingstone.scm.inventory.common.security.Permission;
import com.rollingstone.scm.inventory.common.web.PageResponse;
import com.rollingstone.scm.inventory.engine.AdjustmentService;
import com.rollingstone.scm.inventory.engine.AllocationService;
import com.rollingstone.scm.inventory.engine.CommandRunner;
import com.rollingstone.scm.inventory.engine.ControlService;
import com.rollingstone.scm.inventory.engine.CountService;
import com.rollingstone.scm.inventory.engine.MovementService;
import com.rollingstone.scm.inventory.engine.QualityService;
import com.rollingstone.scm.inventory.engine.ReceivingService;
import com.rollingstone.scm.inventory.engine.RecallService;
import com.rollingstone.scm.inventory.engine.StockQueries;
import com.rollingstone.scm.inventory.engine.StockRequests;
import com.rollingstone.scm.inventory.model.GovernedEntity;
import com.rollingstone.scm.inventory.model.InventoryOwner;
import com.rollingstone.scm.inventory.model.StockStatus;
import com.rollingstone.scm.inventory.stock.CountPlan;
import com.rollingstone.scm.inventory.stock.InventoryHold;
import com.rollingstone.scm.inventory.stock.InventoryTransaction;
import com.rollingstone.scm.inventory.tenant.TenantContext;
import com.rollingstone.scm.inventory.ui.StockPage.Field;
import com.rollingstone.scm.inventory.ui.StockPage.Filter;
import com.rollingstone.scm.inventory.ui.StockPage.Form;
import com.rollingstone.scm.inventory.ui.StockPage.Table;
import com.rollingstone.scm.inventory.ui.UiSupport.Flash;

/**
 * The stock pages: balances, availability, the ledger, and a page per command record with the commands that apply to
 * it. Every form calls the same service as the REST API (same permissions, rules, idempotency, history and events);
 * forms are only offered to people whose roles allow the command, inside their own ACTIVE tenant.
 */
@Controller
public class StockUiController {

    private final InventoryUiController base;
    private final StockQueries queries;
    private final ReceivingService receiving;
    private final MovementService movements;
    private final AllocationService allocations;
    private final QualityService quality;
    private final AdjustmentService adjustments;
    private final CountService counts;
    private final RecallService recalls;
    private final ControlService control;
    private final TenantContext tenants;
    private final CurrentActor currentActor;
    private final InventoryOwner.Repository owners;
    private final StockStatus.Repository statuses;
    private final Validator validator;

    public StockUiController(InventoryUiController base, StockQueries queries, ReceivingService receiving, MovementService movements,
                             AllocationService allocations, QualityService quality, AdjustmentService adjustments, CountService counts,
                             RecallService recalls, ControlService control, TenantContext tenants, CurrentActor currentActor,
                             InventoryOwner.Repository owners, StockStatus.Repository statuses, Validator validator) {
        this.base = base;
        this.queries = queries;
        this.receiving = receiving;
        this.movements = movements;
        this.allocations = allocations;
        this.quality = quality;
        this.adjustments = adjustments;
        this.counts = counts;
        this.recalls = recalls;
        this.control = control;
        this.tenants = tenants;
        this.currentActor = currentActor;
        this.owners = owners;
        this.statuses = statuses;
        this.validator = validator;
    }

    // ------------------------------------------------------------------ page plumbing

    private record Ctx(String tenant, String tenantId, boolean operate, Actor actor) {
        boolean may(Permission p) {
            return operate && p.allows(actor);
        }
    }

    private Ctx ctx(HttpSession session, Model model) {
        String tenant = base.scope(session, model);
        TenantContext.Scope s = (TenantContext.Scope) model.getAttribute("scope");
        boolean operate = Boolean.TRUE.equals(model.getAttribute("canOperate"));
        return new Ctx(tenant, s.tenantId(), operate, currentActor.get());
    }

    private static String page(Model model, String title, String icon, String subtitle) {
        model.addAttribute("title", title);
        model.addAttribute("icon", icon);
        model.addAttribute("subtitle", subtitle);
        return model.containsAttribute("facts") ? "ui/stock-detail" : "ui/stock-list";
    }

    private static void pager(Model model, PageResponse<?> p, String url, MultiValueMap<String, String> params) {
        model.addAttribute("pageInfo", "%d record(s) · page %d of %d".formatted(p.totalElements(), p.page() + 1, Math.max(p.totalPages(), 1)));
        if (p.page() > 0) {
            model.addAttribute("prevUrl", withPage(url, params, p.page() - 1));
        }
        if (p.page() + 1 < p.totalPages()) {
            model.addAttribute("nextUrl", withPage(url, params, p.page() + 1));
        }
    }

    private static String withPage(String url, MultiValueMap<String, String> params, int page) {
        UriComponentsBuilder b = UriComponentsBuilder.fromPath(url);
        params.forEach((k, v) -> {
            if (!k.equals("page")) {
                v.forEach(x -> b.queryParam(k, x));
            }
        });
        return b.queryParam("page", page).build().toUriString();
    }

    private static int pageNo(MultiValueMap<String, String> p) {
        try {
            return p.getFirst("page") == null ? 0 : Integer.parseInt(p.getFirst("page"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Filter filter(String url, MultiValueMap<String, String> p, Field... fields) {
        List<Field> list = new ArrayList<>();
        for (Field f : fields) {
            list.add(f.value(p.getFirst(f.name())));
        }
        return new Filter(url, list);
    }

    private List<String> ownerCodes(String tenantId) {
        return owners.findByTenantIdAndLifecycleStatus(tenantId, GovernedEntity.Lifecycle.ACTIVE).stream().map(InventoryOwner::getOwnerCode).sorted().toList();
    }

    private List<String> statusCodes(String tenantId) {
        return statuses.findByTenantIdAndLifecycleStatus(tenantId, GovernedEntity.Lifecycle.ACTIVE).stream().map(StockStatus::getStatusCode).sorted().toList();
    }

    private interface Command {
        String run();
    }

    private String command(RedirectAttributes redirect, String back, Supplier<String> target, Command command) {
        String go = back;
        try {
            String message = command.run();
            redirect.addFlashAttribute("flash", Flash.success(message));
            go = target == null ? back : target.get();
        } catch (ApiException e) {
            return UiSupport.redirectWithError(redirect, e, back);
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("flash", Flash.error(e.getMessage()));
        }
        return "redirect:" + go;
    }

    /** The same bean validation the REST API applies with @Valid. */
    private <T> T valid(T body) {
        Set<ConstraintViolation<T>> v = validator.validate(body);
        if (!v.isEmpty()) {
            throw new IllegalArgumentException(v.stream().map(c -> c.getPropertyPath() + ": " + c.getMessage()).sorted()
                    .collect(Collectors.joining("; ")));
        }
        return body;
    }

    private static String s(MultiValueMap<String, String> f, String name) {
        String v = f.getFirst(name);
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static BigDecimal dec(MultiValueMap<String, String> f, String name) {
        String v = s(f, name);
        try {
            return v == null ? null : new BigDecimal(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(name + ": '" + v + "' is not a number");
        }
    }

    private static Instant instant(MultiValueMap<String, String> f, String name) {
        String v = s(f, name);
        try {
            return v == null ? null : LocalDateTime.parse(v).toInstant(ZoneOffset.UTC);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException(name + ": use YYYY-MM-DDTHH:MM (UTC)");
        }
    }

    private static LocalDate date(MultiValueMap<String, String> f, String name) {
        String v = s(f, name);
        try {
            return v == null ? null : LocalDate.parse(v);
        } catch (java.time.format.DateTimeParseException e) {
            throw new IllegalArgumentException(name + ": use YYYY-MM-DD");
        }
    }

    private static List<String> lines(MultiValueMap<String, String> f, String name) {
        String v = s(f, name);
        return v == null ? null : Arrays.stream(v.split("[\\r\\n,;]+")).map(String::trim).filter(x -> !x.isEmpty()).toList();
    }

    private static String replayed(CommandRunner.Result r) {
        return r.replayed() ? " (this form was already submitted: nothing was posted twice)" : "";
    }

    // ------------------------------------------------------------------ balances

    @GetMapping("/ui/stock")
    public String stock(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.balances(c.tenant(), p.getFirst("facility"), p.getFirst("owner"), p.getFirst("item"),
                p.getFirst("location"), p.getFirst("lot"), p.getFirst("status"), p.getFirst("lpn"), "true".equals(p.getFirst("includeEmpty")),
                pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/stock", p, Field.text("facility", "Facility", false, null), Field.text("owner", "Owner", false, null),
                Field.text("item", "Item", false, null), Field.text("location", "Location", false, null), Field.text("lot", "Lot", false, null),
                Field.select("status", "Status", statusCodes(c.tenantId()), false, null), Field.text("lpn", "LPN", false, null),
                Field.select("includeEmpty", "Empty", List.of("true"), false, null)));
        model.addAttribute("tables", List.of(StockPage.linked("Balances", "one per facility, owner, item, location, unit, lot and status",
                page.content(), List.of("id", "facilityCode", "ownerCode", "itemCode", "locationCode", "lpn", "lotCode", "expiresOn", "statusCode",
                        "onHand", "allocated", "held", "available", "uom"),
                List.of("#", "Facility", "Owner", "Item", "Location", "LPN", "Lot", "Expires", "Status", "On hand", "Allocated", "Held", "Available", "UoM"),
                r -> "/ui/stock/" + r.get("id"))));
        pager(model, page, "/ui/stock", p);
        if (c.may(Permission.HANDLE_STOCK)) {
            model.addAttribute("forms", List.of(Form.of("receive", "Receive goods", "/ui/stock/receive", "Receive", "primary",
                    "Posts a RECEIVE. Lot-controlled items need a lot (created on first use); serial-numbered items one serial per unit; "
                            + "an LPN that does not exist yet becomes a new pallet at that location.",
                    Field.text("facilityCode", "Facility", true, "e.g. DC-CHI"),
                    Field.select("ownerCode", "Owner", ownerCodes(c.tenantId()), true, null),
                    Field.text("itemCode", "Item", true, "e.g. COLA-330-CAN"),
                    Field.text("locationCode", "Location barcode", true, "e.g. WH-CHI-PICK-A-A01-02-A"),
                    Field.number("quantity", "Quantity (base unit)", true, null),
                    Field.text("lotCode", "Lot", false, "lot-controlled items"),
                    Field.date("expiresOn", "Expires on", "new lots"),
                    Field.text("lpn", "LPN", false, "optional pallet / case"),
                    Field.select("statusCode", "Stock status", statusCodes(c.tenantId()), false, "default AVAILABLE"),
                    Field.area("serialNumbers", "Serial numbers", false, "one per line, serial-numbered items"),
                    Field.text("reference", "Reference", false, "ASN / delivery note"))));
        }
        return page(model, "Stock", "bi-boxes", "Balances are read-only: they change only through commands, each posting a ledger transaction. REST: /api/v1/stock-balances");
    }

    @PostMapping("/ui/stock/receive")
    public String receive(@RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        CommandRunner.Result[] out = new CommandRunner.Result[1];
        return command(redirect, "/ui/stock", () -> "/ui/transactions/" + queries.transactionById(tenant, out[0].id()).get("transactionNumber"), () -> {
            StockRequests.ReceiptRequest r = valid(new StockRequests.ReceiptRequest(s(f, "facilityCode"), s(f, "ownerCode"), s(f, "itemCode"),
                    s(f, "locationCode"), dec(f, "quantity"), null, s(f, "lotCode"), null, date(f, "expiresOn"), null, s(f, "lpn"), null,
                    s(f, "statusCode"), lines(f, "serialNumbers"), s(f, "reference"), null));
            out[0] = receiving.receive(tenant, r, s(f, "idem"), "UI");
            return "Received" + replayed(out[0]);
        });
    }

    @GetMapping("/ui/stock/{id}")
    public String balance(@PathVariable long id, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> b = queries.balance(c.tenant(), id);
        model.addAttribute("facts", StockPage.facts(b, Set.of()));
        List<Table> tables = new ArrayList<>();
        tables.add(StockPage.auto("Reserved for", null, b.get("allocations")));
        tables.add(StockPage.auto("Holds", null, b.get("holds")));
        PageResponse<Map<String, Object>> ledger = queries.balanceLedger(c.tenant(), id, 0, 50);
        tables.add(StockPage.table("Ledger", "newest first: every change of this balance", ledger.content(),
                List.of("transactionNumber", "type", "reasonCode", "occurredAt", "delta", "after", "actor"),
                List.of("Transaction", "Type", "Reason", "When (UTC)", "Change", "After", "By")));
        model.addAttribute("tables", tables);
        model.addAttribute("links", List.of(StockPage.map("text", "Everything at " + b.get("locationCode"), "url",
                "/ui/locations?facility=" + b.get("facilityCode") + "&barcode=" + b.get("locationCode"))));
        List<Form> forms = new ArrayList<>();
        String url = "/ui/stock/" + id;
        if (c.may(Permission.HANDLE_STOCK)) {
            forms.add(Form.of("move", "Move", url + "/move", "Move", "primary", "Only free (available) stock moves. Tick 'now' to post the MOVE at once; "
                            + "otherwise a movement request waits for confirmation at the destination.",
                    Field.text("toLocationCode", "To location", true, "barcode"), Field.text("toLpn", "Onto LPN", false, null),
                    Field.number("quantity", "Quantity", true, null), Field.select("confirm", "Move now", List.of("true", "false"), true, null).value("true"),
                    Field.area("serialNumbers", "Serial numbers", false, "serialized stock")));
        }
        if (c.may(Permission.SUPERVISE)) {
            forms.add(Form.of("adjust", "Ask for an adjustment", url + "/adjust", "Ask", "outline-primary",
                    "Posted only when a manager or inventory controller other than you approves it.",
                    Field.number("quantityDelta", "Change (+ found / - lost)", true, null), Field.text("reasonCode", "Reason", true, "e.g. DAMAGE, FOUND, LOST")));
        }
        if (c.may(Permission.HOLD)) {
            forms.add(Form.of("hold", "Hold", url + "/hold", "Hold", "warning", "Blocks free stock where it is; QUALITY holds are released by a second person.",
                    Field.select("holdType", "Type", InventoryHold.TYPES.stream().filter(t -> !"RECALL".equals(t)).toList(), true, null),
                    Field.text("reasonCode", "Reason", true, "e.g. QC_INSPECTION"), Field.number("quantity", "Quantity", false, "default: all available"),
                    Field.datetime("expiresAt", "Release automatically at (UTC)", null)));
            forms.add(Form.of("status", "Change stock status", url + "/status", "Change", "outline-warning", "Re-grades free stock (STATUS_CHANGE).",
                    Field.select("toStatusCode", "To status", statusCodes(c.tenantId()), true, null), Field.number("quantity", "Quantity", true, null),
                    Field.text("reasonCode", "Reason", true, "e.g. QC_PASSED, DAMAGED_IN_HANDLING"),
                    Field.area("serialNumbers", "Serial numbers", false, "serialized stock")));
        }
        model.addAttribute("forms", forms);
        model.addAttribute("back", "/ui/stock");
        return page(model, "Balance #" + id, "bi-box", b.get("itemCode") + " at " + b.get("locationCode") + " · REST: /api/v1/stock-balances/" + id);
    }

    @PostMapping("/ui/stock/{id}/{action:move|adjust|hold|status}")
    public String balanceCommand(@PathVariable long id, @PathVariable String action, @RequestParam MultiValueMap<String, String> f,
                                 HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String back = "/ui/stock/" + id;
        String key = s(f, "idem");
        String[] target = {back};
        return command(redirect, back, () -> target[0], () -> switch (action) {
            case "move" -> {
                CommandRunner.Result r = movements.request(tenant, valid(new StockRequests.MoveRequest(id, s(f, "toLocationCode"), s(f, "toLpn"),
                        dec(f, "quantity"), null, "true".equals(s(f, "confirm")), lines(f, "serialNumbers"))), key, "UI");
                Map<String, Object> m = queries.movementById(tenant, r.id());
                target[0] = "/ui/movements/" + m.get("movementNumber");
                yield "Movement " + m.get("movementNumber") + " is " + m.get("status") + replayed(r);
            }
            case "adjust" -> {
                CommandRunner.Result r = adjustments.request(tenant, valid(new StockRequests.AdjustmentRequestBody(id, dec(f, "quantityDelta"),
                        s(f, "reasonCode"))), key, "UI");
                Map<String, Object> a = queries.adjustmentById(tenant, r.id());
                target[0] = "/ui/adjustments/" + a.get("adjustmentNumber");
                yield "Adjustment " + a.get("adjustmentNumber") + " waits for approval" + replayed(r);
            }
            case "hold" -> {
                CommandRunner.Result r = quality.hold(tenant, valid(new StockRequests.HoldRequest(id, s(f, "holdType"), s(f, "reasonCode"),
                        dec(f, "quantity"), instant(f, "expiresAt"))), key, "UI");
                yield "Hold " + queries.holdById(tenant, r.id()).get("holdNumber") + " placed" + replayed(r);
            }
            default -> {
                CommandRunner.Result r = quality.changeStatus(tenant, valid(new StockRequests.StatusChangeRequest(id, s(f, "toStatusCode"),
                        dec(f, "quantity"), s(f, "reasonCode"), lines(f, "serialNumbers"))), key, "UI");
                target[0] = "/ui/transactions/" + queries.transactionById(tenant, r.id()).get("transactionNumber");
                yield "Status changed" + replayed(r);
            }
        });
    }

    // ------------------------------------------------------------------ availability and lookups

    @GetMapping("/ui/availability")
    public String availability(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        model.addAttribute("filter", filter("/ui/availability", p, Field.text("facility", "Facility", true, "e.g. DC-CHI"),
                Field.select("owner", "Owner", ownerCodes(c.tenantId()), false, null), Field.text("item", "Item", true, "e.g. MILK-WHOLE-1L")));
        if (s(p, "facility") != null && s(p, "item") != null) {
            Map<String, Object> a = queries.availability(c.tenant(), p.getFirst("facility"), p.getFirst("owner"), p.getFirst("item"));
            model.addAttribute("tables", List.of(
                    StockPage.table("Availability", "allocatable: free stock in statuses orders may reserve · sellable: available to promise (ATP)",
                            List.of(a), List.of("facilityCode", "ownerCode", "itemCode", "onHand", "allocated", "held", "available", "allocatable", "sellable"),
                            List.of("Facility", "Owner", "Item", "On hand", "Allocated", "Held", "Available", "Allocatable", "Sellable (ATP)")),
                    StockPage.auto("By stock status", null, a.get("byStatus")), StockPage.auto("By owner", null, a.get("byOwner"))));
        }
        return page(model, "Availability", "bi-graph-up", "How much of an item can be promised in a facility, for one owner or all of them. REST: /api/v1/availability");
    }

    @GetMapping("/ui/locations")
    public String location(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        model.addAttribute("filter", filter("/ui/locations", p, Field.text("facility", "Facility", true, "e.g. DC-CHI"),
                Field.text("barcode", "Location barcode", true, "e.g. WH-CHI-PICK-A-A02-01-A"), Field.text("serial", "or a serial number", false, null)));
        List<Table> tables = new ArrayList<>();
        if (s(p, "facility") != null && s(p, "barcode") != null) {
            Map<String, Object> l = queries.locationContents(c.tenant(), p.getFirst("facility"), p.getFirst("barcode"));
            tables.add(StockPage.auto("Balances at " + l.get("locationCode"), null, l.get("balances")));
            tables.add(StockPage.auto("Handling units", null, l.get("handlingUnits")));
        }
        if (s(p, "serial") != null) {
            tables.add(StockPage.auto("Serial " + p.getFirst("serial"), null, queries.serial(c.tenant(), p.getFirst("serial"))));
        }
        model.addAttribute("tables", tables);
        return page(model, "Where is it?", "bi-geo-alt", "Contents of a location, or where a serial number is. REST: /api/v1/locations/{barcode}/contents, /api/v1/serials/{sn}");
    }

    @GetMapping("/ui/lots/{id}/trace")
    public String lotTrace(@PathVariable long id, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> t = queries.lotTrace(c.tenant(), id);
        model.addAttribute("facts", StockPage.facts(t, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("Where it is now", null, t.get("balances")),
                StockPage.auto("Every transaction that touched it", null, t.get("transactions"))));
        model.addAttribute("back", "/ui/ref/lots/" + id);
        return page(model, "Lot " + t.get("lotCode"), "bi-diagram-3", t.get("itemCode") + " · REST: /api/v1/lots/" + id + "/trace");
    }

    @GetMapping("/ui/handling-units/{id}/contents")
    public String unit(@PathVariable long id, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> u = queries.unitContents(c.tenant(), id);
        model.addAttribute("facts", StockPage.facts(u, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("On this unit", null, u.get("balances"))));
        if (c.may(Permission.HANDLE_STOCK)) {
            model.addAttribute("forms", List.of(Form.of("moveUnit", "Move the unit", "/ui/handling-units/" + id + "/move", "Move", "primary",
                    "Moves the unit, the units on it and all their stock (HU_MOVE); refused while any of it is reserved or held.",
                    Field.text("toLocationCode", "To location", true, "barcode"))));
        }
        model.addAttribute("back", "/ui/ref/handling-units/" + id);
        return page(model, "Unit " + u.get("lpn"), "bi-box2", u.get("huType") + " · REST: /api/v1/handling-units/" + id + "/contents");
    }

    @PostMapping("/ui/handling-units/{id}/move")
    public String moveUnit(@PathVariable long id, @RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String back = "/ui/handling-units/" + id + "/contents";
        return command(redirect, back, null, () -> "Unit moved" + replayed(movements.moveUnit(tenant, id,
                valid(new StockRequests.MoveUnitRequest(s(f, "toLocationCode"))), s(f, "idem"), "UI")));
    }

    // ------------------------------------------------------------------ transactions

    @GetMapping("/ui/transactions")
    public String transactions(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.transactions(c.tenant(), p.getFirst("type"), null, null, p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/transactions", p, Field.select("type", "Type",
                Arrays.stream(InventoryTransaction.Type.values()).map(Enum::name).toList(), false, null), Field.text("q", "Number, reason or actor", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Ledger transactions", "append-only: corrected by reversal, never edited", page.content(),
                List.of("transactionNumber", "type", "reasonCode", "occurredAt", "lines", "actor"),
                List.of("Transaction", "Type", "Reason", "When (UTC)", "Lines", "By"))));
        pager(model, page, "/ui/transactions", p);
        return page(model, "Transactions", "bi-journal-text", "Every stock change. REST: /api/v1/transactions");
    }

    @GetMapping("/ui/transactions/{number}")
    public String transaction(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> t = queries.transaction(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(t, Set.of()));
        model.addAttribute("tables", List.of(StockPage.table("Lines", "before + change = after, per balance", listOf(t.get("lines")),
                List.of("line", "balanceId", "itemCode", "locationCode", "lpn", "lotCode", "statusCode", "delta", "before", "after"),
                List.of("#", "Balance", "Item", "Location", "LPN", "Lot", "Status", "Change", "Before", "After"))));
        InventoryTransaction.Type type = InventoryTransaction.Type.valueOf((String) t.get("type"));
        if (c.may(Permission.CONTROL) && type.reversible() && t.get("reversedBy") == null) {
            model.addAttribute("forms", List.of(Form.of("reverse", "Reverse", "/ui/transactions/" + number + "/reverse", "Post reversal", "danger",
                    "Posts the exact opposite of this transaction (REVERSAL). Refused if the stock has moved on since.",
                    Field.text("reasonCode", "Reason", true, "e.g. WRONG_ITEM, WRONG_LOCATION"))));
        }
        model.addAttribute("back", "/ui/transactions");
        return page(model, "Transaction " + t.get("transactionNumber"), "bi-journal-text", t.get("type") + " · REST: /api/v1/transactions/" + number);
    }

    @PostMapping("/ui/transactions/{number}/reverse")
    public String reverse(@PathVariable String number, @RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String[] target = {"/ui/transactions/" + number};
        return command(redirect, target[0], () -> target[0], () -> {
            CommandRunner.Result r = control.reverse(tenant, number, valid(new StockRequests.ReverseRequest(s(f, "reasonCode"))), s(f, "idem"), "UI");
            target[0] = "/ui/transactions/" + queries.transactionById(tenant, r.id()).get("transactionNumber");
            return "Reversed" + replayed(r);
        });
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOf(Object o) {
        return o instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    // ------------------------------------------------------------------ movements

    @GetMapping("/ui/movements")
    public String movementList(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.movements(c.tenant(), p.getFirst("status"), p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/movements", p, Field.select("status", "Status", List.of("OPEN", "PARTIALLY_CONFIRMED", "COMPLETED", "CANCELLED"),
                false, null), Field.text("q", "Number, location or task", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Movements", "start one from a balance", page.content(),
                List.of("movementNumber", "status", "source", "toLocationCode", "toLpn", "requested", "confirmed", "open", "createdBy"),
                List.of("Movement", "Status", "From", "To", "Onto", "Requested", "Confirmed", "Open", "By"))));
        pager(model, page, "/ui/movements", p);
        return page(model, "Movements", "bi-arrow-left-right", "Requested and confirmed moves. REST: /api/v1/movements");
    }

    @GetMapping("/ui/movements/{number}")
    public String movement(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> m = queries.movement(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(m, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("Confirmations", null, m.get("confirmations"))));
        String st = (String) m.get("status");
        if (c.may(Permission.HANDLE_STOCK) && ("OPEN".equals(st) || "PARTIALLY_CONFIRMED".equals(st))) {
            String url = "/ui/movements/" + number;
            model.addAttribute("forms", List.of(
                    Form.of("confirm", "Confirm arrival", url + "/confirm", "Confirm", "primary", "Posts the MOVE for what arrived.",
                            Field.number("quantity", "Quantity", false, "default: all that is open"), Field.area("serialNumbers", "Serial numbers", false, null)),
                    Form.of("cancel", "Cancel", url + "/cancel", "Cancel movement", "outline-danger", null, Field.text("comment", "Why", false, null))));
        }
        model.addAttribute("back", "/ui/movements");
        return page(model, "Movement " + number, "bi-arrow-left-right", "REST: /api/v1/movements/" + number);
    }

    @PostMapping("/ui/movements/{number}/{action:confirm|cancel}")
    public String movementCommand(@PathVariable String number, @PathVariable String action, @RequestParam MultiValueMap<String, String> f,
                                  HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String back = "/ui/movements/" + number;
        return command(redirect, back, null, () -> {
            if ("cancel".equals(action)) {
                movements.cancel(tenant, number, s(f, "comment"));
                return "Movement cancelled";
            }
            CommandRunner.Result r = movements.confirm(tenant, number, valid(new StockRequests.ConfirmRequest(dec(f, "quantity"), lines(f, "serialNumbers"))),
                    s(f, "idem"), "UI");
            return "Confirmed: movement is " + queries.movementById(tenant, r.id()).get("status") + replayed(r);
        });
    }

    // ------------------------------------------------------------------ allocations

    @GetMapping("/ui/allocations")
    public String allocationList(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.allocations(c.tenant(), p.getFirst("status"), p.getFirst("facility"), p.getFirst("item"),
                p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/allocations", p, Field.select("status", "Status", List.of("ALLOCATED", "PARTIALLY_ALLOCATED",
                "PARTIALLY_CONSUMED", "CONSUMED", "RELEASED", "EXPIRED"), false, null), Field.text("facility", "Facility", false, null),
                Field.text("item", "Item", false, null), Field.text("q", "Key or demand", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Allocations", null, page.content(),
                List.of("allocationKey", "status", "facilityCode", "ownerCode", "itemCode", "demandType", "demandRef", "requested", "reserved", "short",
                        "issued", "released", "open", "expiresAt"),
                List.of("Key", "Status", "Facility", "Owner", "Item", "Demand", "Order", "Requested", "Reserved", "Short", "Issued", "Released", "Open", "Expires"))));
        pager(model, page, "/ui/allocations", p);
        if (c.may(Permission.ALLOCATE)) {
            model.addAttribute("forms", List.of(Form.of("allocate", "Reserve stock", "/ui/allocations/new", "Allocate", "primary",
                    "FEFO for items with expiry rotation, otherwise oldest stock first; only allocatable statuses at reservable locations, never expired lots.",
                    Field.text("facilityCode", "Facility", true, "e.g. DC-CHI"), Field.select("ownerCode", "Owner", ownerCodes(c.tenantId()), true, null),
                    Field.text("itemCode", "Item", true, null), Field.number("quantity", "Quantity", true, null),
                    Field.select("demandType", "Demand type", AllocationService.DEMAND_TYPES, true, null),
                    Field.text("demandRef", "Order", true, "e.g. SO-1001"), Field.text("demandLineRef", "Order line", true, "e.g. 10"),
                    Field.text("allocationKey", "Allocation key", true, "unique per demand line, e.g. SO-1001-10"),
                    Field.select("allowPartial", "Partial allowed", List.of("true", "false"), true, null).value("true"),
                    Field.datetime("expiresAt", "Release automatically at (UTC)", null), Field.text("lotCode", "Only lot", false, null))));
        }
        return page(model, "Allocations", "bi-bookmark-check", "Stock reserved for orders. REST: /api/v1/allocations");
    }

    @PostMapping("/ui/allocations/new")
    public String allocate(@RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String[] target = {"/ui/allocations"};
        return command(redirect, "/ui/allocations", () -> target[0], () -> {
            CommandRunner.Result r = allocations.allocate(tenant, valid(new StockRequests.AllocationRequest(s(f, "facilityCode"), s(f, "ownerCode"),
                    s(f, "itemCode"), dec(f, "quantity"), s(f, "demandType"), s(f, "demandRef"), s(f, "demandLineRef"), s(f, "allocationKey"),
                    !"false".equals(s(f, "allowPartial")), instant(f, "expiresAt"), s(f, "lotCode"))), s(f, "idem"), "UI");
            Map<String, Object> a = queries.allocationById(tenant, r.id());
            target[0] = "/ui/allocations/" + a.get("allocationKey");
            return "Allocation " + a.get("allocationKey") + ": " + a.get("status") + ", reserved " + a.get("reserved") + replayed(r);
        });
    }

    @GetMapping("/ui/allocations/{key}")
    public String allocation(@PathVariable String key, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> a = queries.allocation(c.tenant(), key);
        model.addAttribute("facts", StockPage.facts(a, Set.of()));
        model.addAttribute("tables", List.of(StockPage.table("Reserved on", null, listOf(a.get("lines")),
                List.of("balance", "reserved", "issued", "released", "open"), List.of("Balance", "Reserved", "Issued", "Released", "Open"))));
        List<Form> forms = new ArrayList<>();
        boolean open = List.of("ALLOCATED", "PARTIALLY_ALLOCATED", "PARTIALLY_CONSUMED").contains(a.get("status"));
        String url = "/ui/allocations/" + key;
        if (open && c.may(Permission.HANDLE_STOCK)) {
            forms.add(Form.of("issue", "Issue (picked and shipped)", url + "/issue", "Issue", "primary", "Takes reserved stock off hand (ISSUE).",
                    Field.number("quantity", "Quantity", false, "default: everything still reserved"), Field.area("serialNumbers", "Serial numbers", false, null)));
        }
        if (open && c.may(Permission.ALLOCATE)) {
            forms.add(Form.of("release", "Release", url + "/release", "Release", "outline-danger", "Gives reserved stock back (RELEASE_ALLOCATION).",
                    Field.number("quantity", "Quantity", false, "default: everything still reserved"), Field.text("reasonCode", "Reason", false, "default CANCELLED")));
        }
        model.addAttribute("forms", forms);
        model.addAttribute("back", "/ui/allocations");
        return page(model, "Allocation " + key, "bi-bookmark-check", a.get("demandType") + " " + a.get("demandRef") + " · REST: /api/v1/allocations/" + key);
    }

    @PostMapping("/ui/allocations/{key}/{action:issue|release}")
    public String allocationCommand(@PathVariable String key, @PathVariable String action, @RequestParam MultiValueMap<String, String> f,
                                    HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        return command(redirect, "/ui/allocations/" + key, null, () -> {
            CommandRunner.Result r = "issue".equals(action)
                    ? allocations.issue(tenant, key, valid(new StockRequests.IssueRequest(dec(f, "quantity"), null, lines(f, "serialNumbers"))), s(f, "idem"), "UI")
                    : allocations.release(tenant, key, valid(new StockRequests.ReleaseRequest(dec(f, "quantity"), s(f, "reasonCode"), null)), s(f, "idem"), "UI");
            return ("issue".equals(action) ? "Issued" : "Released") + ": allocation is " + queries.allocationById(tenant, r.id()).get("status") + replayed(r);
        });
    }

    // ------------------------------------------------------------------ holds

    @GetMapping("/ui/holds")
    public String holdList(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.holds(c.tenant(), p.getFirst("status"), p.getFirst("type"), p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/holds", p, Field.select("status", "Status", List.of("ACTIVE", "PARTIALLY_RELEASED", "RELEASED"), false, null),
                Field.select("type", "Type", InventoryHold.TYPES, false, null), Field.text("q", "Number or reason", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Holds", "place one from a balance", page.content(),
                List.of("holdNumber", "status", "holdType", "reasonCode", "balance", "quantity", "remaining", "expiresAt", "createdBy"),
                List.of("Hold", "Status", "Type", "Reason", "Balance", "Held", "Still held", "Expires", "By"))));
        pager(model, page, "/ui/holds", p);
        return page(model, "Holds", "bi-lock", "Blocked stock. REST: /api/v1/holds");
    }

    @GetMapping("/ui/holds/{number}")
    public String hold(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> h = queries.hold(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(h, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("Releases", null, h.get("releases"))));
        if (c.may(Permission.HOLD) && !"RELEASED".equals(h.get("status")) && !"RECALL".equals(h.get("holdType"))) {
            model.addAttribute("forms", List.of(Form.of("release", "Release", "/ui/holds/" + number + "/release", "Release", "primary",
                    Boolean.TRUE.equals(h.get("needsSecondPerson")) ? "A " + h.get("holdType") + " hold is released by someone other than who placed it." : null,
                    Field.number("quantity", "Quantity", false, "default: all still held"), Field.text("reasonCode", "Reason", true, "e.g. QC_PASSED"))));
        }
        model.addAttribute("back", "/ui/holds");
        return page(model, "Hold " + number, "bi-lock", h.get("holdType") + " · REST: /api/v1/holds/" + number);
    }

    @PostMapping("/ui/holds/{number}/release")
    public String releaseHold(@PathVariable String number, @RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        return command(redirect, "/ui/holds/" + number, null, () -> {
            CommandRunner.Result r = quality.release(tenant, number, valid(new StockRequests.HoldReleaseRequest(dec(f, "quantity"), s(f, "reasonCode"))),
                    s(f, "idem"), "UI");
            return "Hold is " + queries.holdById(tenant, r.id()).get("status") + replayed(r);
        });
    }

    // ------------------------------------------------------------------ adjustments

    @GetMapping("/ui/adjustments")
    public String adjustmentList(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        String status = p.containsKey("status") ? p.getFirst("status") : "PENDING_APPROVAL";
        PageResponse<Map<String, Object>> page = queries.adjustments(c.tenant(), status, p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/adjustments", p, Field.select("status", "Status", List.of("PENDING_APPROVAL", "APPROVED", "REJECTED"),
                false, null).value(status), Field.text("q", "Number, reason or requester", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Adjustments", "approved by someone other than the requester", page.content(),
                List.of("adjustmentNumber", "status", "balance", "quantityDelta", "reasonCode", "requestedBy", "requestedAt", "mine"),
                List.of("Adjustment", "Status", "Balance", "Change", "Reason", "Requested by", "When (UTC)", "Mine"))));
        pager(model, page, "/ui/adjustments", p);
        return page(model, "Adjustments", "bi-plus-slash-minus", "Corrections of on hand waiting for, or past, approval. REST: /api/v1/adjustments");
    }

    @GetMapping("/ui/adjustments/{number}")
    public String adjustment(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> a = queries.adjustment(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(a, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("Decisions", null, a.get("decisions"))));
        if (c.may(Permission.APPROVE_ADJUSTMENT) && "PENDING_APPROVAL".equals(a.get("status")) && !Boolean.TRUE.equals(a.get("mine"))) {
            String url = "/ui/adjustments/" + number;
            model.addAttribute("forms", List.of(
                    Form.of("approve", "Approve", url + "/approve", "Approve and post", "success", "Posts the ADJUST transaction.", Field.text("comment", "Comment", false, null)),
                    Form.of("reject", "Reject", url + "/reject", "Reject", "outline-danger", null, Field.text("comment", "Why", true, null))));
        }
        model.addAttribute("back", "/ui/adjustments");
        return page(model, "Adjustment " + number, "bi-plus-slash-minus", "REST: /api/v1/adjustments/" + number);
    }

    @PostMapping("/ui/adjustments/{number}/{action:approve|reject}")
    public String decideAdjustment(@PathVariable String number, @PathVariable String action, @RequestParam MultiValueMap<String, String> f,
                                   HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        return command(redirect, "/ui/adjustments/" + number, null, () -> {
            if ("approve".equals(action)) {
                adjustments.approve(tenant, number, s(f, "comment"));
                return "Approved and posted";
            }
            adjustments.reject(tenant, number, s(f, "comment"));
            return "Rejected";
        });
    }

    // ------------------------------------------------------------------ counts

    @GetMapping("/ui/counts")
    public String countList(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.countPlans(c.tenant(), p.getFirst("status"), p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/counts", p, Field.select("status", "Status", List.of("PLANNED", "RELEASED", "CLOSED", "CANCELLED"), false, null),
                Field.text("q", "Number or facility", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Counts", null, page.content(),
                List.of("planNumber", "status", "facilityCode", "countType", "tasks", "counted", "scheduledAt", "createdBy"),
                List.of("Count", "Status", "Facility", "Type", "Locations", "Counted", "Scheduled", "By"))));
        pager(model, page, "/ui/counts", p);
        if (c.may(Permission.SUPERVISE)) {
            model.addAttribute("forms", List.of(Form.of("plan", "Plan a count", "/ui/counts/new", "Plan", "primary",
                    "One task per location. BLIND counts never show counters the system quantity.",
                    Field.text("facilityCode", "Facility", true, "e.g. DC-CHI"), Field.select("countType", "Type", CountPlan.TYPES, true, null),
                    Field.area("locationCodes", "Location barcodes", true, "one per line"), Field.text("itemCode", "Only item", false, null),
                    Field.datetime("scheduledAt", "Scheduled (UTC)", null))));
        }
        return page(model, "Counts", "bi-123", "Cycle, full, spot and blind counts. REST: /api/v1/count-plans");
    }

    @PostMapping("/ui/counts/new")
    public String planCount(@RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String[] target = {"/ui/counts"};
        return command(redirect, "/ui/counts", () -> target[0], () -> {
            CommandRunner.Result r = counts.plan(tenant, valid(new StockRequests.CountPlanRequest(s(f, "facilityCode"), s(f, "countType"),
                    instant(f, "scheduledAt"), lines(f, "locationCodes") == null ? List.of() : lines(f, "locationCodes"), s(f, "itemCode"))), s(f, "idem"), "UI");
            String n = (String) queries.countPlanById(tenant, r.id()).get("planNumber");
            target[0] = "/ui/counts/" + n;
            return "Count " + n + " planned; release it to the floor" + replayed(r);
        });
    }

    @GetMapping("/ui/counts/{number}")
    public String countPlan(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> p = queries.countPlan(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(p, Set.of()));
        List<Map<String, Object>> rows = new ArrayList<>();
        List<String> openTasks = new ArrayList<>();
        List<String> openVariances = new ArrayList<>();
        for (Map<String, Object> t : listOf(p.get("taskList"))) {
            if (List.of("OPEN", "RECOUNT", "COUNTED").contains(t.get("status"))) {
                openTasks.add(t.get("taskId") + " " + t.get("locationCode"));
            }
            List<Map<String, Object>> obs = listOf(t.get("observations"));
            if (obs.isEmpty()) {
                rows.add(StockPage.map("taskId", t.get("taskId"), "locationCode", t.get("locationCode"), "taskStatus", t.get("status")));
            }
            for (Map<String, Object> o : obs) {
                Map<String, Object> r = StockPage.map("taskId", t.get("taskId"), "locationCode", t.get("locationCode"), "taskStatus", t.get("status"));
                r.putAll(o);
                rows.add(r);
                if ("OPEN".equals(o.get("varianceStatus"))) {
                    openVariances.add(o.get("varianceId") + " " + o.get("itemCode") + " @ " + t.get("locationCode"));
                }
            }
        }
        model.addAttribute("tables", List.of(StockPage.table("Tasks and counts", Boolean.TRUE.equals(p.get("systemQuantitiesHidden"))
                        ? "blind count: system quantities are hidden from you" : null, rows,
                List.of("taskId", "locationCode", "taskStatus", "round", "ownerCode", "itemCode", "lotCode", "lpn", "statusCode", "counted", "systemQty",
                        "variance", "varianceId", "varianceStatus", "adjustmentNumber", "countedBy"),
                List.of("Task", "Location", "Task status", "Round", "Owner", "Item", "Lot", "LPN", "Status", "Counted", "System", "Variance", "Variance #",
                        "Variance status", "Adjustment", "By"))));
        List<Form> forms = new ArrayList<>();
        String url = "/ui/counts/" + number;
        String st = (String) p.get("status");
        if ("RELEASED".equals(st) && c.may(Permission.HANDLE_STOCK) && !openTasks.isEmpty()) {
            forms.add(Form.of("observe", "Record a count", url + "/observe", "Record", "primary",
                    "One line per owner / item / lot / status / unit found at the location. Recording it again starts a new round.",
                    Field.select("task", "Task", openTasks, true, null), Field.select("ownerCode", "Owner", ownerCodes(c.tenantId()), true, null),
                    Field.text("itemCode", "Item", true, null), Field.text("lotCode", "Lot", false, null),
                    Field.select("statusCode", "Status", statusCodes(c.tenantId()), false, "default AVAILABLE"), Field.text("lpn", "LPN", false, null),
                    Field.number("quantity", "Counted", true, null)));
        }
        if (c.may(Permission.SUPERVISE)) {
            if ("PLANNED".equals(st)) {
                forms.add(Form.of("release", "Release to the floor", url + "/release", "Release", "primary", null));
            }
            if ("RELEASED".equals(st)) {
                forms.add(Form.of("close", "Close", url + "/close", "Close count", "success",
                        "All tasks must be counted; stock nobody reported at a counted location becomes a zero count (a variance)."));
            }
            if (!openVariances.isEmpty()) {
                forms.add(Form.of("variance", "Decide a variance", url + "/variance", "Decide", "warning",
                        "Accept asks for the adjustment (approved by someone else); reject sends the location for a recount.",
                        Field.select("variance", "Variance", openVariances, true, null), Field.select("decision", "Decision", List.of("accept", "reject"), true, null),
                        Field.text("comment", "Comment", false, null)));
            }
            if ("PLANNED".equals(st) || "RELEASED".equals(st)) {
                forms.add(Form.of("cancel", "Cancel", url + "/cancel", "Cancel count", "outline-danger", null, Field.text("comment", "Why", false, null)));
            }
        }
        model.addAttribute("forms", forms);
        model.addAttribute("back", "/ui/counts");
        return page(model, "Count " + number, "bi-123", p.get("countType") + " count in " + p.get("facilityCode") + " · REST: /api/v1/count-plans/" + number);
    }

    @PostMapping("/ui/counts/{number}/{action:observe|release|close|cancel|variance}")
    public String countCommand(@PathVariable String number, @PathVariable String action, @RequestParam MultiValueMap<String, String> f,
                               HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        return command(redirect, "/ui/counts/" + number, null, () -> switch (action) {
            case "observe" -> {
                long task = Long.parseLong(s(f, "task").split(" ")[0]);
                CommandRunner.Result r = counts.observe(tenant, task, valid(new StockRequests.ObservationRequest(s(f, "ownerCode"), s(f, "itemCode"),
                        s(f, "lotCode"), s(f, "statusCode"), s(f, "lpn"), dec(f, "quantity"))), s(f, "idem"), "UI");
                yield "Count recorded" + replayed(r);
            }
            case "release" -> {
                counts.release(tenant, number);
                yield "Released to the floor";
            }
            case "close" -> {
                counts.close(tenant, number);
                yield "Count closed";
            }
            case "cancel" -> {
                counts.cancel(tenant, number, s(f, "comment"));
                yield "Count cancelled";
            }
            default -> {
                long variance = Long.parseLong(s(f, "variance").split(" ")[0]);
                if ("accept".equals(s(f, "decision"))) {
                    counts.accept(tenant, variance, s(f, "comment"));
                    yield "Variance accepted: an adjustment waits for approval";
                }
                counts.reject(tenant, variance, s(f, "comment"));
                yield "Variance rejected: the location will be recounted";
            }
        });
    }

    // ------------------------------------------------------------------ recalls

    @GetMapping("/ui/recalls")
    public String recallList(@RequestParam MultiValueMap<String, String> p, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        PageResponse<Map<String, Object>> page = queries.recalls(c.tenant(), p.getFirst("status"), p.getFirst("q"), pageNo(p), 50);
        model.addAttribute("filter", filter("/ui/recalls", p, Field.select("status", "Status", List.of("OPEN", "LIFTED", "CLOSED"), false, null),
                Field.text("q", "Number or item", false, null)));
        model.addAttribute("tables", List.of(StockPage.table("Recalls", null, page.content(),
                List.of("recallNumber", "status", "ownerCode", "itemCode", "lotCode", "held", "initiatedAt", "createdBy"),
                List.of("Recall", "Status", "Owner", "Item", "Lot", "Held", "Opened", "By"))));
        pager(model, page, "/ui/recalls", p);
        if (c.may(Permission.RECALL)) {
            model.addAttribute("forms", List.of(Form.of("recall", "Open a recall", "/ui/recalls/new", "Open recall", "danger",
                    "Holds every free unit of the item (or lot) in every facility; reserved stock is reported so the orders can be stopped.",
                    Field.select("ownerCode", "Owner", ownerCodes(c.tenantId()), true, null), Field.text("itemCode", "Item", true, null),
                    Field.text("lotCode", "Lot", false, "empty: every lot"), Field.text("reasonCode", "Reason", true, "e.g. SUPPLIER_RECALL"))));
        }
        return page(model, "Recalls", "bi-exclamation-octagon", "REST: /api/v1/recalls");
    }

    @PostMapping("/ui/recalls/new")
    public String openRecall(@RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String[] target = {"/ui/recalls"};
        return command(redirect, "/ui/recalls", () -> target[0], () -> {
            CommandRunner.Result r = recalls.open(tenant, valid(new StockRequests.RecallRequest(s(f, "ownerCode"), s(f, "itemCode"), s(f, "lotCode"),
                    s(f, "reasonCode"))), s(f, "idem"), "UI");
            Map<String, Object> rc = queries.recallById(tenant, r.id());
            target[0] = "/ui/recalls/" + rc.get("recallNumber");
            return "Recall " + rc.get("recallNumber") + " opened, " + rc.get("held") + " held" + replayed(r);
        });
    }

    @GetMapping("/ui/recalls/{number}")
    public String recall(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> r = queries.recall(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(r, Set.of()));
        model.addAttribute("tables", List.of(StockPage.table("Held stock", null, listOf(r.get("lines")),
                List.of("balance", "held", "holdNumber", "holdStatus"), List.of("Balance", "Held", "Hold", "Hold status"))));
        if (c.may(Permission.RECALL) && "OPEN".equals(r.get("status"))) {
            String url = "/ui/recalls/" + number;
            model.addAttribute("forms", List.of(
                    Form.of("lift", "Lift", url + "/lift", "Lift recall", "success", "Releases its holds. Someone other than who opened it.",
                            Field.text("comment", "Comment", false, null)),
                    Form.of("close", "Close", url + "/close", "Close recall", "danger", "SCRAP / RETURN_TO_SUPPLIER take the held stock off hand.",
                            Field.select("disposition", "Disposition", List.of("SCRAP", "RETURN_TO_SUPPLIER", "KEEP_HELD"), true, null),
                            Field.text("comment", "Comment", false, null))));
        }
        model.addAttribute("back", "/ui/recalls");
        return page(model, "Recall " + number, "bi-exclamation-octagon", r.get("itemCode") + " · REST: /api/v1/recalls/" + number);
    }

    @PostMapping("/ui/recalls/{number}/{action:lift|close}")
    public String recallCommand(@PathVariable String number, @PathVariable String action, @RequestParam MultiValueMap<String, String> f,
                                HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        return command(redirect, "/ui/recalls/" + number, null, () -> {
            if ("lift".equals(action)) {
                recalls.lift(tenant, number, s(f, "comment"));
                return "Recall lifted";
            }
            recalls.close(tenant, number, valid(new StockRequests.RecallCloseRequest(s(f, "disposition"), s(f, "comment"))));
            return "Recall closed";
        });
    }

    // ------------------------------------------------------------------ control

    @GetMapping("/ui/control")
    public String controlPage(HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        model.addAttribute("tables", List.of(
                StockPage.linked("Snapshots", null, queries.snapshots(c.tenant(), null, 0, 20).content(),
                        List.of("id", "facilityCode", "snapshotAt", "lines", "createdBy"), List.of("#", "Facility", "Taken at (UTC)", "Balances", "By"),
                        r -> "/ui/snapshots/" + r.get("id")),
                StockPage.table("Reconciliations", null, queries.reconciliations(c.tenant(), null, 0, 20).content(),
                        List.of("runNumber", "status", "facilityCode", "sourceSystem", "lineCount", "mismatched", "finishedAt", "createdBy"),
                        List.of("Run", "Status", "Facility", "Compared with", "Lines", "Mismatched", "Finished", "By"))));
        if (c.may(Permission.CONTROL)) {
            model.addAttribute("forms", List.of(
                    Form.of("snapshot", "Take a snapshot", "/ui/control/snapshot", "Take snapshot", "primary", "Freezes every balance of the facility now.",
                            Field.text("facilityCode", "Facility", true, "e.g. DC-CHI")),
                    Form.of("reconcile", "Reconcile with another system", "/ui/control/reconcile", "Compare", "primary",
                            "Their on hand per owner and item, one 'OWNER,ITEM,QTY' per line; anything we hold that they do not list counts as 0 for them.",
                            Field.text("facilityCode", "Facility", true, "e.g. DC-CHI"), Field.text("sourceSystem", "Their system", true, "e.g. ERP"),
                            Field.area("lines", "Lines", true, "ACME-US,COLA-330-CAN,588"))));
        }
        return page(model, "Control", "bi-clipboard-check", "Snapshots, reconciliations and reversals (inventory controller). REST: /api/v1/snapshots, /api/v1/reconciliations");
    }

    @PostMapping("/ui/control/{action:snapshot|reconcile}")
    public String controlCommand(@PathVariable String action, @RequestParam MultiValueMap<String, String> f, HttpSession session, RedirectAttributes redirect) {
        String tenant = (String) session.getAttribute(InventoryUiController.SCOPE);
        String[] target = {"/ui/control"};
        return command(redirect, "/ui/control", () -> target[0], () -> {
            if ("snapshot".equals(action)) {
                CommandRunner.Result r = control.snapshot(tenant, valid(new StockRequests.SnapshotRequest(s(f, "facilityCode"))), s(f, "idem"), "UI");
                target[0] = "/ui/snapshots/" + r.id();
                return "Snapshot taken" + replayed(r);
            }
            List<StockRequests.ReconciliationLine> list = new ArrayList<>();
            String raw = s(f, "lines");
            for (String line : raw == null ? new String[0] : raw.split("\\R")) {
                if (line.isBlank()) {
                    continue;
                }
                String[] p = line.split("[,;\\t]");
                if (p.length != 3) {
                    throw new IllegalArgumentException("lines: '" + line.trim() + "' is not OWNER,ITEM,QTY");
                }
                try {
                    list.add(new StockRequests.ReconciliationLine(p[0].trim().toUpperCase(Locale.ROOT), p[1].trim().toUpperCase(Locale.ROOT),
                            new BigDecimal(p[2].trim())));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("lines: '" + p[2].trim() + "' is not a quantity");
                }
            }
            CommandRunner.Result r = control.reconcile(tenant, valid(new StockRequests.ReconciliationRequest(s(f, "facilityCode"), s(f, "sourceSystem"), list)),
                    s(f, "idem"), "UI");
            Map<String, Object> run = queries.reconciliationById(tenant, r.id());
            target[0] = "/ui/reconciliations/" + run.get("runNumber");
            return "Reconciliation " + run.get("runNumber") + ": " + run.get("status") + replayed(r);
        });
    }

    @GetMapping("/ui/snapshots/{id}")
    public String snapshot(@PathVariable long id, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> s = queries.snapshot(c.tenant(), id);
        model.addAttribute("facts", StockPage.facts(s, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("Balances at that moment", null, s.get("balances"))));
        model.addAttribute("back", "/ui/control");
        return page(model, "Snapshot #" + id, "bi-camera", s.get("facilityCode") + " · REST: /api/v1/snapshots/" + id);
    }

    @GetMapping("/ui/reconciliations/{number}")
    public String reconciliation(@PathVariable String number, HttpSession session, Model model) {
        Ctx c = ctx(session, model);
        Map<String, Object> r = queries.reconciliation(c.tenant(), number);
        model.addAttribute("facts", StockPage.facts(r, Set.of()));
        model.addAttribute("tables", List.of(StockPage.auto("Lines", "difference = theirs - ours", r.get("lines"))));
        model.addAttribute("back", "/ui/control");
        return page(model, "Reconciliation " + number, "bi-arrow-repeat", "REST: /api/v1/reconciliations/" + number);
    }

    static List<String> huTypes() {
        return HandlingUnitHandler.TYPES;
    }

    static PageRequest firstPage() {
        return PageRequest.of(0, 50);
    }
}
