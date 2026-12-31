package com.rollingstone.scm.gateway.model;

import java.io.Serializable;
import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import com.fasterxml.jackson.annotation.JsonIgnore;

import org.springframework.data.domain.Persistable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Inbox deduplication: an event id handled by a consumer is recorded in the same transaction as its effect. */
@Entity
@Table(name = "processed_event")
public class ProcessedEvent implements Persistable<ProcessedEvent.Key> {

    @Embeddable
    public record Key(@Column(name = "consumer_name", length = 128) String consumerName,
                      @Column(name = "event_id", columnDefinition = "char(36)", length = 36) String eventId) implements Serializable {
    }

    @EmbeddedId
    private Key id;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    /** True until it is in the database: then save() inserts, and of two that arrive together the primary key refuses the second. */
    @Transient
    private boolean fresh = true;

    protected ProcessedEvent() {
    }

    @Override
    @JsonIgnore
    public boolean isNew() { return fresh; }

    @PostLoad
    @PostPersist
    void stored() { fresh = false; }

    public ProcessedEvent(Key id, Instant processedAt) {
        this.id = id;
        this.processedAt = processedAt;
    }

    @Override
    public Key getId() { return id; }

    public interface Repository extends JpaRepository<ProcessedEvent, Key> {
    }
}
