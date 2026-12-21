package com.rollingstone.scm.shipping.engine;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.function.Function;

import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.rollingstone.scm.shipping.common.json.JsonSupport;
import com.rollingstone.scm.shipping.common.security.Actor;
import com.rollingstone.scm.shipping.common.security.CurrentActor;
import com.rollingstone.scm.shipping.common.security.Permission;
import com.rollingstone.scm.shipping.idempotency.IdempotencyService;
import com.rollingstone.scm.shipping.tenant.TenantContext;

/**
 * Runs a shipping command: who may (tenant + permission), exactly once where it matters (Idempotency-Key: a retried
 * "book" or "close manifest" counts once), in one database transaction with everything it writes (shipment, history,
 * audit row, outbox event).
 */
@Component
public class CommandRunner {

    /** Where the request came from: the X-Source-System header (a pack bench terminal, a WMS), default API. */
    public static final String SOURCE_HEADER = "X-Source-System";

    /** What a command body sees: the tenant, the caller, the clock, and a way to record the command itself. */
    public final class Ctx {
        private final String tenantId;
        private final Actor actor;
        private final Instant now;
        private final String source;
        private final String reference;
        private final byte[] requestHash;

        Ctx(String tenantId, Actor actor, Instant now, String source, String reference, byte[] requestHash) {
            this.tenantId = tenantId;
            this.actor = actor;
            this.now = now;
            this.source = source;
            this.reference = reference;
            this.requestHash = requestHash;
        }

        public String tenantId() { return tenantId; }
        public Actor actor() { return actor; }
        public Instant now() { return now; }
        public String who() { return actor.auditName(); }
        /** Whether the caller holds a permission. */
        public boolean can(Permission p) { return p.allows(actor); }
        public String source() { return source; }
        public String reference() { return reference; }
        public byte[] requestHash() { return requestHash; }
    }

    /** The record the command created or changed, and whether this was a replay of an earlier identical request. */
    public record Result(long id, boolean replayed) {
    }

    private final TenantContext tenants;
    private final IdempotencyService idempotency;
    private final CurrentActor currentActor;
    private final JsonSupport json;
    private final TransactionTemplate tx;
    private final Clock clock;

    public CommandRunner(TenantContext tenants, IdempotencyService idempotency, CurrentActor currentActor,
                         JsonSupport json, PlatformTransactionManager txManager, Clock clock) {
        this.tenants = tenants;
        this.idempotency = idempotency;
        this.currentActor = currentActor;
        this.json = json;
        this.tx = new TransactionTemplate(txManager);
        this.clock = clock;
    }

    /**
     * A command that must count once: requires an Idempotency-Key. {@code reference} is the business reference (the
     * shipment or manifest number) the command is about; the key is used when there is none.
     */
    public Result run(String tenant, Permission permission, String operation, String idempotencyKey, String source, String reference,
                      Object body, Function<Ctx, Long> command) {
        TenantContext.Scope scope = tenants.operate(tenant, permission);
        byte[] hash = json.sha256OfJson(body);
        IdempotencyService.Outcome o = idempotency.execute(scope.tenantId(), operation, idempotencyKey, body, 201,
                () -> command.apply(new Ctx(scope.tenantId(), currentActor.get(), clock.instant(), source(source),
                        reference == null || reference.isBlank() ? idempotencyKey : reference.trim(), hash)));
        return new Result(o.resourceId(), o.replayed());
    }

    /**
     * A step on an existing shipment (choose the carrier, weigh, manifest, void ...): repeating it is refused by the
     * shipment's own state, so no Idempotency-Key is needed. Runs in one transaction.
     */
    public <T> T decide(String tenant, Permission permission, String reference, Object body, Function<Ctx, T> decision) {
        TenantContext.Scope scope = tenants.operate(tenant, permission);
        byte[] hash = json.sha256OfJson(body);
        return tx.execute(s -> decision.apply(new Ctx(scope.tenantId(), currentActor.get(), clock.instant(), "API", reference, hash)));
    }

    /** A background job acting in a tenant as the service itself. */
    public <T> T system(String tenantId, String reference, Function<Ctx, T> job) {
        return tx.execute(s -> job.apply(new Ctx(tenantId, Actor.SYSTEM, clock.instant(), "SYSTEM", reference, json.sha256OfJson(reference))));
    }

    private static String source(String header) {
        if (header == null || header.isBlank()) {
            return "API";
        }
        String s = header.trim().toUpperCase(Locale.ROOT);
        return s.length() > 64 ? s.substring(0, 64) : s;
    }
}
