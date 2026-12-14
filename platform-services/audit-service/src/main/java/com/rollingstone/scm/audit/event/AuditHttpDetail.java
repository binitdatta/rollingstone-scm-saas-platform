package com.rollingstone.scm.audit.event;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;
import org.springframework.data.jpa.repository.JpaRepository;

/** HTTP detail of an audit event (1:1, shares the audit_id primary key). */
@Entity
@Immutable
@Table(name = "audit_http_detail")
public class AuditHttpDetail {

    @Id
    @Column(name = "audit_id")
    private Long auditId;

    @Column(name = "http_method", length = 16)
    private String httpMethod;

    @Column(name = "route_template", length = 512)
    private String routeTemplate;

    @Column(name = "status_code", columnDefinition = "smallint unsigned")
    private Integer statusCode;

    @Column(name = "source_ip", columnDefinition = "varbinary(16)", length = 16)
    private byte[] sourceIp;

    @Column(name = "user_agent", length = 512)
    private String userAgent;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "request_id", length = 128)
    private String requestId;

    protected AuditHttpDetail() {
    }

    public AuditHttpDetail(Long auditId, AuditRecord.HttpDetail h) {
        this.auditId = auditId;
        this.httpMethod = h.httpMethod();
        this.routeTemplate = h.routeTemplate();
        this.statusCode = h.statusCode();
        this.sourceIp = IpAddresses.toBytes(h.sourceIp());
        this.userAgent = h.userAgent();
        this.durationMs = h.durationMs();
        this.requestId = h.requestId();
    }

    public AuditRecord.HttpDetail toRecord() {
        return new AuditRecord.HttpDetail(httpMethod, routeTemplate, statusCode, IpAddresses.fromBytes(sourceIp), userAgent,
                durationMs, requestId);
    }

    public Long getAuditId() { return auditId; }

    public interface Repository extends JpaRepository<AuditHttpDetail, Long> {
    }
}
