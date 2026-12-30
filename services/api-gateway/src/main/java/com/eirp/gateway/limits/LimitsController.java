package com.eirp.gateway.limits;

import com.eirp.gateway.limits.LimitsSource.ConfigServerUnavailableException;
import com.eirp.gateway.limits.LimitsSource.InvalidLimitsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class LimitsController {

    private static final Logger log = LoggerFactory.getLogger(LimitsController.class);

    private final LimitsSource source;
    private final ClientLimits limits;

    LimitsController(LimitsSource source, ClientLimits limits) {
        this.source = source;
        this.limits = limits;
    }

    /** Aplica los límites que haya ahora en la configuración central y los devuelve. */
    @PostMapping("/api/v1/config/refresh")
    synchronized Limits refresh(@AuthenticationPrincipal Jwt token) {
        Limits updated = source.fromConfigServer();
        limits.replace(updated);
        log.info("Limits applied by {}: {}", token.getClaimAsString("preferred_username"), updated);
        return updated;
    }

    @ExceptionHandler
    ProblemDetail invalid(InvalidLimitsException e) {
        log.warn("Limits not applied: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.UNPROCESSABLE_CONTENT, "The current limits are kept. " + e.getMessage());
    }

    @ExceptionHandler
    ProblemDetail unavailable(ConfigServerUnavailableException e) {
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE,
                "The current limits are kept. The configuration server is down or cannot read its files");
    }
}
