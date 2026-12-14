package com.rollingstone.scm.audit.event;

/** The closed vocabularies of the audit schema (they mirror the MySQL ENUM columns exactly). */
public final class AuditTypes {

    private AuditTypes() {
    }

    /** What kind of evidence this is; drives retention, dashboards and who may read it. */
    public enum Category {
        AUTHENTICATION,  // SEC-014: logins, logouts, token issuance, failures
        AUTHORIZATION,   // SEC-015: access decisions and denials
        ADMINISTRATION,  // SEC-016: security configuration changes (roles, clients, IdPs, principals)
        BUSINESS,        // SHR-009: business state changes (tenant lifecycle, orders, ...)
        INTEGRATION,     // calls to and from external systems
        DATA_ACCESS,     // reads of sensitive data - including reads of the audit trail itself
        CONFIGURATION,   // tenant configuration and feature flags
        AI,              // AIG-010: agent decisions and tool calls
        SYSTEM           // platform-internal events
    }

    public enum ActorType { USER, SERVICE, AI_AGENT, SYSTEM, ANONYMOUS }

    public enum Outcome { SUCCESS, FAILURE, DENIED, ERROR, PENDING }

    public enum Severity { INFO, WARNING, ERROR, CRITICAL }

    /** RESTRICTED events are visible only to auditors and security administrators. */
    public enum Classification { PUBLIC, INTERNAL, CONFIDENTIAL, RESTRICTED }

    public enum Decision { ALLOW, DENY, NOT_APPLICABLE }

    public enum ChangeOperation { INSERT, UPDATE, DELETE }

    public enum ApprovalStatus { NOT_REQUIRED, PENDING, APPROVED, REJECTED }
}
