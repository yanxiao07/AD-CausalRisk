package com.adcausalrisk.backend.doctor;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Doctor-facing entry point for marking a care archive as a validation candidate. */
@RestController
public class DoctorValidationCandidateController {
    private final DoctorValidationCandidateService service;

    public DoctorValidationCandidateController(DoctorValidationCandidateService service) {
        this.service = service;
    }

    @GetMapping("/api/doctor/validation-candidates/options")
    public Envelope<List<DoctorValidationCandidateService.ProjectOption>> options(
            Authentication authentication) {
        return Envelope.success(service.options(principal(authentication)));
    }

    @PostMapping("/api/doctor/validation-candidates")
    public Envelope<DoctorValidationCandidateService.CandidateView> create(
            @RequestBody DoctorValidationCandidateService.CandidateRequest request,
            Authentication authentication) {
        return Envelope.success(service.create(principal(authentication), request));
    }

    private AppUserPrincipal principal(Authentication authentication) {
        return (AppUserPrincipal) authentication.getPrincipal();
    }
}
