package com.adcausalrisk.backend.subject;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.dto.FeatureCorrectionRequest;

import jakarta.validation.Valid;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class FeatureCorrectionController {
    private final FeatureCorrectionService service;

    public FeatureCorrectionController(FeatureCorrectionService service) {
        this.service = service;
    }

    @PatchMapping("/api/subjects/{subjectId}/features/{featureId}")
    public Envelope<?> correctFeature(
            @PathVariable long subjectId,
            @PathVariable long featureId,
            @Valid @RequestBody FeatureCorrectionRequest request,
            Authentication auth) {
        return Envelope.success(
                service.correctFeature(
                        subjectId, featureId, request, (AppUserPrincipal) auth.getPrincipal()));
    }

    @PatchMapping("/api/subjects/{subjectId}/observations/{observationId}")
    public Envelope<?> correctObservation(
            @PathVariable long subjectId,
            @PathVariable long observationId,
            @Valid @RequestBody FeatureCorrectionRequest request,
            Authentication auth) {
        return Envelope.success(
                service.correctObservation(
                        subjectId, observationId, request, (AppUserPrincipal) auth.getPrincipal()));
    }
}
