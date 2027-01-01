package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * What comes back of one order line, in the item's base unit, and why.
 */
@Entity
@Table(name = "return_line", catalog = "scm_returns_db")
public class ReturnLine extends GovernedEntity {

    @Column(name = "authorization_id", nullable = false, updatable = false)
    private Long authorizationId;

    @Column(name = "line_number", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer lineNumber;

    @Column(name = "original_order_line_ref", nullable = false, updatable = false)
    private Long orderLineId;

    @Column(name = "order_line_number", nullable = false, updatable = false, columnDefinition = "int unsigned")
    private Integer orderLineNumber;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "requested_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal requestedQty;

    @Column(name = "authorized_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal authorizedQty;

    @Column(name = "received_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal receivedQty;

    @Column(name = "graded_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal gradedQty;

    @Column(name = "uom", nullable = false, updatable = false, length = 64)
    private String uom;

    @Column(name = "reason_code", nullable = false, updatable = false, length = 64)
    private String reasonCode;

    @Column(name = "comment", updatable = false, length = 1000)
    private String comment;

    protected ReturnLine() {
    }

    public ReturnLine(String tenantId, Long authorizationId, Integer lineNumber, Long orderLineId, Integer orderLineNumber, String itemRef, BigDecimal requestedQty, String uom, String reasonCode, String comment) {
        super(tenantId);
        this.authorizationId = authorizationId;
        this.lineNumber = lineNumber;
        this.orderLineId = orderLineId;
        this.orderLineNumber = orderLineNumber;
        this.itemRef = itemRef;
        this.requestedQty = requestedQty;
        this.uom = uom;
        this.reasonCode = reasonCode;
        this.comment = comment;
    }

    public Long getAuthorizationId() { return authorizationId; }
    public Integer getLineNumber() { return lineNumber; }
    public Long getOrderLineId() { return orderLineId; }
    public Integer getOrderLineNumber() { return orderLineNumber; }
    public String getItemRef() { return itemRef; }
    public BigDecimal getRequestedQty() { return requestedQty; }
    public BigDecimal getAuthorizedQty() { return authorizedQty; }
    public void setAuthorizedQty(BigDecimal authorizedQty) { this.authorizedQty = authorizedQty; }
    public BigDecimal getReceivedQty() { return receivedQty; }
    public void setReceivedQty(BigDecimal receivedQty) { this.receivedQty = receivedQty; }
    public BigDecimal getGradedQty() { return gradedQty; }
    public void setGradedQty(BigDecimal gradedQty) { this.gradedQty = gradedQty; }
    public String getUom() { return uom; }
    public String getReasonCode() { return reasonCode; }
    public String getComment() { return comment; }

    public interface Repository extends GovernedRepository<ReturnLine> {
        List<ReturnLine> findByTenantIdAndAuthorizationIdOrderByLineNumber(String tenantId, Long authorizationId);

        List<ReturnLine> findByTenantIdAndAuthorizationIdInOrderById(String tenantId, Collection<Long> authorizationIds);
    }
}
