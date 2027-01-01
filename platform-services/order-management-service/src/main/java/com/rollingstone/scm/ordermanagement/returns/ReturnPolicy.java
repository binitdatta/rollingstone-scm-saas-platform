package com.rollingstone.scm.ordermanagement.returns;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.rollingstone.scm.ordermanagement.model.GovernedEntity;
import com.rollingstone.scm.ordermanagement.model.GovernedRepository;

/**
 * How long customers may send goods back, up to which value without asking anyone, and what it costs them. One ACTIVE policy per
 * channel; the one without a channel holds for every channel that has none of its own.
 */
@Entity
@Table(name = "return_policy", catalog = "scm_returns_db")
public class ReturnPolicy extends GovernedEntity {

    @Column(name = "policy_code", nullable = false, updatable = false, length = 64)
    private String code;

    @Column(name = "policy_name", nullable = false, length = 200)
    private String name;

    @Column(name = "channel", length = 64)
    private String channelCode;

    @Column(name = "return_days", nullable = false, columnDefinition = "int unsigned")
    private Integer returnDays;

    @Column(name = "auto_approve_limit", nullable = false, precision = 20, scale = 6)
    private BigDecimal autoApproveLimit;

    @Column(name = "limit_currency", nullable = false, columnDefinition = "char(3)")
    private String limitCurrency;

    @Column(name = "restocking_fee_pct", nullable = false, precision = 5, scale = 2)
    private BigDecimal restockingFeePct;

    protected ReturnPolicy() {
    }

    public ReturnPolicy(String tenantId, String code) {
        super(tenantId);
        this.code = code;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getChannelCode() { return channelCode; }
    public void setChannelCode(String channelCode) { this.channelCode = channelCode; }
    public Integer getReturnDays() { return returnDays; }
    public void setReturnDays(Integer returnDays) { this.returnDays = returnDays; }
    public BigDecimal getAutoApproveLimit() { return autoApproveLimit; }
    public void setAutoApproveLimit(BigDecimal autoApproveLimit) { this.autoApproveLimit = autoApproveLimit; }
    public String getLimitCurrency() { return limitCurrency; }
    public void setLimitCurrency(String limitCurrency) { this.limitCurrency = limitCurrency; }
    public BigDecimal getRestockingFeePct() { return restockingFeePct; }
    public void setRestockingFeePct(BigDecimal restockingFeePct) { this.restockingFeePct = restockingFeePct; }

    public interface Repository extends GovernedRepository<ReturnPolicy> {
        Optional<ReturnPolicy> findByTenantIdAndCode(String tenantId, String code);

        List<ReturnPolicy> findByTenantIdAndLifecycleStatusOrderById(String tenantId, Lifecycle status);

        boolean existsByTenantIdAndCode(String tenantId, String code);

        @Query("select e from ReturnPolicy e where e.tenantId = :tenantId and (:status is null or e.lifecycleStatus = :status)"
                + " and (:q is null or lower(e.code) like :q or lower(e.name) like :q)")
        Page<ReturnPolicy> search(@Param("tenantId") String tenantId, @Param("status") Lifecycle status, @Param("q") String q, Pageable pageable);
    }
}
