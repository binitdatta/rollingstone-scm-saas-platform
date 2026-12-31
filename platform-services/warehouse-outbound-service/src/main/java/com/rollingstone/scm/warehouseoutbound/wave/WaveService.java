package com.rollingstone.scm.warehouseoutbound.wave;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import com.rollingstone.scm.warehouseoutbound.change.BusinessAudit;
import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.json.JsonSupport;
import com.rollingstone.scm.warehouseoutbound.common.security.Permission;
import com.rollingstone.scm.warehouseoutbound.common.web.PageResponse;
import com.rollingstone.scm.warehouseoutbound.common.web.Paging;
import com.rollingstone.scm.warehouseoutbound.engine.BodyCheck;
import com.rollingstone.scm.warehouseoutbound.engine.CommandRunner;
import com.rollingstone.scm.warehouseoutbound.engine.Numbers;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundJournal;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundService;
import com.rollingstone.scm.warehouseoutbound.model.GovernedEntity;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundHold;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundLine;
import com.rollingstone.scm.warehouseoutbound.outbound.OutboundOrder;
import com.rollingstone.scm.warehouseoutbound.picking.PickWork;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices;
import com.rollingstone.scm.warehouseoutbound.remote.RemoteServices.WaveTemplateInfo;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;

import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.CODE;
import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.CODE_MESSAGE;
import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.EXTERNAL;
import static com.rollingstone.scm.warehouseoutbound.catalog.Requests.EXTERNAL_MESSAGE;

/**
 * Waves: outbound orders of one facility that go to picking together. A supervisor plans a wave from the orders waiting
 * for release (chosen one by one, or the most urgent first up to a limit) and releases it. Every order is released the
 * way it is released alone, each in its own transaction: one that cannot go (on hold, cancelled meanwhile) is REFUSED
 * with the reason and is free for the next wave, the others go. When inventory does not answer the release stops, the
 * wave stays RELEASING, and releasing it again goes on with the orders that are left.
 */
@Service
public class WaveService {

    /** No wave is larger than this, whatever the template of the warehouse says: it is released in one request. */
    public static final int MAX_ORDERS = 50;
    public static final int MAX_LINES = 500;
    /** How many waiting orders one look at a facility returns, the most urgent first. */
    static final int LOOK = 200;
    /** An order that must leave within this time goes before every other, whatever its priority. */
    static final Duration DUE = Duration.ofHours(24);
    private static final List<Wave.Status> OPEN = List.of(Wave.Status.PLANNED, Wave.Status.RELEASING);

    /**
     * Plan a wave. outboundNumbers empty = the most urgent waiting orders of the facility. templateCode names a wave
     * template of the facility's warehouse, whose limits then hold.
     */
    public record PlanBody(
            @NotBlank @Pattern(regexp = CODE, message = CODE_MESSAGE) String facilityCode,
            @Pattern(regexp = CODE, message = CODE_MESSAGE) String templateCode,
            @Size(max = MAX_ORDERS) List<@NotBlank @Pattern(regexp = EXTERNAL, message = EXTERNAL_MESSAGE) String> outboundNumbers,
            @Min(1) @Max(MAX_ORDERS) Integer maxOrders,
            @Size(max = 1000) String comment) {
    }

    private final CommandRunner runner;
    private final TenantContext tenants;
    private final RemoteServices remote;
    private final OutboundService outbound;
    private final OutboundJournal journal;
    private final Numbers numbers;
    private final BodyCheck check;
    private final JsonSupport json;
    private final Clock clock;
    private final Wave.Repository waves;
    private final WaveOrder.Repository waveOrders;
    private final WaveRevision.Repository revisions;
    private final WaveRelease.Repository releases;
    private final WaveStateHistory.Repository history;
    private final OutboundOrder.Repository orders;
    private final OutboundLine.Repository lines;
    private final OutboundHold.Repository holds;
    private final PickWork.Repository works;

    public WaveService(CommandRunner runner, TenantContext tenants, RemoteServices remote, OutboundService outbound, OutboundJournal journal,
                       Numbers numbers, BodyCheck check, JsonSupport json, Clock clock, Wave.Repository waves, WaveOrder.Repository waveOrders,
                       WaveRevision.Repository revisions, WaveRelease.Repository releases, WaveStateHistory.Repository history,
                       OutboundOrder.Repository orders, OutboundLine.Repository lines, OutboundHold.Repository holds, PickWork.Repository works) {
        this.runner = runner;
        this.tenants = tenants;
        this.remote = remote;
        this.outbound = outbound;
        this.journal = journal;
        this.numbers = numbers;
        this.check = check;
        this.json = json;
        this.clock = clock;
        this.waves = waves;
        this.waveOrders = waveOrders;
        this.revisions = revisions;
        this.releases = releases;
        this.history = history;
        this.orders = orders;
        this.lines = lines;
        this.holds = holds;
        this.works = works;
    }

    // ------------------------------------------------------------------ what waits

    /** A waiting order as the planner sees it. blocked: why it cannot go into a wave now (null = it can). */
    public record Waiting(long id, String outboundNumber, String orderNumber, String customerCode, String channelCode, String serviceLevel,
                          int priority, Instant shipBy, Instant receivedAt, int lines, BigDecimal units, String blocked) {
    }

    /** Most urgent first: due within 24 hours (or late), then priority (10 before 50), then ship-by, then the oldest. */
    static Comparator<Waiting> urgency(Instant now) {
        Instant limit = now.plus(DUE);
        return Comparator.comparing((Waiting w) -> w.shipBy() != null && !w.shipBy().isAfter(limit) ? 0 : 1)
                .thenComparingInt(Waiting::priority)
                .thenComparing(Waiting::shipBy, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(Waiting::id);
    }

    /** The orders that fit, most urgent first; an order with too many lines for what is left is passed over. Pure. */
    static List<Waiting> choose(List<Waiting> waiting, int maxOrders, int maxLines, Instant now) {
        List<Waiting> out = new ArrayList<>();
        int used = 0;
        for (Waiting w : waiting.stream().filter(x -> x.blocked() == null).sorted(urgency(now)).toList()) {
            if (out.size() < maxOrders && used + w.lines() <= maxLines) {
                out.add(w);
                used += w.lines();
            }
        }
        return out;
    }

    private List<Waiting> waiting(String tenantId, List<OutboundOrder> found, Long except) {
        List<Long> ids = found.stream().map(OutboundOrder::getId).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Long, List<OutboundLine>> byOrder = lines.findByTenantIdAndOrderIdIn(tenantId, ids).stream()
                .collect(Collectors.groupingBy(OutboundLine::getOrderId));
        Set<Long> held = holds.findByTenantIdAndOrderIdInAndStatus(tenantId, ids, OutboundHold.Status.ACTIVE).stream()
                .map(OutboundHold::getOrderId).collect(Collectors.toSet());
        Map<Long, String> inWave = waveOrders.inOpenWaves(tenantId, ids, WaveOrder.Status.PLANNED, OPEN).stream()
                .filter(r -> !((Wave) r[1]).getId().equals(except))
                .collect(Collectors.toMap(r -> (Long) r[0], r -> ((Wave) r[1]).getWaveNumber(), (a, b) -> a));
        List<Waiting> out = new ArrayList<>();
        for (OutboundOrder o : found) {
            List<OutboundLine> ls = byOrder.getOrDefault(o.getId(), List.of()).stream()
                    .filter(l -> open(l).signum() > 0).toList();
            String blocked = o.getStatus() != OutboundOrder.Status.RECEIVED ? "it is " + o.getStatus() + ", not waiting for release"
                    : held.contains(o.getId()) ? "it is on hold"
                    : inWave.containsKey(o.getId()) ? "it is already in wave " + inWave.get(o.getId())
                    : ls.isEmpty() ? "it has nothing open to pick" : null;
            out.add(new Waiting(o.getId(), o.getOutboundNumber(), o.getSourceOrderRef(), o.getDestinationRef(), o.getChannelCode(), o.getServiceLevel(),
                    o.getPriority(), o.getShipBy(), o.getCreatedAt(), ls.size(),
                    ls.stream().map(WaveService::open).reduce(BigDecimal.ZERO, BigDecimal::add).stripTrailingZeros(), blocked));
        }
        return out;
    }

    private static BigDecimal open(OutboundLine l) {
        return l.getRequestedQty().subtract(l.getPickedQty()).subtract(l.getShortQty()).subtract(l.getCancelledQty());
    }

    /** Per facility: how many orders wait for release, the oldest, the first ship-by, how many are urgent. */
    public List<Map<String, Object>> facilities(String tenant) {
        String t = tenants.read(tenant).tenantId();
        return orders.waitingByFacility(t, OutboundOrder.Status.RECEIVED).stream().map(r -> {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("facilityCode", r[0]);
            v.put("waiting", r[1]);
            v.put("oldestReceivedAt", r[2]);
            v.put("firstShipBy", r[3]);
            return v;
        }).toList();
    }

    /** The orders waiting at one facility, most urgent first, the wave templates of its warehouse and the pick work it still has. */
    public Map<String, Object> candidates(String tenant, String facility) {
        String t = tenants.read(tenant).tenantId();
        String f = upper(facility);
        if (f == null) {
            throw new ApiException.BadRequest("MISSING_PARAMETER", "facility is required");
        }
        Instant now = clock.instant();
        List<Waiting> found = waiting(t, look(t, f), null).stream().sorted(urgency(now)).toList();
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("facilityCode", f);
        v.put("asOf", now);
        v.put("waiting", orders.countByTenantIdAndFacilityRefAndStatus(t, f, OutboundOrder.Status.RECEIVED));
        v.put("free", found.stream().filter(w -> w.blocked() == null).count());
        v.put("limits", Map.of("maxOrders", MAX_ORDERS, "maxOrderLines", MAX_LINES));
        v.put("templates", remote.waveTemplates(t, f));
        Map<String, Object> w = new LinkedHashMap<>();
        for (PickWork.Status s : List.of(PickWork.Status.OPEN, PickWork.Status.ASSIGNED, PickWork.Status.IN_PROGRESS)) {
            w.put(s.name(), works.countByTenantIdAndFacilityRefAndStatus(t, f, s));
        }
        v.put("pickWork", w);
        v.put("orders", found);
        return v;
    }

    /** At most LOOK waiting orders: the most urgent, those with a ship-by date before those without. */
    private List<OutboundOrder> look(String tenantId, String facility) {
        return orders.mostUrgent(tenantId, facility, OutboundOrder.Status.RECEIVED, clock.instant().plus(DUE), PageRequest.of(0, LOOK));
    }

    // ------------------------------------------------------------------ plan

    /** Plans a wave: nothing is released yet, but its orders are taken (no other wave, no release on their own). */
    public CommandRunner.Result plan(String tenant, PlanBody b, String idempotencyKey, String source) {
        return plan(tenant, b, idempotencyKey, source, false);
    }

    /** lenient: an order that cannot go any more is written into the wave as REFUSED with the reason, instead of refusing the whole wave. */
    private CommandRunner.Result plan(String tenant, PlanBody b, String idempotencyKey, String source, boolean lenient) {
        check.valid(b);
        TenantContext.Scope scope = tenants.operate(tenant, Permission.RELEASE);
        String facility = upper(b.facilityCode());
        WaveTemplateInfo template = template(scope.tenantId(), facility, upper(b.templateCode()));
        int maxOrders = Math.min(b.maxOrders() == null ? MAX_ORDERS : b.maxOrders(), template == null || template.maxOrders() == null ? MAX_ORDERS : template.maxOrders());
        int maxLines = Math.min(MAX_LINES, template == null || template.maxOrderLines() == null ? MAX_LINES : template.maxOrderLines());
        return runner.run(tenant, Permission.RELEASE, "wave.plan", idempotencyKey, source, facility, b, ctx -> {
            List<OutboundOrder> found = b.outboundNumbers() == null || b.outboundNumbers().isEmpty()
                    ? automatic(ctx.tenantId(), facility, maxOrders, maxLines, ctx.now())
                    : named(ctx.tenantId(), facility, b.outboundNumbers());
            // lock in id order, then look again: two people planning at once cannot take the same order
            found = found.stream().sorted(Comparator.comparing(OutboundOrder::getId)).map(o -> orders.lockById(o.getId())).toList();
            List<Waiting> looked = waiting(ctx.tenantId(), found, null).stream().sorted(urgency(ctx.now())).toList();
            List<Waiting> notFree = looked.stream().filter(x -> x.blocked() != null).toList();
            if (!notFree.isEmpty() && !lenient) {
                throw new ApiException.Conflict("ORDER_NOT_FREE", "Outbound order " + notFree.getFirst().outboundNumber() + " cannot go into a wave: "
                        + notFree.getFirst().blocked());
            }
            List<Waiting> chosen = looked.stream().filter(x -> x.blocked() == null).toList();
            int n = chosen.stream().mapToInt(Waiting::lines).sum();
            if (chosen.size() > maxOrders || n > maxLines) {
                throw new ApiException.BusinessRule("WAVE_TOO_LARGE", "This wave has " + chosen.size() + " orders with " + n + " lines; the most is "
                        + maxOrders + " orders and " + maxLines + " lines" + (template == null ? "" : " (template " + template.code() + ")"));
            }
            Wave w = new Wave(ctx.tenantId(), facility, numbers.next("WV"), template == null ? "MIXED" : template.fulfillmentType(),
                    chosen.stream().mapToInt(Waiting::priority).min().orElse(50),
                    chosen.stream().map(Waiting::shipBy).filter(java.util.Objects::nonNull).min(Comparator.naturalOrder()).orElse(null));
            w.setStatus(Wave.Status.PLANNED);
            w.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            waves.saveAndFlush(w);
            for (Waiting x : chosen) {
                WaveOrder o = new WaveOrder(ctx.tenantId(), w.getId(), x.id(), "CUSTOMER", x.customerCode(), x.priority(), x.shipBy());
                o.setStatus(WaveOrder.Status.PLANNED);
                o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                waveOrders.save(o);
            }
            for (Waiting x : notFree) {
                WaveOrder o = new WaveOrder(ctx.tenantId(), w.getId(), x.id(), "CUSTOMER", x.customerCode(), x.priority(), x.shipBy());
                o.setStatus(WaveOrder.Status.REFUSED);
                String why = "Not taken into the wave: " + x.blocked();
                o.setRefusal(why.length() <= 500 ? why : why.substring(0, 500));
                o.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                waveOrders.save(o);
            }
            Map<String, Object> plan = new LinkedHashMap<>();
            plan.put("source", ctx.source());
            plan.put("comment", blank(b.comment()));
            plan.put("template", template == null ? null : template.code());
            plan.put("chosenBy", b.outboundNumbers() == null || b.outboundNumbers().isEmpty() ? "URGENCY" : "NAMED");
            plan.put("orders", chosen.size());
            plan.put("lines", n);
            plan.put("units", chosen.stream().map(Waiting::units).reduce(BigDecimal.ZERO, BigDecimal::add));
            plan.put("outboundNumbers", chosen.stream().map(Waiting::outboundNumber).toList());
            plan.put("notFree", notFree.stream().map(Waiting::outboundNumber).toList());
            WaveRevision r = new WaveRevision(ctx.tenantId(), w.getId(), 1, json.write(plan), ctx.now());
            r.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
            revisions.saveAndFlush(r);
            status(ctx, w, null, "PLANNED");
            event(ctx, w, "WavePlanned", BusinessAudit.Operation.CREATE, "wave.plan", blank(b.comment()), plan);
            if (chosen.isEmpty()) {
                waveOrders.flush();
                close(ctx, w, "NOTHING_RELEASED", blank(b.comment()));
            }
            return w.getId();
        });
    }

    private List<OutboundOrder> automatic(String tenantId, String facility, int maxOrders, int maxLines, Instant now) {
        List<OutboundOrder> all = look(tenantId, facility);
        Set<Long> ids = choose(waiting(tenantId, all, null), maxOrders, maxLines, now).stream().map(Waiting::id).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            throw new ApiException.Conflict("NOTHING_TO_PLAN", "No outbound order at " + facility
                    + " can go into a wave: none is waiting for release, or all of them are on hold or in a wave already");
        }
        return all.stream().filter(o -> ids.contains(o.getId())).toList();
    }

    private List<OutboundOrder> named(String tenantId, String facility, Collection<String> asked) {
        List<OutboundOrder> out = new ArrayList<>();
        for (String number : new LinkedHashSet<>(asked.stream().map(String::trim).toList())) {
            OutboundOrder o = orders.findByTenantIdAndOutboundNumber(tenantId, number)
                    .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_ORDER", "There is no outbound order " + number));
            if (!o.getFacilityRef().equals(facility)) {
                throw new ApiException.BusinessRule("OTHER_FACILITY", "Outbound order " + number + " ships from " + o.getFacilityRef() + ", not " + facility
                        + ": a wave is picked in one facility");
            }
            out.add(o);
        }
        return out;
    }

    private WaveTemplateInfo template(String tenantId, String facility, String code) {
        if (code == null) {
            return null;
        }
        return remote.waveTemplates(tenantId, facility).stream().filter(t -> code.equals(t.code())).findFirst()
                .orElseThrow(() -> new ApiException.BusinessRule("UNKNOWN_TEMPLATE", "The warehouse of " + facility + " has no active wave template " + code));
    }

    // ------------------------------------------------------------------ change a plan

    /** Takes one order out of a PLANNED wave; it waits for release again. */
    public long removeOrder(String tenant, String waveNumber, String outboundNumber, String comment) {
        return runner.decide(tenant, Permission.RELEASE, waveNumber, outboundNumber, ctx -> {
            Wave w = locked(ctx, waveNumber);
            if (w.getStatus() != Wave.Status.PLANNED) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Wave " + waveNumber + " is " + w.getStatus() + ": orders leave only a PLANNED wave");
            }
            List<WaveOrder> planned = planned(ctx.tenantId(), w);
            OutboundOrder o = orders.findByTenantIdAndOutboundNumber(ctx.tenantId(), outboundNumber)
                    .orElseThrow(() -> new ApiException.NotFound("Outbound order", outboundNumber));
            WaveOrder x = planned.stream().filter(p -> p.getOutboundOrderRef().equals(o.getId())).findFirst()
                    .orElseThrow(() -> new ApiException.Conflict("NOT_IN_WAVE", "Outbound order " + outboundNumber + " is not in wave " + waveNumber));
            if (planned.size() == 1) {
                throw new ApiException.Conflict("LAST_ORDER", outboundNumber + " is the last order of wave " + waveNumber + ": cancel the wave instead");
            }
            finish(ctx, x, WaveOrder.Status.REMOVED, null);
            w.touch(ctx.who(), ctx.now());
            waves.saveAndFlush(w);
            event(ctx, w, "WaveOrderRemoved", BusinessAudit.Operation.UPDATE, "wave.remove", blank(comment), Map.of("outboundNumber", outboundNumber));
            return w.getId();
        });
    }

    /** Cancels a PLANNED wave; of a RELEASING one, the orders not yet released leave it. They wait for release again. */
    public long cancel(String tenant, String waveNumber, String comment) {
        return runner.decide(tenant, Permission.RELEASE, waveNumber, comment, ctx -> {
            Wave w = locked(ctx, waveNumber);
            if (!OPEN.contains(w.getStatus())) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Wave " + waveNumber + " is " + w.getStatus() + ": nothing to cancel");
            }
            for (WaveOrder o : planned(ctx.tenantId(), w)) {
                finish(ctx, o, WaveOrder.Status.REMOVED, null);
            }
            close(ctx, w, "CANCELLED_BY_USER", blank(comment));
            return w.getId();
        });
    }

    // ------------------------------------------------------------------ release

    /** Releases every order of the wave to picking. What was refused, and why, is in the wave afterwards. */
    public long release(String tenant, String waveNumber, String comment) {
        List<String> todo = runner.decide(tenant, Permission.RELEASE, waveNumber, comment, ctx -> {
            Wave w = locked(ctx, waveNumber);
            if (!OPEN.contains(w.getStatus())) {
                throw new ApiException.Conflict("INVALID_TRANSITION", "Wave " + waveNumber + " is " + w.getStatus() + ": only a PLANNED wave can be released");
            }
            if (w.getStatus() == Wave.Status.PLANNED) {
                Long revision = revisions.findFirstByTenantIdAndWaveIdOrderByRevisionDesc(ctx.tenantId(), w.getId()).orElseThrow().getId();
                WaveRelease r = new WaveRelease(ctx.tenantId(), w.getId(), revision, numbers.next("WR"), "FULL", ctx.now());
                r.setStatus("REQUESTED");
                r.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
                releases.save(r);
                move(ctx, w, Wave.Status.RELEASING, "RELEASE_REQUESTED");
            }
            Map<Long, String> n = numbersOf(planned(ctx.tenantId(), w));
            return planned(ctx.tenantId(), w).stream().map(o -> n.get(o.getOutboundOrderRef())).toList();
        });
        String why = blank(comment) == null ? "Wave " + waveNumber : "Wave " + waveNumber + ": " + blank(comment);
        long id = waveId(tenant, waveNumber);
        for (String number : todo) {
            try {
                outbound.release(tenant, number, why, id); // marks the wave's order RELEASED in the same transaction
            } catch (ApiException.Unavailable e) {
                throw e; // the wave stays RELEASING: releasing it again goes on from here
            } catch (ApiException e) {
                refuse(tenant, waveNumber, number, e.getMessage());
            }
        }
        return runner.decide(tenant, Permission.RELEASE, waveNumber, comment, ctx -> {
            Wave w = locked(ctx, waveNumber);
            if (w.getStatus() == Wave.Status.RELEASING && planned(ctx.tenantId(), w).isEmpty()) {
                close(ctx, w, "ALL_ORDERS_DONE", blank(comment));
            }
            return w.getId();
        });
    }

    /**
     * Plan and release in one request. Orders that cannot go any more are refused with the reason, the others go: between a proposal and its
     * approval an order may be held, cancelled or released by somebody. Sent again with the same key, it releases what is left of the same wave.
     */
    public long planAndRelease(String tenant, PlanBody b, String idempotencyKey, String source) {
        long id = plan(tenant, b, idempotencyKey, source, true).id();
        Wave w = waves.findById(id).orElseThrow();
        return OPEN.contains(w.getStatus()) ? release(tenant, w.getWaveNumber(), b.comment()) : id;
    }

    private long waveId(String tenant, String waveNumber) {
        return find(tenants.read(tenant).tenantId(), waveNumber).getId();
    }

    private void refuse(String tenant, String waveNumber, String number, String why) {
        runner.decide(tenant, Permission.RELEASE, waveNumber, number, ctx -> {
            Wave w = locked(ctx, waveNumber);
            Map<Long, String> n = numbersOf(planned(ctx.tenantId(), w));
            // a second release of the same wave may have released it a moment ago: then it is not PLANNED any more
            planned(ctx.tenantId(), w).stream().filter(o -> number.equals(n.get(o.getOutboundOrderRef()))).findFirst()
                    .ifPresent(o -> finish(ctx, o, WaveOrder.Status.REFUSED, why));
            return w.getId();
        });
    }

    /** No order is left to release: RELEASED when at least one went to picking, CANCELLED otherwise. */
    private void close(CommandRunner.Ctx ctx, Wave w, String reason, String comment) {
        List<WaveOrder> all = waveOrders.findByTenantIdAndWaveIdOrderById(ctx.tenantId(), w.getId());
        Map<String, Long> count = all.stream().collect(Collectors.groupingBy(o -> o.getStatus().name(), LinkedHashMap::new, Collectors.counting()));
        boolean any = count.getOrDefault("RELEASED", 0L) > 0;
        if (any) {
            w.setReleasedAt(ctx.now());
        }
        releases.findFirstByTenantIdAndWaveIdOrderByIdDesc(ctx.tenantId(), w.getId()).ifPresent(r -> {
            r.setStatus(any ? "COMMITTED" : "REFUSED");
            r.setCommittedAt(any ? ctx.now() : null);
            r.touch(ctx.who(), ctx.now());
            releases.save(r);
        });
        move(ctx, w, any ? Wave.Status.RELEASED : Wave.Status.CANCELLED, any || "CANCELLED_BY_USER".equals(reason) ? reason : "NOTHING_RELEASED");
        event(ctx, w, any ? "WaveReleased" : "WaveCancelled", BusinessAudit.Operation.UPDATE, any ? "wave.release" : "wave.cancel", comment, Map.of("orders", count));
    }

    // ------------------------------------------------------------------ helpers

    private Wave find(String tenantId, String waveNumber) {
        return waves.findByTenantIdAndWaveNumber(tenantId, waveNumber).orElseThrow(() -> new ApiException.NotFound("Wave", waveNumber));
    }

    private Wave locked(CommandRunner.Ctx ctx, String waveNumber) {
        return waves.lockById(find(ctx.tenantId(), waveNumber).getId());
    }

    private List<WaveOrder> planned(String tenantId, Wave w) {
        return waveOrders.findByTenantIdAndWaveIdOrderById(tenantId, w.getId()).stream().filter(o -> o.getStatus() == WaveOrder.Status.PLANNED).toList();
    }

    private Map<Long, String> numbersOf(List<WaveOrder> of) {
        return orders.findAllById(of.stream().map(WaveOrder::getOutboundOrderRef).toList()).stream()
                .collect(Collectors.toMap(OutboundOrder::getId, OutboundOrder::getOutboundNumber));
    }

    private void finish(CommandRunner.Ctx ctx, WaveOrder o, WaveOrder.Status s, String why) {
        o.setStatus(s);
        o.setRefusal(why == null || why.length() <= 500 ? why : why.substring(0, 500));
        o.touch(ctx.who(), ctx.now());
        waveOrders.saveAndFlush(o);
    }

    private void move(CommandRunner.Ctx ctx, Wave w, Wave.Status to, String reason) {
        String from = w.getStatus().name();
        w.setStatus(to);
        w.touch(ctx.who(), ctx.now());
        waves.saveAndFlush(w);
        status(ctx, w, from, reason);
    }

    private void status(CommandRunner.Ctx ctx, Wave w, String from, String reason) {
        WaveStateHistory h = new WaveStateHistory(ctx.tenantId(), w.getId(), from, w.getStatus().name(), ctx.now(), reason);
        h.initialize(GovernedEntity.Lifecycle.ACTIVE, ctx.who(), ctx.now());
        history.save(h);
    }

    private void event(CommandRunner.Ctx ctx, Wave w, String type, BusinessAudit.Operation op, String action, String comment, Map<String, Object> more) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("waveNumber", w.getWaveNumber());
        data.put("facilityCode", w.getFacilityRef());
        data.put("status", w.getStatus().name());
        data.putAll(more);
        journal.event(ctx.tenantId(), "Wave", w.getId(), w.version(), w.getWaveNumber(), type, op, action, w.getStatus().name(), comment, data);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String upper(String s) {
        return blank(s) == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ read

    public PageResponse<Map<String, Object>> list(String tenant, String status, String facility, String q, int page, int size) {
        String t = tenants.read(tenant).tenantId();
        Wave.Status s = null;
        if (blank(status) != null) {
            try {
                s = Wave.Status.valueOf(upper(status));
            } catch (IllegalArgumentException e) {
                throw new ApiException.BadRequest("INVALID_FILTER", "status must be one of " + java.util.Arrays.toString(Wave.Status.values()));
            }
        }
        return PageResponse.of(waves.search(t, s, upper(facility), blank(q) == null ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%",
                Paging.of(page, size, Sort.by(Sort.Direction.DESC, "id"))), w -> view(w, false));
    }

    public Map<String, Object> get(String tenant, String waveNumber) {
        return view(find(tenants.read(tenant).tenantId(), waveNumber), true);
    }

    public Map<String, Object> byId(long id) {
        return view(waves.findById(id).orElseThrow(), true);
    }

    /** The wave an order was released with or waits in; null when it has none. */
    public String waveOf(String tenant, long orderId) {
        return waveOrders.wavesOf(tenants.read(tenant).tenantId(), orderId, List.of(WaveOrder.Status.PLANNED, WaveOrder.Status.RELEASED), Wave.Status.CANCELLED)
                .stream().map(Wave::getWaveNumber).findFirst().orElse(null);
    }

    private Map<String, Object> view(Wave w, boolean detail) {
        String t = w.getTenantId();
        List<WaveOrder> all = waveOrders.findByTenantIdAndWaveIdOrderById(t, w.getId());
        Map<Long, OutboundOrder> byId = orders.findAllById(all.stream().map(WaveOrder::getOutboundOrderRef).toList()).stream()
                .collect(Collectors.toMap(OutboundOrder::getId, o -> o));
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", w.getId());
        v.put("waveNumber", w.getWaveNumber());
        v.put("status", w.getStatus().name());
        v.put("facilityCode", w.getFacilityRef());
        v.put("waveType", w.getWaveType());
        v.put("priority", w.getPriority());
        v.put("shipBy", w.getShipCutoffAt());
        Map<String, Long> count = new LinkedHashMap<>();
        for (WaveOrder.Status s : WaveOrder.Status.values()) {
            count.put(s.name(), all.stream().filter(o -> o.getStatus() == s).count());
        }
        v.put("orderCounts", count);
        List<OutboundOrder> gone = all.stream().filter(o -> o.getStatus() == WaveOrder.Status.RELEASED).map(o -> byId.get(o.getOutboundOrderRef())).toList();
        long done = gone.stream().filter(o -> switch (o.getStatus()) {
            case STAGED, SHIPPED, SHORTED, CANCELLED -> true;
            default -> false;
        }).count();
        v.put("picked", done);
        v.put("progressPercent", gone.isEmpty() ? 0 : done * 100 / gone.size());
        v.put("complete", w.getStatus() == Wave.Status.RELEASED && done == gone.size());
        v.put("releasedAt", w.getReleasedAt());
        v.put("createdAt", w.getCreatedAt());
        v.put("createdBy", w.getCreatedBy());
        v.put("version", w.version());
        if (!detail) {
            return v;
        }
        v.put("plan", revisions.findFirstByTenantIdAndWaveIdOrderByRevisionDesc(t, w.getId()).map(r -> json.read(r.getPlanningSnapshot())).orElse(null));
        Map<Long, List<OutboundLine>> ls = lines.findByTenantIdAndOrderIdIn(t, byId.keySet()).stream().collect(Collectors.groupingBy(OutboundLine::getOrderId));
        v.put("orders", all.stream().map(x -> {
            OutboundOrder o = byId.get(x.getOutboundOrderRef());
            List<OutboundLine> of = ls.getOrDefault(o.getId(), List.of());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("outboundNumber", o.getOutboundNumber());
            r.put("orderNumber", o.getSourceOrderRef());
            r.put("customerCode", o.getDestinationRef());
            r.put("serviceLevel", o.getServiceLevel());
            r.put("priority", x.getPriority());
            r.put("shipBy", x.getShipBy());
            r.put("status", x.getStatus().name());
            r.put("refusal", x.getRefusal());
            r.put("orderStatus", o.getStatus().name());
            r.put("lines", of.size());
            r.put("units", of.stream().map(OutboundLine::getRequestedQty).reduce(BigDecimal.ZERO, BigDecimal::add).stripTrailingZeros());
            return r;
        }).toList());
        releases.findFirstByTenantIdAndWaveIdOrderByIdDesc(t, w.getId()).ifPresent(r -> v.put("release", Map.of("releaseNumber", r.getReleaseNumber(),
                "status", r.getStatus(), "requestedAt", r.getRequestedAt(), "requestedBy", r.getCreatedBy())));
        v.put("history", history.findByTenantIdAndWaveIdOrderById(t, w.getId()).stream().map(h -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("from", h.getPreviousStatus());
            r.put("to", h.getNewStatus());
            r.put("at", h.getOccurredAt());
            r.put("by", h.getCreatedBy());
            r.put("reason", h.getReasonCode());
            return r;
        }).toList());
        return v;
    }
}
