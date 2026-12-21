package com.rollingstone.scm.ordermanagement.order;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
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

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * A customer order taken through a sales channel: who buys (customer code), which legal entity sells (also the
 * inventory owner of the stock reserved for it), in which currency, and its totals (grand = subtotal + tax + freight
 * - discount). DRAFT while it is being taken; placing it reserves stock through the inventory command log.
 */
@Entity
@Table(name = "order_header")
public class OrderHeader extends GovernedEntity {

    public enum Status { DRAFT, PLACED, ALLOCATED, PARTIALLY_ALLOCATED, BACKORDERED, RELEASED, PARTIALLY_SHIPPED, SHIPPED, CLOSED, CANCELLED }

    @Column(name = "order_number", nullable = false, updatable = false, length = 64)
    private String orderNumber;

    @Column(name = "channel_id", nullable = false)
    private Long channelId;

    @Column(name = "customer_ref", length = 64)
    private String customerRef;

    @Column(name = "organization_ref", nullable = false, length = 64)
    private String organizationRef;

    @Column(name = "order_type", nullable = false, length = 64)
    private String orderType;

    @Column(name = "currency_code", nullable = false, columnDefinition = "char(3)")
    private String currencyCode;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = 64)
    private Status status;

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt;

    @Column(name = "subtotal", nullable = false, precision = 20, scale = 6)
    private BigDecimal subtotal;

    @Column(name = "tax_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal taxTotal;

    @Column(name = "freight_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal freightTotal;

    @Column(name = "discount_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal discountTotal;

    @Column(name = "grand_total", nullable = false, precision = 20, scale = 6)
    private BigDecimal grandTotal;

    @Column(name = "revision", nullable = false)
    private Integer revision;

    @Column(name = "comment", length = 1000)
    private String comment;

    protected OrderHeader() {
    }

    public OrderHeader(String tenantId, String orderNumber) {
        super(tenantId);
        this.orderNumber = orderNumber;
    }

    public String getOrderNumber() { return orderNumber; }
    public Long getChannelId() { return channelId; }
    public void setChannelId(Long channelId) { this.channelId = channelId; }
    public String getCustomerRef() { return customerRef; }
    public void setCustomerRef(String customerRef) { this.customerRef = customerRef; }
    public String getOrganizationRef() { return organizationRef; }
    public void setOrganizationRef(String organizationRef) { this.organizationRef = organizationRef; }
    public String getOrderType() { return orderType; }
    public void setOrderType(String orderType) { this.orderType = orderType; }
    public String getCurrencyCode() { return currencyCode; }
    public void setCurrencyCode(String currencyCode) { this.currencyCode = currencyCode; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getPlacedAt() { return placedAt; }
    public void setPlacedAt(Instant placedAt) { this.placedAt = placedAt; }
    public BigDecimal getSubtotal() { return subtotal; }
    public void setSubtotal(BigDecimal subtotal) { this.subtotal = subtotal; }
    public BigDecimal getTaxTotal() { return taxTotal; }
    public void setTaxTotal(BigDecimal taxTotal) { this.taxTotal = taxTotal; }
    public BigDecimal getFreightTotal() { return freightTotal; }
    public void setFreightTotal(BigDecimal freightTotal) { this.freightTotal = freightTotal; }
    public BigDecimal getDiscountTotal() { return discountTotal; }
    public void setDiscountTotal(BigDecimal discountTotal) { this.discountTotal = discountTotal; }
    public BigDecimal getGrandTotal() { return grandTotal; }
    public void setGrandTotal(BigDecimal grandTotal) { this.grandTotal = grandTotal; }
    public Integer getRevision() { return revision; }
    public void setRevision(Integer revision) { this.revision = revision; }
    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public interface Repository extends GovernedRepository<OrderHeader> {
        Optional<OrderHeader> findByTenantIdAndOrderNumber(String tenantId, String orderNumber);

        Optional<OrderHeader> findByTenantIdAndId(String tenantId, Long id);

        boolean existsByTenantIdAndOrderNumber(String tenantId, String orderNumber);

        long countByTenantId(String tenantId);

        long countByTenantIdAndStatus(String tenantId, Status status);

        long countByTenantIdAndChannelIdAndStatusNotIn(String tenantId, Long channelId, Collection<Status> statuses);

        @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
        @Query("select e from OrderHeader e where e.id = :id")
        OrderHeader lockById(@Param("id") Long id);
        @Query("select e from OrderHeader e where e.tenantId = :tenantId and (:status is null or e.status = :status) and (:channel is null or e.channelId = :channel) and (:customer is null or e.customerRef = :customer) and (:q is null or lower(e.orderNumber) like :q or lower(e.customerRef) like :q)")
        Page<OrderHeader> search(@Param("tenantId") String tenantId, @Param("status") Status status, @Param("channel") Long channel, @Param("customer") String customer, @Param("q") String q, Pageable pageable);
    }
}
