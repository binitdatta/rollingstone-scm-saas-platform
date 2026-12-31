package com.rollingstone.scm.warehouseoutbound.idempotency;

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
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Outcome of a create sent with an {@code Idempotency-Key}, scoped by tenant, caller and operation. A client that
 * timed out can resend the same request and gets the record created the first time instead of a duplicate.
 */
@Entity
@Table(name = "idempotency_request")
@IdClass(IdempotencyRequest.Key.class)
public class IdempotencyRequest implements Persistable<IdempotencyRequest.Key> {

    public enum State { IN_PROGRESS, COMPLETED }

    @Id
    @Column(name = "tenant_id", length = 64)
    private String tenantId;

    @Id
    @Column(name = "client_subject_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] clientSubjectHash;

    @Id
    @Column(name = "operation_code", length = 100)
    private String operationCode;

    @Id
    @Column(name = "request_key", length = 128)
    private String requestKey;

    @Column(name = "request_hash", nullable = false, columnDefinition = "binary(32)", length = 32)
    private byte[] requestHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false)
    private State state;

    @Column(name = "response_status", columnDefinition = "smallint unsigned")
    private Integer responseStatus;

    @Column(name = "response_resource_id")
    private Long responseResourceId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** True until it is in the database: then save() inserts, and of two that arrive together the primary key refuses the second. */
    @Transient
    private boolean fresh = true;

    protected IdempotencyRequest() {
    }

    @Override
    @JsonIgnore
    public Key getId() { return new Key(tenantId, clientSubjectHash, operationCode, requestKey); }

    @Override
    @JsonIgnore
    public boolean isNew() { return fresh; }

    @PostLoad
    @PostPersist
    void stored() { fresh = false; }

    public IdempotencyRequest(Key key, byte[] requestHash, Instant now, Instant expiresAt) {
        this.tenantId = key.tenantId;
        this.clientSubjectHash = key.clientSubjectHash;
        this.operationCode = key.operationCode;
        this.requestKey = key.requestKey;
        this.requestHash = requestHash;
        this.state = State.IN_PROGRESS;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public void complete(int httpStatus, Long resourceId) {
        state = State.COMPLETED;
        responseStatus = httpStatus;
        responseResourceId = resourceId;
    }

    public boolean sameRequest(byte[] hash) { return Arrays.equals(requestHash, hash); }
    public State getState() { return state; }
    public Integer getResponseStatus() { return responseStatus; }
    public Long getResponseResourceId() { return responseResourceId; }
    public Instant getExpiresAt() { return expiresAt; }

    public static class Key implements Serializable {
        private String tenantId;
        private byte[] clientSubjectHash;
        private String operationCode;
        private String requestKey;

        protected Key() {
        }

        public Key(String tenantId, byte[] clientSubjectHash, String operationCode, String requestKey) {
            this.tenantId = tenantId;
            this.clientSubjectHash = clientSubjectHash;
            this.operationCode = operationCode;
            this.requestKey = requestKey;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(tenantId, k.tenantId) && Arrays.equals(clientSubjectHash, k.clientSubjectHash)
                    && Objects.equals(operationCode, k.operationCode) && Objects.equals(requestKey, k.requestKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(tenantId, Arrays.hashCode(clientSubjectHash), operationCode, requestKey);
        }
    }

    public interface Repository extends JpaRepository<IdempotencyRequest, Key> {
        @Modifying
        @Query("delete from IdempotencyRequest r where r.expiresAt < :now")
        int deleteExpired(@Param("now") Instant now);
    }
}
