package com.rollingstone.scm.gateway.runtime;

import java.util.Map;

/** The gateway refuses a request itself. {@code audited} denials become AUTHORIZATION audit events (SEC-015). */
public class GatewayRejection extends RuntimeException {

    private final int status;
    private final String errorCode;
    private final boolean audited;
    private final transient Map<String, String> headers;

    public GatewayRejection(int status, String errorCode, String message, boolean audited, Map<String, String> headers) {
        super(message, null, false, false);
        this.status = status;
        this.errorCode = errorCode;
        this.audited = audited;
        this.headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public static GatewayRejection denied(int status, String errorCode, String message) {
        return new GatewayRejection(status, errorCode, message, true, null);
    }

    public static GatewayRejection upstream(int status, String errorCode, String message) {
        return new GatewayRejection(status, errorCode, message, false, null);
    }

    public int status() { return status; }
    public String errorCode() { return errorCode; }
    public boolean audited() { return audited; }
    public Map<String, String> headers() { return headers; }
}
