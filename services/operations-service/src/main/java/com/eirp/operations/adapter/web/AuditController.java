package com.eirp.operations.adapter.web;

import com.eirp.operations.application.AuditLog;
import com.eirp.operations.application.AuditLog.Entry;
import com.eirp.operations.application.FailureStore.Page;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class AuditController {

    private final AuditLog audit;

    AuditController(AuditLog audit) {
        this.audit = audit;
    }

    @GetMapping("/api/v1/audit")
    Page<Entry> list(
            @RequestParam(required = false) UUID failureId,
            @RequestParam(required = false) UUID incidentId,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit) {
        return audit.list(failureId, incidentId, before, Requests.pageSize(limit));
    }
}
