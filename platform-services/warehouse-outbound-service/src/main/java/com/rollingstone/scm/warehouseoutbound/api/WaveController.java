package com.rollingstone.scm.warehouseoutbound.api;

import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.warehouseoutbound.common.web.PageResponse;
import com.rollingstone.scm.warehouseoutbound.engine.CommandRunner;
import com.rollingstone.scm.warehouseoutbound.engine.OutboundRequests.CommentBody;
import com.rollingstone.scm.warehouseoutbound.tenant.TenantContext;
import com.rollingstone.scm.warehouseoutbound.wave.WaveService;

@RestController
@RequestMapping("/api/v1/waves")
@Tag(name = "Waves", description = "Outbound orders of one facility that go to picking together: what waits, plan, release, cancel")
public class WaveController {

    private static final String TENANT = TenantContext.HEADER;

    private final WaveService waves;

    public WaveController(WaveService waves) {
        this.waves = waves;
    }

    private static String comment(CommentBody b) {
        return b == null ? null : b.comment();
    }

    @GetMapping
    @Operation(summary = "Waves, newest first. status: PLANNED, RELEASING, RELEASED, CANCELLED")
    public PageResponse<Map<String, Object>> list(@RequestParam(required = false) String status, @RequestParam(required = false) String facility,
                                                  @RequestParam(required = false) String q, @RequestParam(defaultValue = "0") int page,
                                                  @RequestParam(defaultValue = "25") int size,
                                                  @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.list(tenant, status, facility, q, page, size);
    }

    @GetMapping("/waiting")
    @Operation(summary = "Per facility: how many outbound orders wait for release, the oldest and the first ship-by")
    public List<Map<String, Object>> waiting(@RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.facilities(tenant);
    }

    @GetMapping("/candidates")
    @Operation(summary = "The orders waiting at a facility (at most 200), most urgent first, why some cannot go, the warehouse's wave templates, and its open pick work")
    public Map<String, Object> candidates(@RequestParam String facility, @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.candidates(tenant, facility);
    }

    @GetMapping("/{waveNumber}")
    @Operation(summary = "A wave: its orders and how far they are, the plan, the release, the history")
    public Map<String, Object> get(@PathVariable String waveNumber, @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.get(tenant, waveNumber);
    }

    @PostMapping
    @Operation(summary = "Plan a wave (RELEASE): the orders named, or the most urgent ones that wait. At most 50 orders, 500 lines. Needs an Idempotency-Key")
    public ResponseEntity<Map<String, Object>> plan(@Valid @RequestBody WaveService.PlanBody body,
                                                    @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                                    @RequestHeader(value = CommandRunner.SOURCE_HEADER, required = false) String source,
                                                    @RequestHeader(value = TENANT, required = false) String tenant) {
        CommandRunner.Result r = waves.plan(tenant, body, key, source);
        return ResponseEntity.status(r.replayed() ? HttpStatus.OK : HttpStatus.CREATED).header("Idempotent-Replayed", String.valueOf(r.replayed()))
                .body(waves.byId(r.id()));
    }

    @PostMapping("/release")
    @Operation(summary = "Plan a wave and release it at once (RELEASE). The same Idempotency-Key never makes a second wave: it goes on with the first one "
            + "when its release stopped halfway")
    public Map<String, Object> planAndRelease(@Valid @RequestBody WaveService.PlanBody body,
                                              @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                              @RequestHeader(value = CommandRunner.SOURCE_HEADER, required = false) String source,
                                              @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.byId(waves.planAndRelease(tenant, body, key, source));
    }

    @PostMapping("/{waveNumber}/release")
    @Operation(summary = "Release every order of the wave to picking (RELEASE). An order that cannot go is REFUSED with the reason, the others go")
    public Map<String, Object> release(@PathVariable String waveNumber, @Valid @RequestBody(required = false) CommentBody body,
                                       @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.byId(waves.release(tenant, waveNumber, comment(body)));
    }

    @PostMapping("/{waveNumber}/cancel")
    @Operation(summary = "Cancel a wave not released yet; its orders wait for release again (RELEASE)")
    public Map<String, Object> cancel(@PathVariable String waveNumber, @Valid @RequestBody(required = false) CommentBody body,
                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.byId(waves.cancel(tenant, waveNumber, comment(body)));
    }

    @PostMapping("/{waveNumber}/orders/{outboundNumber}/remove")
    @Operation(summary = "Take one order out of a PLANNED wave (RELEASE)")
    public Map<String, Object> remove(@PathVariable String waveNumber, @PathVariable String outboundNumber,
                                      @Valid @RequestBody(required = false) CommentBody body,
                                      @RequestHeader(value = TENANT, required = false) String tenant) {
        return waves.byId(waves.removeOrder(tenant, waveNumber, outboundNumber, comment(body)));
    }
}
