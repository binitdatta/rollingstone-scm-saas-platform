package com.rollingstone.scm.ordermanagement.returns;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * A serial number that came back, and the disposition it went into.
 */
@Entity
@Table(name = "return_serial", catalog = "scm_returns_db")
public class ReturnSerial extends GovernedEntity {

    @Column(name = "receipt_line_id", nullable = false, updatable = false)
    private Long receiptLineId;

    @Column(name = "item_ref", nullable = false, updatable = false, length = 64)
    private String itemRef;

    @Column(name = "serial_number", nullable = false, updatable = false, length = 200)
    private String serialNumber;

    @Column(name = "disposition_id")
    private Long dispositionId;

    protected ReturnSerial() {
    }

    public ReturnSerial(String tenantId, Long receiptLineId, String itemRef, String serialNumber) {
        super(tenantId);
        this.receiptLineId = receiptLineId;
        this.itemRef = itemRef;
        this.serialNumber = serialNumber;
    }

    public Long getReceiptLineId() { return receiptLineId; }
    public String getItemRef() { return itemRef; }
    public String getSerialNumber() { return serialNumber; }
    public Long getDispositionId() { return dispositionId; }
    public void setDispositionId(Long dispositionId) { this.dispositionId = dispositionId; }

    public interface Repository extends GovernedRepository<ReturnSerial> {
        List<ReturnSerial> findByTenantIdAndReceiptLineIdOrderById(String tenantId, Long receiptLineId);

        List<ReturnSerial> findByTenantIdAndDispositionIdOrderById(String tenantId, Long dispositionId);
    }
}
