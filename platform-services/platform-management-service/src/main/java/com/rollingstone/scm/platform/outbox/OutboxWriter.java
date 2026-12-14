package com.rollingstone.scm.platform.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.rollingstone.scm.platform.common.json.JsonSupport;
import com.rollingstone.scm.platform.common.security.Actor;
import com.rollingstone.scm.platform.common.security.CurrentActor;
import com.rollingstone.scm.platform.common.web.CorrelationIdFilter;
import com.rollingstone.scm.platform.config.ScmPlatformProperties;

/**
 * Appends business events to the outbox. {@link Propagation#MANDATORY} makes it impossible to call this outside
 * the business transaction - which is exactly the mistake that turns an outbox back into a dual write.
 */
@Component
public class OutboxWriter {

    private final OutboxEventRepository repository;
    private final JsonSupport json;
    private final CurrentActor currentActor;
    private final ScmPlatformProperties properties;
    private final Clock clock;

    public OutboxWriter(OutboxEventRepository repository, JsonSupport json, CurrentActor currentActor,
                        ScmPlatformProperties properties, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.currentActor = currentActor;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent append(String tenantPublicId, String aggregateType, String aggregateId, long aggregateVersion,
                              String eventType, Object payload) {
        Actor actor = currentActor.get();
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("correlationId", CorrelationIdFilter.current());
        headers.put("sourceService", properties.serviceName());
        headers.put("environment", properties.environment());
        headers.put("actorType", actor.actorType().name());
        headers.put("actorSubject", actor.subject());
        headers.put("actorIssuer", actor.issuer());
        if (actor.clientId() != null) {
            headers.put("actorClientId", actor.clientId());
        }
        Instant now = clock.instant();
        OutboxEvent event = new OutboxEvent(UUID.randomUUID().toString(), tenantPublicId, aggregateType, aggregateId,
                aggregateVersion, eventType, (short) 1, json.write(payload), json.write(headers), now);
        return repository.save(event);
    }
}
