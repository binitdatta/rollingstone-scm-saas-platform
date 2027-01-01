package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * The command log of returns to inventory-service, written in the same transaction as the change: RECEIVE (into status RETURNED),
 * REGRADE (into the status of the disposition), SCRAP (off hand). command_uuid is the Idempotency-Key, so resending is safe.
 */
@Entity
@Table(name = "return_command", catalog = "scm_returns_db")
public class ReturnCommand extends GovernedEntity {

    public enum Operation { RECEIVE, REGRADE, SCRAP }

    public enum Status { PENDING, CONFIRMED, FAILED, REPLACED }

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "disposition_id", updatable = false)
    private Long dispositionId;

    @Column(name = "command_uuid", nullable = false, updatable = false, columnDefinition = "binary(16)", length = 16)
    private byte[] commandUuid;

    @Column(name = "target_domain", nullable = false, updatable = false, length = 64)
    private String targetDomain;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "operation", nullable = false, updatable = false, length = 64)
    private Operation operation;

    @Column(name = "quantity", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal quantity;

    @Column(name = "on_behalf_of", updatable = false, length = 255)
    private String onBehalfOf;

    @Column(name = "submitted_at", nullable = false, updatable = false)
    private Instant submittedAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "result_ref", length = 64)
    private String resultRef;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "attempts", nullable = false, columnDefinition = "int unsigned")
    private Integer attempts;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    protected ReturnCommand() {
    }

    public ReturnCommand(String tenantId, Long authorizationId, Long receiptLineId, Long dispositionId, byte[] commandUuid, String targetDomain, Operation operation, BigDecimal quantity, String onBehalfOf, Instant submittedAt) {
        super(tenantId);
        this.authorizationId = authorizationId;
        this.receiptLineId = receiptLineId;
        this.dispositionId = dispositionId;
        this.commandUuid = commandUuid;
        this.targetDomain = targetDomain;
        this.operation = operation;
        this.quantity = quantity;
        this.onBehalfOf = onBehalfOf;
        this.submittedAt = submittedAt;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public Long getReceiptLineId() { return receiptLineId; }
    public Long getDispositionId() { return dispositionId; }
    public byte[] getCommandUuid() { return commandUuid; }
    public String getTargetDomain() { return targetDomain; }
    public Operation getOperation() { return operation; }
    public BigDecimal getQuantity() { return quantity; }
    public String getOnBehalfOf() { return onBehalfOf; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getResultRef() { return resultRef; }
    public void setResultRef(String resultRef) { this.resultRef = resultRef; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }
    public Integer getAttempts() { return attempts; }
    public void setAttempts(Integer attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public void setNextAttemptAt(Instant nextAttemptAt) { this.nextAttemptAt = nextAttemptAt; }

    public interface Repository extends GovernedRepository<ReturnCommand> {
        List<ReturnCommand> findByTenantIdAndAuthorizationIdOrderById(String tenantId, Long authorizationId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        @Query("select e.authorizationId from ReturnCommand e where e.id = :id")
        Long authorizationIdOf(@Param("id") Long id);

        @Query("select e.id from ReturnCommand e where e.authorizationId = :authorizationId and e.status = :status order by e.id")
        List<Long> idsOf(@Param("authorizationId") Long authorizationId, @Param("status") Status status);

        /** Commands still to send, oldest first, across tenants (the dispatcher's work list). */
        @Query("select e.id from ReturnCommand e where e.status = :status and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.id")
        List<Long> due(@Param("status") Status status, @Param("now") Instant now, Pageable pageable);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from ReturnCommand e where e.id = :id")
        ReturnCommand lockById(@Param("id") Long id);
    }
}
