package com.adcausalrisk.backend.doctor;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Doctor-only today workbench queues. */
@RestController
public class DoctorWorkbenchController {
    private final DoctorWorkbenchService service;

    public DoctorWorkbenchController(DoctorWorkbenchService service) {
        this.service = service;
    }

    @GetMapping("/api/doctor/workbench")
    public Envelope<DoctorWorkbenchService.Workbench> workbench(
            @RequestParam(defaultValue = "5") int limit, Authentication authentication) {
        AppUserPrincipal user = (AppUserPrincipal) authentication.getPrincipal();
        return Envelope.success(service.load(user, limit));
    }
}
