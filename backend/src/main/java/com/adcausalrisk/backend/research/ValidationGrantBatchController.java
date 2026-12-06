package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class ValidationGrantBatchController {
    private final ValidationGrantBatchService batches;

    ValidationGrantBatchController(ValidationGrantBatchService batches) {
        this.batches = batches;
    }

    @PostMapping("/api/admin/validation-grant-previews")
    public Envelope<ValidationGrantBatchService.Preview> preview(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @Valid @RequestBody ValidationGrantBatchService.PreviewRequest request) {
        return Envelope.success(batches.preview(principal, request));
    }

    @PostMapping("/api/admin/validation-grant-batches")
    public Envelope<ValidationGrantBatchService.BatchResult> submit(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ValidationGrantBatchService.BatchRequest request) {
        return Envelope.success(batches.submit(principal, idempotencyKey, request));
    }
}
