package com.rollingstone.scm.gateway.runtime;

import java.util.List;

/** The working copy cannot become a revision: every problem found is listed, not just the first. */
public class InvalidGatewayConfigException extends RuntimeException {

    public record Violation(String field, String message) {
    }

    private final transient List<Violation> violations;

    public InvalidGatewayConfigException(List<Violation> violations) {
        super("The configuration has " + violations.size() + " problem(s); nothing was saved");
        this.violations = List.copyOf(violations);
    }

    public List<Violation> violations() {
        return violations;
    }
}
