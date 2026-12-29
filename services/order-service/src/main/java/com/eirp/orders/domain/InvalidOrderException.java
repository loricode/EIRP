package com.eirp.orders.domain;

import java.util.List;

public class InvalidOrderException extends RuntimeException {

    public record Violation(String field, String message) {}

    private final transient List<Violation> violations;

    public InvalidOrderException(List<Violation> violations) {
        super("Invalid order: " + violations);
        this.violations = List.copyOf(violations);
    }

    public List<Violation> violations() {
        return violations;
    }
}
