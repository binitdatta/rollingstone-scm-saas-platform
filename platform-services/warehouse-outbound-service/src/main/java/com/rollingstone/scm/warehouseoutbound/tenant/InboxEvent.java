package com.rollingstone.scm.warehouseoutbound.tenant;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import com.fasterxml.jackson.annotation.JsonIgnore;

import org.springframework.data.domain.Persistable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Inbox: the ids of events already applied, written in the same transaction as their effect (exactly-once effect). */
@Entity
@Table(name = "inbox_event")
@IdClass(InboxEvent.Key.class)
public class InboxEvent implements Persistable<InboxEvent.Key> {

    @Id
    @Column(name = "tenant_id", length = 64)
    private String tenantId;

    @Id
    @Column(name = "consumer_name", length = 100)
    private String consumerName;

    @Id
    @Column(name = "event_id")
    private UUID eventId;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    /** True until it is in the database: then save() inserts, and of two that arrive together the primary key refuses the second. */
    @Transient
    private boolean fresh = true;

    protected InboxEvent() {
    }

    @Override
    @JsonIgnore
    public Key getId() { return new Key(tenantId, consumerName, eventId); }

    @Override
    @JsonIgnore
    public boolean isNew() { return fresh; }

    @PostLoad
    @PostPersist
    void stored() { fresh = false; }

    public InboxEvent(String tenantId, String consumerName, UUID eventId, Instant processedAt) {
        this.tenantId = tenantId;
        this.consumerName = consumerName;
        this.eventId = eventId;
        this.processedAt = processedAt;
    }

    public static class Key implements Serializable {
        private String tenantId;
        private String consumerName;
        private UUID eventId;

        protected Key() {
        }

        public Key(String tenantId, String consumerName, UUID eventId) {
            this.tenantId = tenantId;
            this.consumerName = consumerName;
            this.eventId = eventId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId) && Objects.equals(consumerName, k.consumerName)
                    && Objects.equals(eventId, k.eventId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, consumerName, eventId);
        }
    }

    public interface Repository extends JpaRepository<InboxEvent, Key> {
    }
}
