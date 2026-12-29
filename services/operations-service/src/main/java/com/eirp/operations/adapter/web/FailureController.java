package com.eirp.operations.adapter.web;

import com.eirp.operations.application.FailureDecisions;
import com.eirp.operations.application.FailureDecisions.ReplayResult;
import com.eirp.operations.application.FailureStore;
import com.eirp.operations.application.FailureStore.FailureDetail;
import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.application.FailureStore.ReplayEntry;
import com.eirp.operations.application.Operator;
import com.eirp.operations.domain.Failure;
import com.eirp.operations.domain.FailureState;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/failures")
class FailureController {

    private static final int MAX_REPLAYS = 100;

    private final FailureStore failures;
    private final FailureDecisions decisions;

    FailureController(FailureStore failures, FailureDecisions decisions) {
        this.failures = failures;
        this.decisions = decisions;
    }

    @GetMapping
    Page<Failure> list(
            @RequestParam(required = false) FailureState state,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit) {
        return failures.list(state, before, Requests.pageSize(limit));
    }

    @GetMapping("/{failureId}")
    ResponseEntity<DetailView> find(@PathVariable UUID failureId, Authentication user) {
        boolean operator = user.getAuthorities().stream()
                .anyMatch(permission -> "failures:operate".equals(permission.getAuthority()));
        return ResponseEntity.of(failures.findDetail(failureId).map(detail -> DetailView.from(detail, operator)));
    }

    @PostMapping("/replays")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ReplayResponse replay(@RequestBody ReplayRequest request, @AuthenticationPrincipal Jwt token) {
        List<UUID> ids = request.failureIds();
        if (ids == null || ids.isEmpty() || ids.size() > MAX_REPLAYS || ids.stream().anyMatch(Objects::isNull)) {
            throw new Requests.InvalidRequestException(
                    "failureIds must contain between 1 and " + MAX_REPLAYS + " identifiers");
        }
        return new ReplayResponse(
                decisions.requestReplays(ids, operator(token), Requests.reason(request.reason())));
    }

    @PostMapping("/{failureId}/discard")
    ResponseEntity<Failure> discard(
            @PathVariable UUID failureId, @RequestBody DiscardRequest request, @AuthenticationPrincipal Jwt token) {
        return ResponseEntity.of(
                decisions.discard(failureId, operator(token), Requests.reason(request.reason())));
    }

    private static Operator operator(Jwt token) {
        String name = token.getClaimAsString("preferred_username");
        return new Operator(token.getSubject(), name == null ? token.getSubject() : name);
    }

    record ReplayRequest(List<UUID> failureIds, String reason) {}

    record ReplayResponse(List<ReplayResult> results) {}

    record DiscardRequest(String reason) {}

    /** {@code payload} es legible; {@code payloadBase64} conserva cada byte. Ambos son solo para operadores. */
    record DetailView(
            Failure failure, String traceId, String payload, byte[] payloadBase64, List<ReplayEntry> replays) {

        static DetailView from(FailureDetail detail, boolean operator) {
            return new DetailView(
                    detail.failure(),
                    detail.traceId(),
                    operator ? new String(detail.payload(), StandardCharsets.UTF_8) : null,
                    operator ? detail.payload() : null,
                    detail.replays());
        }
    }
}
