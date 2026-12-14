package com.rollingstone.scm.audit.event;

import java.util.HexFormat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.rollingstone.scm.audit.event.AuditTypes.Decision;

/** Authentication / authorization detail (1:1). Token and session ids are only ever stored as SHA-256 hashes. */
@Entity
@Immutable
@Table(name = "audit_security_detail")
public class AuditSecurityDetail {

    @Id
    @Column(name = "audit_id")
    private Long auditId;

    @Column(name = "authentication_method", length = 64)
    private String authenticationMethod;

    @Column(name = "authorization_policy", length = 128)
    private String authorizationPolicy;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false)
    private Decision decision;

    @Column(name = "token_id_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] tokenIdHash;

    @Column(name = "session_id_hash", columnDefinition = "binary(32)", length = 32)
    private byte[] sessionIdHash;

    @Column(name = "requested_scopes", columnDefinition = "json")
    private String requestedScopes;

    @Column(name = "granted_scopes", columnDefinition = "json")
    private String grantedScopes;

    @Column(name = "failure_code", length = 128)
    private String failureCode;

    protected AuditSecurityDetail() {
    }

    public AuditSecurityDetail(Long auditId, AuditRecord.SecurityDetail s, String requestedScopesJson, String grantedScopesJson) {
        this.auditId = auditId;
        this.authenticationMethod = s.authenticationMethod();
        this.authorizationPolicy = s.authorizationPolicy();
        this.decision = s.decision();
        this.tokenIdHash = s.tokenIdHash() == null ? null : HexFormat.of().parseHex(s.tokenIdHash());
        this.sessionIdHash = s.sessionIdHash() == null ? null : HexFormat.of().parseHex(s.sessionIdHash());
        this.requestedScopes = requestedScopesJson;
        this.grantedScopes = grantedScopesJson;
        this.failureCode = s.failureCode();
    }

    public Long getAuditId() { return auditId; }
    public String getAuthenticationMethod() { return authenticationMethod; }
    public String getAuthorizationPolicy() { return authorizationPolicy; }
    public Decision getDecision() { return decision; }
    public byte[] getTokenIdHash() { return tokenIdHash; }
    public byte[] getSessionIdHash() { return sessionIdHash; }
    public String getRequestedScopes() { return requestedScopes; }
    public String getGrantedScopes() { return grantedScopes; }
    public String getFailureCode() { return failureCode; }

    public interface Repository extends JpaRepository<AuditSecurityDetail, Long> {
    }
}
