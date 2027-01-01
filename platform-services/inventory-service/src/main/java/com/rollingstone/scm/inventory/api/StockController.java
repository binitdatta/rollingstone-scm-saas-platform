package com.rollingstone.scm.inventory.api;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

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
import com.rollingstone.scm.inventory.engine.StockRequests.AdjustmentRequestBody;
import com.rollingstone.scm.inventory.engine.StockRequests.AllocationRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ScrapReturnedRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ConfirmRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.CountPlanRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.DecisionRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.HoldReleaseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.HoldRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.IssueRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.MoveRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.MoveUnitRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ObservationRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.RecallCloseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.RecallRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ReceiptRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ReconciliationRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ReleaseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.ReverseRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.SnapshotRequest;
import com.rollingstone.scm.inventory.engine.StockRequests.StatusChangeRequest;
import com.rollingstone.scm.inventory.tenant.TenantContext;

/**
 * The stock engine over HTTP. Balances, transactions and the ledger are read-only: stock changes only through the
 * commands below, each posting one ledger transaction in one database transaction. Commands that change quantities
 * require an Idempotency-Key (allocations may use their allocationKey instead); X-Source-System says which system
 * sent it. Decisions (approve, reject, close, cancel, lift) are protected by the record's own state instead.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Stock", description = "Receive, move, allocate, issue, hold, re-grade, adjust, count, recall, snapshot, reconcile, reverse; balances and ledger")
public class StockController {

    private static final String KEY = "Idempotency-Key";
    private static final String TENANT = TenantContext.HEADER;
    private static final String SOURCE = CommandRunner.SOURCE_HEADER;

    private final StockQueries queries;
    private final ReceivingService receiving;
    private final MovementService movements;
    private final AllocationService allocations;
    private final QualityService quality;
    private final AdjustmentService adjustments;
    private final CountService counts;
    private final RecallService recalls;
    private final ControlService control;

    public StockController(StockQueries queries, ReceivingService receiving, MovementService movements, AllocationService allocations,
                           QualityService quality, AdjustmentService adjustments, CountService counts, RecallService recalls,
                           ControlService control) {
        this.queries = queries;
        this.receiving = receiving;
        this.movements = movements;
        this.allocations = allocations;
        this.quality = quality;
        this.adjustments = adjustments;
        this.counts = counts;
        this.recalls = recalls;
        this.control = control;
    }

    private static ResponseEntity<Map<String, Object>> created(String location, CommandRunner.Result r, Map<String, Object> body) {
        return ResponseEntity.created(URI.create(location)).header("Idempotent-Replayed", String.valueOf(r.replayed())).body(body);
    }

    private static String comment(DecisionRequest body) {
        return body == null ? null : body.comment();
    }

    // ------------------------------------------------------------------ balances, availability, trace

    @GetMapping("/dashboard")
    @Operation(summary = "Totals and open work in the tenant")
    public Map<String, Object> dashboard(@RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.dashboard(tenant);
    }

    @GetMapping("/stock-balances")
    @Operation(summary = "Stock balances (one per facility, owner, item, location, unit, lot, status). Empty ones only with includeEmpty=true")
    public PageResponse<Map<String, Object>> balances(@RequestParam(required = false) String facility, @RequestParam(required = false) String owner,
                                                      @RequestParam(required = false) String item, @RequestParam(required = false) String location,
                                                      @RequestParam(required = false) String lot, @RequestParam(required = false) String status,
                                                      @RequestParam(required = false) String lpn,
                                                      @RequestParam(defaultValue = "false") boolean includeEmpty,
                                                      @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.balances(tenant, facility, owner, item, location, lot, status, lpn, includeEmpty, page, size);
    }

    @GetMapping("/stock-balances/{id}")
    @Operation(summary = "One balance with its serial numbers, reservations and holds")
    public Map<String, Object> balance(@PathVariable long id, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.balance(tenant, id);
    }

    @GetMapping("/stock-balances/{id}/ledger")
    @Operation(summary = "Every change of a balance, newest first, with before and after")
    public PageResponse<Map<String, Object>> ledger(@PathVariable long id, @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "25") int size,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.balanceLedger(tenant, id, page, size);
    }

    @GetMapping("/availability")
    @Operation(summary = "On hand, allocated, held, available, allocatable and sellable (ATP) of an item in a facility, by status and owner. owner: only that owner's stock")
    public Map<String, Object> availability(@RequestParam String facility, @RequestParam(required = false) String owner, @RequestParam String item,
                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.availability(tenant, facility, owner, item);
    }

    @GetMapping("/availability/by-facility")
    @Operation(summary = "Where an item is in stock: on hand and allocatable per facility, the most first. owner: only that owner's stock")
    public Map<String, Object> availabilityByFacility(@RequestParam String item, @RequestParam(required = false) String owner,
                                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.availabilityByFacility(tenant, owner, item);
    }

    @GetMapping("/locations/{barcode}/contents")
    @Operation(summary = "What is at a location (by its barcode): balances and handling units")
    public Map<String, Object> location(@PathVariable String barcode, @RequestParam String facility,
                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.locationContents(tenant, facility, barcode);
    }

    @GetMapping("/handling-units/{id}/contents")
    @Operation(summary = "What is on a handling unit, and which units stand on it")
    public Map<String, Object> unit(@PathVariable long id, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.unitContents(tenant, id);
    }

    @GetMapping("/lots/{id}/trace")
    @Operation(summary = "Where a lot is now, recalls on it, and every transaction that touched it")
    public Map<String, Object> trace(@PathVariable long id, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.lotTrace(tenant, id);
    }

    @GetMapping("/serials/{serialNumber}")
    @Operation(summary = "Where a serial number is (or when it left)")
    public List<Map<String, Object>> serial(@PathVariable String serialNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.serial(tenant, serialNumber);
    }

    // ------------------------------------------------------------------ transactions

    @GetMapping("/transactions")
    @Operation(summary = "Posted transactions, newest first. type: RECEIVE, MOVE, ADJUST, STATUS_CHANGE, ALLOCATE, RELEASE_ALLOCATION, ISSUE, HOLD, RELEASE_HOLD, HU_MOVE, REVERSAL")
    public PageResponse<Map<String, Object>> transactions(@RequestParam(required = false) String type,
                                                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                                          @RequestParam(required = false) String q,
                                                          @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.transactions(tenant, type, from, to, q, page, size);
    }

    @GetMapping("/transactions/{number}")
    @Operation(summary = "One transaction with its ledger lines (before, delta, after)")
    public Map<String, Object> transaction(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.transaction(tenant, number);
    }

    @PostMapping("/transactions/{number}/reverse")
    @Operation(summary = "Post the exact opposite of a RECEIVE, MOVE, ADJUST or STATUS_CHANGE (inventory controller; once). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> reverse(@PathVariable String number, @Valid @RequestBody ReverseRequest body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = control.reverse(tenant, number, body, key, source);
        Map<String, Object> v = queries.transactionById(tenant, r.id());
        return created("/api/v1/transactions/" + v.get("transactionNumber"), r, v);
    }

    // ------------------------------------------------------------------ receiving and moving

    @PostMapping("/receipts")
    @Operation(summary = "Receive goods onto stock (RECEIVE). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> receive(@Valid @RequestBody ReceiptRequest body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = receiving.receive(tenant, body, key, source);
        Map<String, Object> v = queries.transactionById(tenant, r.id());
        return created("/api/v1/transactions/" + v.get("transactionNumber"), r, v);
    }

    @GetMapping("/movements")
    @Operation(summary = "Movement requests. status: OPEN, PARTIALLY_CONFIRMED, COMPLETED, CANCELLED")
    public PageResponse<Map<String, Object>> movements(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.movements(tenant, status, q, page, size);
    }

    @GetMapping("/movements/{number}")
    public Map<String, Object> movement(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.movement(tenant, number);
    }

    @PostMapping("/movements")
    @Operation(summary = "Ask to move free stock to another location (confirm=true moves it at once). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> move(@Valid @RequestBody MoveRequest body, @RequestHeader(value = KEY, required = false) String key,
                                                    @RequestHeader(value = SOURCE, required = false) String source,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = movements.request(tenant, body, key, source);
        Map<String, Object> v = queries.movementById(tenant, r.id());
        return created("/api/v1/movements/" + v.get("movementNumber"), r, v);
    }

    @PostMapping("/movements/{number}/confirm")
    @Operation(summary = "The stock arrived (all, or quantity). Posts a MOVE. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> confirm(@PathVariable String number, @Valid @RequestBody(required = false) ConfirmRequest body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = movements.confirm(tenant, number, body == null ? new ConfirmRequest(null, null) : body, key, source);
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).body(queries.movementById(tenant, r.id()));
    }

    @PostMapping("/movements/{number}/cancel")
    public Map<String, Object> cancelMove(@PathVariable String number, @Valid @RequestBody(required = false) DecisionRequest body,
                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.movementById(tenant, movements.cancel(tenant, number, comment(body)));
    }

    @PostMapping("/handling-units/{id}/move")
    @Operation(summary = "Move a unit, the units on it and all their stock (HU_MOVE); refused while any of it is reserved or held. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> moveUnit(@PathVariable long id, @Valid @RequestBody MoveUnitRequest body,
                                                        @RequestHeader(value = KEY, required = false) String key,
                                                        @RequestHeader(value = SOURCE, required = false) String source,
                                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = movements.moveUnit(tenant, id, body, key, source);
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).body(queries.unitContents(tenant, id));
    }

    // ------------------------------------------------------------------ allocations

    @GetMapping("/allocations")
    public PageResponse<Map<String, Object>> allocations(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                         @RequestParam(required = false) String item, @RequestParam(required = false) String q,
                                                         @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.allocations(tenant, status, facility, item, q, page, size);
    }

    @GetMapping("/allocations/{key}")
    public Map<String, Object> allocation(@PathVariable String key, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.allocation(tenant, key);
    }

    @PostMapping("/allocations")
    @Operation(summary = "Reserve stock for a demand line (ALLOCATE), FEFO or FIFO. allocationKey makes it idempotent")
    public ResponseEntity<Map<String, Object>> allocate(@Valid @RequestBody AllocationRequest body,
                                                        @RequestHeader(value = KEY, required = false) String key,
                                                        @RequestHeader(value = SOURCE, required = false) String source,
                                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = allocations.allocate(tenant, body, key, source);
        Map<String, Object> v = queries.allocationById(tenant, r.id());
        return created("/api/v1/allocations/" + v.get("allocationKey"), r, v);
    }

    @PostMapping("/allocations/{key}/issue")
    @Operation(summary = "Picked and shipped: take reserved stock off hand (ISSUE). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> issue(@PathVariable String key, @Valid @RequestBody(required = false) IssueRequest body,
                                                     @RequestHeader(value = KEY, required = false) String idem,
                                                     @RequestHeader(value = SOURCE, required = false) String source,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = allocations.issue(tenant, key, body == null ? new IssueRequest(null, null, null) : body, idem, source);
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).body(queries.allocationById(tenant, r.id()));
    }

    @PostMapping("/allocations/{key}/release")
    @Operation(summary = "Give reserved stock back (RELEASE_ALLOCATION). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> releaseAllocation(@PathVariable String key, @Valid @RequestBody(required = false) ReleaseRequest body,
                                                                 @RequestHeader(value = KEY, required = false) String idem,
                                                                 @RequestHeader(value = SOURCE, required = false) String source,
                                                                 @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = allocations.release(tenant, key, body == null ? new ReleaseRequest(null, null, null) : body, idem, source);
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).body(queries.allocationById(tenant, r.id()));
    }

    // ------------------------------------------------------------------ holds and status changes

    @GetMapping("/holds")
    public PageResponse<Map<String, Object>> holds(@RequestParam(required = false) String status, @RequestParam(required = false) String type,
                                                   @RequestParam(required = false) String q,
                                                   @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                   @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.holds(tenant, status, type, q, page, size);
    }

    @GetMapping("/holds/{number}")
    public Map<String, Object> hold(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.hold(tenant, number);
    }

    @PostMapping("/holds")
    @Operation(summary = "Block part of a balance (HOLD). Types QUALITY, DAMAGE, CUSTOMS, LEGAL, INVESTIGATION. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> placeHold(@Valid @RequestBody HoldRequest body, @RequestHeader(value = KEY, required = false) String key,
                                                         @RequestHeader(value = SOURCE, required = false) String source,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = quality.hold(tenant, body, key, source);
        Map<String, Object> v = queries.holdById(tenant, r.id());
        return created("/api/v1/holds/" + v.get("holdNumber"), r, v);
    }

    @PostMapping("/holds/{number}/release")
    @Operation(summary = "Release a hold (RELEASE_HOLD); QUALITY holds by a second person. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> releaseHold(@PathVariable String number, @Valid @RequestBody HoldReleaseRequest body,
                                                           @RequestHeader(value = KEY, required = false) String key,
                                                           @RequestHeader(value = SOURCE, required = false) String source,
                                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = quality.release(tenant, number, body, key, source);
        return ResponseEntity.ok().header("Idempotent-Replayed", String.valueOf(r.replayed())).body(queries.holdById(tenant, r.id()));
    }

    @PostMapping("/status-changes")
    @Operation(summary = "Re-grade free stock into another stock status (STATUS_CHANGE). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> changeStatus(@Valid @RequestBody StatusChangeRequest body,
                                                            @RequestHeader(value = KEY, required = false) String key,
                                                            @RequestHeader(value = SOURCE, required = false) String source,
                                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = quality.changeStatus(tenant, body, key, source);
        Map<String, Object> v = queries.transactionById(tenant, r.id());
        return created("/api/v1/transactions/" + v.get("transactionNumber"), r, v);
    }

    @PostMapping("/returned-stock/scrap")
    @Operation(summary = "Take RETURNED stock off hand (order-management-service only: people grade a return there). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> scrapReturned(@Valid @RequestBody ScrapReturnedRequest body,
                                                             @RequestHeader(value = KEY, required = false) String key,
                                                             @RequestHeader(value = SOURCE, required = false) String source,
                                                             @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = quality.scrapReturned(tenant, body, key, source);
        Map<String, Object> v = queries.transactionById(tenant, r.id());
        return created("/api/v1/transactions/" + v.get("transactionNumber"), r, v);
    }

    // ------------------------------------------------------------------ adjustments

    @GetMapping("/adjustments")
    @Operation(summary = "Adjustment requests. status: PENDING_APPROVAL, APPROVED, REJECTED")
    public PageResponse<Map<String, Object>> adjustments(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                         @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.adjustments(tenant, status, q, page, size);
    }

    @GetMapping("/adjustments/{number}")
    public Map<String, Object> adjustment(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.adjustment(tenant, number);
    }

    @PostMapping("/adjustments")
    @Operation(summary = "Ask for a correction of on hand; posted (ADJUST) when someone else approves it. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> requestAdjustment(@Valid @RequestBody AdjustmentRequestBody body,
                                                                 @RequestHeader(value = KEY, required = false) String key,
                                                                 @RequestHeader(value = SOURCE, required = false) String source,
                                                                 @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = adjustments.request(tenant, body, key, source);
        Map<String, Object> v = queries.adjustmentById(tenant, r.id());
        return created("/api/v1/adjustments/" + v.get("adjustmentNumber"), r, v);
    }

    @PostMapping("/adjustments/{number}/approve")
    @Operation(summary = "Approve and post (warehouse manager or inventory controller, not the requester)")
    public Map<String, Object> approveAdjustment(@PathVariable String number, @Valid @RequestBody(required = false) DecisionRequest body,
                                                 @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.adjustmentById(tenant, adjustments.approve(tenant, number, comment(body)));
    }

    @PostMapping("/adjustments/{number}/reject")
    @Operation(summary = "Reject (comment required)")
    public Map<String, Object> rejectAdjustment(@PathVariable String number, @Valid @RequestBody(required = false) DecisionRequest body,
                                                @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.adjustmentById(tenant, adjustments.reject(tenant, number, comment(body)));
    }

    // ------------------------------------------------------------------ counts

    @GetMapping("/count-plans")
    public PageResponse<Map<String, Object>> countPlans(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.countPlans(tenant, status, q, page, size);
    }

    @GetMapping("/count-plans/{number}")
    @Operation(summary = "A count with its tasks, observations and variances (BLIND counts hide system quantities from counters)")
    public Map<String, Object> countPlan(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.countPlan(tenant, number);
    }

    @PostMapping("/count-plans")
    @Operation(summary = "Plan a count of some locations (supervisor). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> planCount(@Valid @RequestBody CountPlanRequest body,
                                                         @RequestHeader(value = KEY, required = false) String key,
                                                         @RequestHeader(value = SOURCE, required = false) String source,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = counts.plan(tenant, body, key, source);
        Map<String, Object> v = queries.countPlanById(tenant, r.id());
        return created("/api/v1/count-plans/" + v.get("planNumber"), r, v);
    }

    @PostMapping("/count-plans/{number}/{action:release|close|cancel}")
    @Operation(summary = "release (to the floor), close (all counted; uncounted stock becomes a zero count), cancel")
    public Map<String, Object> countAction(@PathVariable String number, @PathVariable String action,
                                           @Valid @RequestBody(required = false) DecisionRequest body,
                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        long id = switch (action) {
            case "release" -> counts.release(tenant, number);
            case "close" -> counts.close(tenant, number);
            default -> counts.cancel(tenant, number, comment(body));
        };
        return queries.countPlanById(tenant, id);
    }

    @PostMapping("/count-tasks/{id}/observations")
    @Operation(summary = "Record what was counted at the task's location. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> observe(@PathVariable long id, @Valid @RequestBody ObservationRequest body,
                                                       @RequestHeader(value = KEY, required = false) String key,
                                                       @RequestHeader(value = SOURCE, required = false) String source,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = counts.observe(tenant, id, body, key, source);
        return ResponseEntity.status(201).header("Idempotent-Replayed", String.valueOf(r.replayed())).body(queries.countPlanForTask(tenant, id));
    }

    @GetMapping("/count-variances")
    @Operation(summary = "Differences found by counts, newest first. status: OPEN, ACCEPTED, REJECTED, SUPERSEDED; since: counted at or after")
    public PageResponse<Map<String, Object>> countVariances(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                            @RequestParam(required = false) String item, @RequestParam(required = false) Instant since,
                                                            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.countVariances(tenant, status, facility, item, since, page, size);
    }

    @GetMapping("/count-variances/{id}")
    @Operation(summary = "One difference with the stock now, what moved since the count, other rounds and locations, and the latest movements")
    public Map<String, Object> countVariance(@PathVariable long id, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.countVariance(tenant, id);
    }

    @PostMapping("/count-variances/{id}/{action:accept|reject}")
    @Operation(summary = "accept (asks for the adjustment; approved by someone else) or reject (recount)")
    public Map<String, Object> variance(@PathVariable long id, @PathVariable String action, @Valid @RequestBody(required = false) DecisionRequest body,
                                        @RequestHeader(value = TENANT, required = false) String tenant) {
        if ("accept".equals(action)) {
            counts.accept(tenant, id, comment(body));
        } else {
            counts.reject(tenant, id, comment(body));
        }
        return queries.countPlanForVariance(tenant, id);
    }

    // ------------------------------------------------------------------ recalls

    @GetMapping("/recalls")
    public PageResponse<Map<String, Object>> recalls(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                     @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                     @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.recalls(tenant, status, q, page, size);
    }

    @GetMapping("/recalls/{number}")
    public Map<String, Object> recall(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.recall(tenant, number);
    }

    @PostMapping("/recalls")
    @Operation(summary = "Open a recall: RECALL holds on all free stock of the item (or lot); reserved stock is reported. Idempotency-Key")
    public ResponseEntity<Map<String, Object>> openRecall(@Valid @RequestBody RecallRequest body, @RequestHeader(value = KEY, required = false) String key,
                                                          @RequestHeader(value = SOURCE, required = false) String source,
                                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = recalls.open(tenant, body, key, source);
        Map<String, Object> v = queries.recallById(tenant, r.id());
        return created("/api/v1/recalls/" + v.get("recallNumber"), r, v);
    }

    @PostMapping("/recalls/{number}/lift")
    @Operation(summary = "Lift the recall: release its holds (someone other than who opened it)")
    public Map<String, Object> liftRecall(@PathVariable String number, @Valid @RequestBody(required = false) DecisionRequest body,
                                          @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.recallById(tenant, recalls.lift(tenant, number, comment(body)));
    }

    @PostMapping("/recalls/{number}/close")
    @Operation(summary = "Close with a disposition: SCRAP or RETURN_TO_SUPPLIER write the held stock off; KEEP_HELD leaves it blocked")
    public Map<String, Object> closeRecall(@PathVariable String number, @Valid @RequestBody RecallCloseRequest body,
                                           @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.recallById(tenant, recalls.close(tenant, number, body));
    }

    // ------------------------------------------------------------------ control

    @GetMapping("/snapshots")
    public PageResponse<Map<String, Object>> snapshots(@RequestParam(required = false) String facility,
                                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.snapshots(tenant, facility, page, size);
    }

    @GetMapping("/snapshots/{id}")
    public Map<String, Object> snapshot(@PathVariable long id, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.snapshot(tenant, id);
    }

    @PostMapping("/snapshots")
    @Operation(summary = "Freeze every balance of a facility (inventory controller). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> takeSnapshot(@Valid @RequestBody SnapshotRequest body,
                                                            @RequestHeader(value = KEY, required = false) String key,
                                                            @RequestHeader(value = SOURCE, required = false) String source,
                                                            @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = control.snapshot(tenant, body, key, source);
        return created("/api/v1/snapshots/" + r.id(), r, queries.snapshot(tenant, r.id()));
    }

    @GetMapping("/reconciliations")
    public PageResponse<Map<String, Object>> reconciliations(@RequestParam(required = false) String status,
                                                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size,
                                                             @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.reconciliations(tenant, status, page, size);
    }

    @GetMapping("/reconciliations/{number}")
    public Map<String, Object> reconciliation(@PathVariable String number, @RequestHeader(value = TENANT, required = false) String tenant) {
        return queries.reconciliation(tenant, number);
    }

    @PostMapping("/reconciliations")
    @Operation(summary = "Compare another system's on hand per owner and item with ours (inventory controller). Idempotency-Key")
    public ResponseEntity<Map<String, Object>> reconcile(@Valid @RequestBody ReconciliationRequest body,
                                                         @RequestHeader(value = KEY, required = false) String key,
                                                         @RequestHeader(value = SOURCE, required = false) String source,
                                                         @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = control.reconcile(tenant, body, key, source);
        Map<String, Object> v = queries.reconciliationById(tenant, r.id());
        return created("/api/v1/reconciliations/" + v.get("runNumber"), r, v);
    }
}
