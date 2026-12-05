package com.adcausalrisk.backend.subject;

import java.util.List;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

@RestController
public class ObservationRecordController {
    private final ObservationRecordService service;

    public ObservationRecordController(ObservationRecordService service) {
        this.service = service;
    }

    @GetMapping("/api/subjects/{subjectId}/observation-records")
    public Envelope<List<ObservationRecordService.View>> list(
            @PathVariable long subjectId, Authentication auth) {
        return Envelope.success(service.current(subjectId, (AppUserPrincipal) auth.getPrincipal()));
    }

    @PostMapping("/api/subjects/{subjectId}/observation-records")
    public Envelope<ObservationRecordService.View> create(
            @PathVariable long subjectId,
            @RequestBody ObservationRecordService.CreateRequest request,
            Authentication auth) {
        return Envelope.success(service.create(subjectId, request, (AppUserPrincipal) auth.getPrincipal()));
    }

    @PutMapping("/api/subjects/{subjectId}/observation-records/{observationId}")
    public Envelope<ObservationRecordService.View> correct(
            @PathVariable long subjectId,
            @PathVariable long observationId,
            @RequestBody ObservationRecordService.CorrectRequest request,
            Authentication auth) {
        return Envelope.success(service.correct(
                subjectId, observationId, request, (AppUserPrincipal) auth.getPrincipal()));
    }
}
