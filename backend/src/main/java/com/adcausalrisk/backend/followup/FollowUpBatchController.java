package com.adcausalrisk.backend.followup;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

@RestController
public class FollowUpBatchController {
    public record Request(@Valid List<FollowUpBatchService.Item> items) {}

    private final FollowUpBatchService service;

    public FollowUpBatchController(FollowUpBatchService service) {
        this.service = service;
    }

    @PostMapping("/api/follow-ups/batch")
    public Envelope<FollowUpBatchService.BatchResult> batch(
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody Request body,
            Authentication auth) {
        return Envelope.success(
                service.submit((AppUserPrincipal) auth.getPrincipal(), key, body.items()));
    }
}
