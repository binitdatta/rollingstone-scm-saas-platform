package com.rollingstone.scm.purchaseorder.order;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.purchaseorder.model.GovernedEntity;
import com.rollingstone.scm.purchaseorder.model.GovernedRepository;

/**
 * A purchase order: what the tenant buys from one supplier site, for which organization and legal entity, in one
 * currency. Its status moves only through order commands (submit, approve, issue, acknowledge, receive, close, cancel);
 * every change is in po_status_history. Totals are computed from the lines and charges, never sent by clients:
 * grand total = subtotal + tax + charges - discounts.
 */
@Entity
@Table(name = "purchase_order")
public class PurchaseOrder extends GovernedEntity {

    public enum Status { DRAFT, PENDING_APPROVAL, APPROVED, ISSUED, ACKNOWLEDGED, PARTIALLY_RECEIVED, RECEIVED, CLOSED, CANCELLED }

    @Column(name = "po_number", nullable = false, updatable = false, length = 64)
    private String poNumber;

    @Column(name = "order_type_id", nullable = false)
    private Long orderTypeId;

    @Column(name = "organization_ref", nullable = false, length = 64)
    private String organizationRef;

    @Column(name = "legal_entity_ref", nullable = false, length = 64)
    private String legalEntityRef;

    @Column(name = "supplier_ref", nullable = false, length = 64)
    private String supplierRef;

    @Column(name = "supplier_site_ref", nullable = false, length = 64)
    private String supplierSiteRef;

    @Column(name = "buyer_subject", nullable = false, length = 200)
    private String buyerSubject;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Column(name = "payment_term_code", length = 64)
    private String paymentTermCode;

    @Column(name = "incoterm_code", length = 64)
    private String incotermCode;

    @Column(name = "order_date", nullable = false)
    private LocalDate orderDate;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "submitted_by", length = 255)
    private String submittedBy;

    @Column(name = "revision_number", nullable = false)
    private Integer revisionNumber;

    @Column(name = "subtotal", nullable = false, precision = 20, scale = 6)
    private BigDecimal subtotal;

    @Column(name = "tax_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal taxTotal;

    @Column(name = "charge_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal chargeTotal;

    @Column(name = "discount_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal discountTotal;

    @Column(name = "grand_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal grandTotal;

    protected PurchaseOrder() {
    }

    public PurchaseOrder(String tenantId, String poNumber) {
        super(tenantId);
        this.poNumber = poNumber;
    }

    public String getPoNumber() { return poNumber; }
    public Long getOrderTypeId() { return orderTypeId; }
    public void setOrderTypeId(Long orderTypeId) { this.orderTypeId = orderTypeId; }
    public String getOrganizationRef() { return organizationRef; }
    public void setOrganizationRef(String organizationRef) { this.organizationRef = organizationRef; }
    public String getLegalEntityRef() { return legalEntityRef; }
    public void setLegalEntityRef(String legalEntityRef) { this.legalEntityRef = legalEntityRef; }
    public String getSupplierRef() { return supplierRef; }
    public void setSupplierRef(String supplierRef) { this.supplierRef = supplierRef; }
    public String getSupplierSiteRef() { return supplierSiteRef; }
    public void setSupplierSiteRef(String supplierSiteRef) { this.supplierSiteRef = supplierSiteRef; }
    public String getBuyerSubject() { return buyerSubject; }
    public void setBuyerSubject(String buyerSubject) { this.buyerSubject = buyerSubject; }
    public String getCurrencyCode() { return currencyCode; }
    public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }
    public String getPaymentTermCode() { return paymentTermCode; }
    public void setPaymentTermCode(String paymentTermCode) { this.paymentTermCode = paymentTermCode; }
    public String getIncotermCode() { return incotermCode; }
    public void setIncotermCode(String incotermCode) { this.incotermCode = incotermCode; }
    public LocalDate getOrderDate() { return orderDate; }
    public void setOrderDate(LocalDate orderDate) { this.orderDate = orderDate; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getSubmittedBy() { return submittedBy; }
    public void setSubmittedBy(String submittedBy) { this.submittedBy = submittedBy; }
    public Integer getRevisionNumber() { return revisionNumber; }
    public void setRevisionNumber(Integer revisionNumber) { this.revisionNumber = revisionNumber; }
    public BigDecimal getSubtotal() { return subtotal; }
    public void setSubtotal(BigDecimal subtotal) { this.subtotal = subtotal; }
    public BigDecimal getTaxTotal() { return taxTotal; }
    public void setTaxTotal(BigDecimal taxTotal) { this.taxTotal = taxTotal; }
    public BigDecimal getChargeTotal() { return chargeTotal; }
    public void setChargeTotal(BigDecimal chargeTotal) { this.chargeTotal = chargeTotal; }
    public BigDecimal getDiscountTotal() { return discountTotal; }
    public void setDiscountTotal(BigDecimal discountTotal) { this.discountTotal = discountTotal; }
    public BigDecimal getGrandTotal() { return grandTotal; }
    public void setGrandTotal(BigDecimal grandTotal) { this.grandTotal = grandTotal; }

    public interface Repository extends GovernedRepository<PurchaseOrder> {
        Optional<PurchaseOrder> findByTenantIdAndPoNumber(String tenantId, String poNumber);

        /** Locks the order row for the rest of the transaction (SELECT ... FOR UPDATE). */
        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select p from PurchaseOrder p where p.id = :id")
        PurchaseOrder lockById(@Param("id") Long id);

        boolean existsByTenantIdAndPoNumber(String tenantId, String poNumber);

        /** {@code q} matches the order number, the supplier, or an item code or supplier SKU on one of the order's lines. */
        @Query("""
                select p from PurchaseOrder p where p.tenantId = :tenantId and (:status is null or p.status = :status)
                  and (:supplier is null or p.supplierRef = :supplier) and (:buyer is null or lower(p.buyerSubject) like :buyer)
                  and (:item is null or exists (select 1 from PurchaseOrderLine i where i.tenantId = p.tenantId and i.poId = p.id
                       and i.itemRef = :item))
                  and (:q is null or lower(p.poNumber) like :q or lower(p.supplierRef) like :q
                       or exists (select 1 from PurchaseOrderLine l where l.tenantId = p.tenantId and l.poId = p.id
                                  and (lower(l.itemRef) like :q or lower(l.supplierItemRef) like :q)))
                order by p.id desc""")
        Page<PurchaseOrder> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("supplier") String supplier,
                                   @Param("buyer") String buyer, @Param("item") String item, @Param("q") String q, Pageable pageable);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndOrderTypeIdAndStatusIn(String tenantId, Long orderTypeId, Collection<Status> statuses);

        List<PurchaseOrder> findByTenantIdAndStatusIn(String tenantId, Collection<Status> statuses);
    }
}
