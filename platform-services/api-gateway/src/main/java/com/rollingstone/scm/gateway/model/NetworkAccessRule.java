package com.rollingstone.scm.gateway.model;

import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * IP allow / deny rule for a tenant, or for one of its consumers when consumer_id is set. Evaluated highest priority
 * first; the first matching rule decides. If a tenant (or consumer) has ALLOW rules and none matches, the call is
 * denied - an allow-list means "only these".
 */
@Entity
@Table(name = "network_access_rule")
public class NetworkAccessRule {

    public enum Action { ALLOW, DENY }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "rule_id")
    private Long ruleId;

    @Column(name = "tenant_id", nullable = false, columnDefinition = "char(36)", length = 36)
    private String tenantId;

    @Column(name = "consumer_id")
    private Long consumerId;

    @Column(name = "cidr", nullable = false, length = 64)
    private String cidr;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false)
    private Action action;

    @Column(name = "priority", nullable = false)
    private Integer priority;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    protected NetworkAccessRule() {
    }

    public NetworkAccessRule(String tenantId, Long consumerId, String cidr, Action action, int priority) {
        this.tenantId = tenantId;
        this.consumerId = consumerId;
        this.cidr = cidr;
        this.action = action;
        this.priority = priority;
        this.enabled = true;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Long getRuleId() { return ruleId; }
    public String getTenantId() { return tenantId; }
    public Long getConsumerId() { return consumerId; }
    public String getCidr() { return cidr; }
    public Action getAction() { return action; }
    public int getPriority() { return priority; }
    public boolean isEnabled() { return enabled; }

    public interface Repository extends JpaRepository<NetworkAccessRule, Long> {
        List<NetworkAccessRule> findByTenantIdOrderByPriorityDescRuleIdAsc(String tenantId);
    }
}
