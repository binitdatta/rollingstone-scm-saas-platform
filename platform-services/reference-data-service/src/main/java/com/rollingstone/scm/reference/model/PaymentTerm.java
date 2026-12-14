package com.rollingstone.scm.reference.model;

import java.math.BigDecimal;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** When an invoice is due, and the optional early-payment discount (e.g. 2% 10, net 30). */
@Entity
@Table(name = "payment_term")
public class PaymentTerm extends CodedEntity {

    @Column(name = "net_days", nullable = false, columnDefinition = "smallint unsigned")
    private Integer netDays;

    @Column(name = "discount_days", columnDefinition = "smallint unsigned")
    private Integer discountDays;

    @Column(name = "discount_percent", precision = 7, scale = 4)
    private BigDecimal discountPercent;

    protected PaymentTerm() {
    }

    public PaymentTerm(String tenantId, String code) {
        super(tenantId, code);
    }

    public void update(int netDays, Integer discountDays, BigDecimal discountPercent) {
        this.netDays = netDays;
        this.discountDays = discountDays;
        this.discountPercent = discountPercent;
    }

    public int getNetDays() { return netDays; }
    public Integer getDiscountDays() { return discountDays; }
    public BigDecimal getDiscountPercent() { return discountPercent; }

    public interface Repository extends CodedRepository<PaymentTerm> {
    }
}
