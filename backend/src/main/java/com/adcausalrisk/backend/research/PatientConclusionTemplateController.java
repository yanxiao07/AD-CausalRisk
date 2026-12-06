package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/patient-conclusion-templates")
public class PatientConclusionTemplateController {

    private final PatientConclusionTemplateService service;

    public PatientConclusionTemplateController(PatientConclusionTemplateService service) {
        this.service = service;
    }

    @GetMapping
    public Envelope<?> list(Authentication auth) {
        return Envelope.success(service.list((AppUserPrincipal) auth.getPrincipal()));
    }
}
