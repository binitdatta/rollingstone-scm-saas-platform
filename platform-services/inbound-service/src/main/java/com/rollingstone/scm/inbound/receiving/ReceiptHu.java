package com.rollingstone.scm.inbound.receiving;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import com.rollingstone.scm.inbound.model.GovernedEntity;
import com.rollingstone.scm.inbound.model.GovernedRepository;

/**
 * A pallet or case received under its LPN (licence plate); asn_hu_ref links it to the ASN package it came as.
 */
@Entity
@Table(name = "receipt_hu")
public class ReceiptHu extends GovernedEntity {

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private Long receiptId;

    @Column(name = "lpn", nullable = false, updatable = false, length = 64)
    private String lpn;

    @Column(name = "asn_hu_ref")
    private Long asnHuRef;

    @Column(name = "inventory_hu_ref")
    private Long inventoryHuRef;

    @Column(name = "status", nullable = false, length = 64)
    private String status;

    protected ReceiptHu() {
    }

    public ReceiptHu(String tenantId, Long receiptId, String lpn) {
        super(tenantId);
        this.receiptId = receiptId;
        this.lpn = lpn;
    }

    public Long getReceiptId() { return receiptId; }
    public String getLpn() { return lpn; }
    public Long getAsnHuRef() { return asnHuRef; }
    public void setAsnHuRef(Long asnHuRef) { this.asnHuRef = asnHuRef; }
    public Long getInventoryHuRef() { return inventoryHuRef; }
    public void setInventoryHuRef(Long inventoryHuRef) { this.inventoryHuRef = inventoryHuRef; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public interface Repository extends GovernedRepository<ReceiptHu> {
        Optional<ReceiptHu> findByTenantIdAndReceiptIdAndLpn(String tenantId, Long receiptId, String lpn);

        List<ReceiptHu> findByTenantIdAndReceiptIdOrderById(String tenantId, Long receiptId);
    }
}
