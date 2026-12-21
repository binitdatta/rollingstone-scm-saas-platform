package com.rollingstone.scm.warehouseoutbound.common.error;

import org.springframework.http.HttpStatus;

/**
 * Base class of every business error this service reports. Each subclass maps to exactly one HTTP status and
 * carries a stable machine-readable {@code errorCode} that clients (Angular, Postman tests, AI agents) can branch on.
 */
public abstract class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String errorCode;

    protected ApiException(HttpStatus status, String errorCode, String message) {
        super(message);
        this.status = status;
        this.errorCode = errorCode;
    }

    public HttpStatus status() {
        return status;
    }

    public String errorCode() {
        return errorCode;
    }

    /** 404 - resource does not exist, or exists in a tenant the caller may not see (never reveal which). */
    public static class NotFound extends ApiException {
        public NotFound(String resource, Object id) {
            super(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", resource + " '" + id + "' was not found");
        }
    }

    /** 403 - authenticated and holding a role, but an attribute rule (scope, segregation of duties) forbids it. */
    public static class Forbidden extends ApiException {
        public Forbidden(String errorCode, String message) {
            super(HttpStatus.FORBIDDEN, errorCode, message);
        }
    }

    /** 410 - the resource existed but is gone for good (e.g. an expired export file). */
    public static class Gone extends ApiException {
        public Gone(String errorCode, String message) {
            super(HttpStatus.GONE, errorCode, message);
        }
    }

    /** 409 - uniqueness or state conflict, e.g. duplicate code or a job already running. */
    public static class Conflict extends ApiException {
        public Conflict(String errorCode, String message) {
            super(HttpStatus.CONFLICT, errorCode, message);
        }
    }

    /** 422 - request is well-formed but violates a business rule (state machine, hierarchy, dates). */
    public static class BusinessRule extends ApiException {
        public BusinessRule(String errorCode, String message) {
            super(HttpStatus.UNPROCESSABLE_CONTENT, errorCode, message);
        }
    }

    /** 400 - malformed input not caught by bean validation (e.g. invalid JSON document in a JSON column). */
    public static class BadRequest extends ApiException {
        public BadRequest(String errorCode, String message) {
            super(HttpStatus.BAD_REQUEST, errorCode, message);
        }
    }

    /** 428 - optimistic-locking precondition (If-Match) or Idempotency-Key is mandatory and missing. */
    public static class PreconditionRequired extends ApiException {
        public PreconditionRequired(String errorCode, String message) {
            super(HttpStatus.PRECONDITION_REQUIRED, errorCode, message);
        }
    }

    /** 412 - the If-Match version is stale: somebody else changed the resource first. */
    public static class PreconditionFailed extends ApiException {
        public PreconditionFailed(String resource, long expected, long actual) {
            super(HttpStatus.PRECONDITION_FAILED, "VERSION_MISMATCH",
                    resource + " was modified by someone else (your version " + expected + ", current version "
                            + actual + "). Reload and retry.");
        }
    }

    /** 503 - a service this one depends on (reference-data-service) cannot answer; nothing was changed. */
    public static class Unavailable extends ApiException {
        public Unavailable(String errorCode, String message) {
            super(HttpStatus.SERVICE_UNAVAILABLE, errorCode, message);
        }
    }
}
