package com.eirp.operations.adapter.web;

import com.eirp.operations.application.Operator;
import org.springframework.security.oauth2.jwt.Jwt;

public final class Requests {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_TEXT_LENGTH = 500;

    private Requests() {}

    public static int pageSize(int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new InvalidRequestException("limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        return limit;
    }

    static String reason(String reason) {
        return text("reason", reason);
    }

    public static String text(String field, String value) {
        if (value == null || value.isBlank() || value.length() > MAX_TEXT_LENGTH) {
            throw new InvalidRequestException(field + " must have between 1 and " + MAX_TEXT_LENGTH + " characters");
        }
        return value;
    }

    public static Operator operator(Jwt token) {
        String name = token.getClaimAsString("preferred_username");
        return new Operator(token.getSubject(), name == null ? token.getSubject() : name);
    }

    static class InvalidRequestException extends RuntimeException {
        InvalidRequestException(String message) {
            super(message);
        }
    }
}
