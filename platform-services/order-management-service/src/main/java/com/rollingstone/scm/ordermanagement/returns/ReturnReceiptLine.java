package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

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
 * Goods of one line that arrived, and where they were put down. SENDING until inventory has them in stock (status RETURNED),
 * IN_STOCK while they wait for grading, GRADED when every unit has a disposition, FAILED when inventory refused them, WITHDRAWN when such an arrival was
 * taken back because it was entered wrongly.
 */
@Entity
@Table(name = "return_receipt_line", catalog = "scm_returns_db")
public class ReturnReceiptLine extends GovernedEntity {

    public enum Status { SENDING, IN_STOCK, GRADED, FAILED, WITHDRAWN }

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "line_id", nullable = false, updatable = false)
    private Long lineId;

    @Column(name = "received_qty", nullable = false, updatable = false, precision = 20, scale = 6)
    private BigDecimal receivedQty;

    @Column(name = "graded_qty", nullable = false, precision = 20, scale = 6)
    private BigDecimal gradedQty;

    @Column(name = "lot_ref", length = 64)
    private String lotRef;

    @Column(name = "location_ref", nullable = false, length = 64)
    private String locationRef;

    @Column(name = "inventory_balance_ref")
    private Long balanceRef;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    protected ReturnReceiptLine() {
    }

    public ReturnReceiptLine(String tenantId, Long receiptId, Long lineId, BigDecimal receivedQty) {
        super(tenantId);
        this.receiptId = receiptId;
        this.lineId = lineId;
        this.receivedQty = receivedQty;
    }

    public Long getReceiptId() { return receiptId; }
    public Long getLineId() { return lineId; }
    public BigDecimal getReceivedQty() { return receivedQty; }
    public BigDecimal getGradedQty() { return gradedQty; }
    public void setGradedQty(BigDecimal gradedQty) { this.gradedQty = gradedQty; }
    public String getLotRef() { return lotRef; }
    public void setLotRef(String lotRef) { this.lotRef = lotRef; }
    public String getLocationRef() { return locationRef; }
    public void setLocationRef(String locationRef) { this.locationRef = locationRef; }
    public Long getBalanceRef() { return balanceRef; }
    public void setBalanceRef(Long balanceRef) { this.balanceRef = balanceRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReturnReceiptLine> {
        List<ReturnReceiptLine> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);

        Optional<ReturnReceiptLine> findByTenantIdAndId(String tenantId, Long id);

        long countByTenantIdAndStatus(String tenantId, Status status);

        /** Where returned goods were put down last at a facility: the place the next arrival is suggested for. */
        @Query("select l.locationRef from ReturnReceiptLine l, ReturnReceipt r where l.tenantId = :tenantId and r.id = l.receiptId and r.facilityRef = :facility"
                + " and l.balanceRef is not null order by l.id desc")
        List<String> lastLocations(@Param("tenantId") String tenantId, @Param("facility") String facility, Pageable pageable);
    }
}
