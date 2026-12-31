package com.rollingstone.scm.platform.idempotency;

import java.io.Serializable;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;

import com.fasterxml.jackson.annotation.JsonIgnore;

import org.springframework.data.domain.Persistable;

/**
 * Remembers the outcome of a command sent with an {@code Idempotency-Key}, scoped by tenant, actor and operation.
 * A client that times out can resend the same request safely: it gets the original result instead of a second tenant
 * or a second provisioning job.
 */
@Entity
@Table(name = "idempotency_record")
@IdClass(IdempotencyRecord.Key.class)
public class IdempotencyRecord implements Persistable<IdempotencyRecord.Key> {

    public enum Status { PROCESSING, COMPLETED, FAILED }

    @Id
    @Column(name = "tenant_public_id", columnDefinition = "char(36)", length = 36)
    private String tenantPublicId;

    @Id
    @Column(name = "actor_key_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] actorKeyHash;

    @Id
    @Column(name = "operation_code", length = 128)
    private String operationCode;

    @Id
    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, columnDefinition = "binary(32)", length = 32)
    private byte[] requestHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "response_status", columnDefinition = "smallint unsigned")
    private Integer responseStatus;

    @Column(name = "response_reference", length = 255)
    private String responseReference;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** True until it is in the database: then save() inserts, and of two that arrive together the primary key refuses the second. */
    @Transient
    private boolean fresh = true;

    protected IdempotencyRecord() {
    }

    @Override
    @JsonIgnore
    public Key getId() { return new Key(tenantPublicId, actorKeyHash, operationCode, idempotencyKey); }

    @Override
    @JsonIgnore
    public boolean isNew() { return fresh; }

    @PostLoad
    @PostPersist
    void stored() { fresh = false; }

    public IdempotencyRecord(Key key, byte[] requestHash, Instant now, Instant expiresAt) {
        this.tenantPublicId = key.tenantPublicId;
        this.actorKeyHash = key.actorKeyHash;
        this.operationCode = key.operationCode;
        this.idempotencyKey = key.idempotencyKey;
        this.requestHash = requestHash;
        this.status = Status.PROCESSING;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public void complete(int httpStatus, String reference) {
        status = Status.COMPLETED;
        responseStatus = httpStatus;
        responseReference = reference;
    }

    public void fail() {
        status = Status.FAILED;
    }

    public void restart(byte[] newRequestHash) {
        status = Status.PROCESSING;
        requestHash = newRequestHash;
        responseStatus = null;
        responseReference = null;
    }

    public boolean sameRequest(byte[] hash) {
        return Arrays.equals(requestHash, hash);
    }

    public Status getStatus() { return status; }
    public Integer getResponseStatus() { return responseStatus; }
    public String getResponseReference() { return responseReference; }
    public Instant getExpiresAt() { return expiresAt; }

    /** Composite primary key. */
    public static class Key implements Serializable {
        private String tenantPublicId;
        private byte[] actorKeyHash;
        private String operationCode;
        private String idempotencyKey;

        protected Key() {
        }

        public Key(String tenantPublicId, byte[] actorKeyHash, String operationCode, String idempotencyKey) {
            this.tenantPublicId = tenantPublicId;
            this.actorKeyHash = actorKeyHash;
            this.operationCode = operationCode;
            this.idempotencyKey = idempotencyKey;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantPublicId, k.tenantPublicId)
                    && Arrays.equals(actorKeyHash, k.actorKeyHash) && Objects.equals(operationCode, k.operationCode)
                    && Objects.equals(idempotencyKey, k.idempotencyKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantPublicId, Arrays.hashCode(actorKeyHash), operationCode, idempotencyKey);
        }
    }
}
