package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Administrator patient master index endpoints. */
@RestController
@RequestMapping("/api/admin/patients")
public class PatientIndexController {

    private final PatientIndexService service;

    public PatientIndexController(PatientIndexService service) {
        this.service = service;
    }

    public record MergeBody(List<Long> subjectIds, String displayName, String reason) {}

    public record RollbackBody(String reason) {}

    @GetMapping
    public Envelope<List<PatientIndexService.PatientRow>> patients(Authentication authentication) {
        return Envelope.success(service.patients(principal(authentication)));
    }

    @GetMapping("/subjects")
    public Envelope<List<PatientIndexService.SubjectRow>> subjects(Authentication authentication) {
        return Envelope.success(service.subjects(principal(authentication)));
    }

    @GetMapping("/operations")
    public Envelope<List<PatientIndexService.MergeOperation>> operations(
            Authentication authentication) {
        return Envelope.success(service.operations(principal(authentication)));
    }

    @PostMapping("/merge")
    public Envelope<PatientIndexService.MergeResult> merge(
            @RequestBody MergeBody body, Authentication authentication) {
        return Envelope.success(service.merge(
                principal(authentication),
                new PatientIndexService.MergeRequest(body.subjectIds(), body.displayName(), body.reason())));
    }

    @PostMapping("/{patientId}/rollback")
    public Envelope<Void> rollback(
            @PathVariable long patientId,
            @RequestBody(required = false) RollbackBody body,
            Authentication authentication) {
        service.rollback(
                principal(authentication),
                patientId,
                body == null ? null : body.reason());
        return Envelope.success(null);
    }

    private static AppUserPrincipal principal(Authentication authentication) {
        return (AppUserPrincipal) authentication.getPrincipal();
    }
}
