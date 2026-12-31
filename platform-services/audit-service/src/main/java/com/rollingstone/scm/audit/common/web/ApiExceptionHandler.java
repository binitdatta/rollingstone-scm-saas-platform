package com.rollingstone.scm.audit.common.web;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.rollingstone.scm.audit.common.error.ApiException;
import com.rollingstone.scm.audit.ingestion.InvalidAuditEventException;
import com.rollingstone.scm.audit.query.SelfAudit;

/**
 * Translates every failure of the REST API into an RFC 9457 {@code application/problem+json} body:
 * {@code type, title, status, detail, instance} plus {@code errorCode}, {@code correlationId}, {@code timestamp}
 * and, for validation errors, {@code violations}.
 *
 * <p>Security rule: internal details (SQL, stack traces, class names) never leave the service. Unexpected errors are
 * logged with the correlation id and the client gets only that id to quote to support.</p>
 */
@RestControllerAdvice(annotations = org.springframework.web.bind.annotation.RestController.class)
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private static final String TYPE_BASE = "https://errors.rollingstone-scm.example/audit/";

    public record Violation(String field, String message) {
    }

    private final SelfAudit selfAudit;

    public ApiExceptionHandler(SelfAudit selfAudit) {
        this.selfAudit = selfAudit;
    }

    /** A message that violates the audit event contract (REST ingestion): 400 with every violation listed. */
    @ExceptionHandler(InvalidAuditEventException.class)
    ResponseEntity<ProblemDetail> handleInvalidAuditEvent(InvalidAuditEventException ex, HttpServletRequest request) {
        List<Violation> violations = ex.violations().stream().map(v -> {
            int i = v.indexOf(": ");
            return i > 0 ? new Violation(v.substring(0, i), v.substring(i + 2)) : new Violation("event", v);
        }).toList();
        return problem(HttpStatus.BAD_REQUEST, ex.errorCode(), ex.getMessage(), request, violations);
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApi(ApiException ex, HttpServletRequest request) {
        if (ex.status() == HttpStatus.FORBIDDEN) {
            selfAudit.accessDenied(request, ex.errorCode());
        }
        return problem(ex.status(), ex.errorCode(), ex.getMessage(), request, null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> handleBeanValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<Violation> violations = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> new Violation(fe.getField(), fe.getDefaultMessage())).toList();
        List<Violation> global = ex.getBindingResult().getGlobalErrors().stream()
                .map(ge -> new Violation(ge.getObjectName(), ge.getDefaultMessage())).toList();
        List<Violation> all = new java.util.ArrayList<>(violations);
        all.addAll(global);
        return problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request contains invalid fields", request, all);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ProblemDetail> handleConstraint(ConstraintViolationException ex, HttpServletRequest request) {
        List<Violation> violations = ex.getConstraintViolations().stream()
                .map(v -> new Violation(v.getPropertyPath().toString(), v.getMessage())).toList();
        return problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "The request contains invalid values", request, violations);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleUnreadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                "The request body is not valid JSON or contains a value of the wrong type", request, null);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                "Parameter '" + ex.getName() + "' has an invalid value", request, null);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ProblemDetail> handleMissingHeader(MissingRequestHeaderException ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "MISSING_HEADER", "Required header '" + ex.getHeaderName() + "' is missing",
                request, null);
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<ProblemDetail> handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION",
                "The resource was changed by a concurrent request. Reload and retry.", request, null);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ProblemDetail> handleIntegrity(DataIntegrityViolationException ex, HttpServletRequest request) {
        // The database is the last line of defence (unique keys, foreign keys, CHECK constraints). Never echo SQL.
        log.warn("Data integrity violation: {}", ex.getMostSpecificCause().getMessage());
        return problem(HttpStatus.CONFLICT, "DATA_INTEGRITY_VIOLATION",
                "The change conflicts with existing data (duplicate key or invalid reference)", request, null);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> handleAccessDenied(AccessDeniedException ex, HttpServletRequest request) {
        selfAudit.accessDenied(request, "ACCESS_DENIED");
        return problem(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "You are not allowed to perform this operation", request, null);
    }

    @ExceptionHandler({ServletRequestBindingException.class, MissingServletRequestPartException.class})
    ResponseEntity<ProblemDetail> handleMissingInput(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER", ex instanceof MissingServletRequestParameterException p
                ? "Required parameter '" + p.getParameterName() + "' is missing" : "The request lacks a required part", request, null);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleContentType(HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "This endpoint takes application/json", request, null);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ProblemDetail> handleAccept(HttpMediaTypeNotAcceptableException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_ACCEPTABLE, "NOT_ACCEPTABLE", "This endpoint answers in application/json", request, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMethod(HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        return problem(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", ex.getMessage(), request, null);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ProblemDetail> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, "ENDPOINT_NOT_FOUND", "No endpoint " + request.getRequestURI(), request, null);
    }

    public static final String IMPOSSIBLE_CHARACTERS = "A code or number contains characters that codes here never have (for example an accent or a symbol)";

    /**
     * Another request was faster in the same moment: it took the same code or number, changed the same record, or both waited for each other.
     * The database refused this one as a whole, so nothing of it was saved. Null when the error is something else.
     */
    public static ApiException.Conflict conflict(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql) {
                if (sql.getErrorCode() == 1062 || sql.getErrorCode() == 1451 || sql.getErrorCode() == 1452) {
                    return new ApiException.Conflict("DATA_INTEGRITY_VIOLATION", "The change conflicts with existing data (duplicate key or invalid reference)");
                }
                if (sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213) {
                    return new ApiException.Conflict("CONCURRENT_MODIFICATION", "Another request changed the same data at this moment. Nothing was saved: try again.");
                }
            }
            if (t instanceof jakarta.persistence.OptimisticLockException || t instanceof org.hibernate.StaleStateException) {
                return new ApiException.Conflict("CONCURRENT_MODIFICATION", "The resource was changed by a concurrent request. Reload and retry.");
            }
        }
        return null;
    }

    /** MySQL cannot compare a code column (plain ASCII) with such a text. The caller's text is wrong, not the service. */
    public static boolean impossibleCharacters(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException sql && (sql.getErrorCode() == 1267 || sql.getErrorCode() == 3988)) {
                return true;
            }
        }
        return false;
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception ex, HttpServletRequest request) {
        if (impossibleCharacters(ex)) {
            return problem(HttpStatus.BAD_REQUEST, "INVALID_CHARACTERS", IMPOSSIBLE_CHARACTERS, request, null);
        }
        ApiException.Conflict faster = conflict(ex);
        if (faster != null) {
            log.warn("{} {} lost against a request of the same moment: {}", request.getMethod(), request.getRequestURI(), ex.getMessage());
            return problem(HttpStatus.CONFLICT, faster.errorCode(), faster.getMessage(), request, null);
        }
        log.error("Unhandled error on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "An unexpected error occurred. Quote the correlationId when contacting support.", request, null);
    }

    static ResponseEntity<ProblemDetail> problem(HttpStatus status, String errorCode, String detail,
                                                 HttpServletRequest request, List<Violation> violations) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, detail);
        pd.setType(URI.create(TYPE_BASE + errorCode.toLowerCase().replace('_', '-')));
        pd.setTitle(status.getReasonPhrase());
        pd.setInstance(URI.create(request.getRequestURI()));
        pd.setProperties(new java.util.LinkedHashMap<>(Map.of(
                "errorCode", errorCode,
                "correlationId", CorrelationIdFilter.current(),
                "timestamp", Instant.now().toString())));
        if (violations != null && !violations.isEmpty()) {
            pd.setProperty("violations", violations);
        }
        return ResponseEntity.status(status).contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON).body(pd);
    }
}
