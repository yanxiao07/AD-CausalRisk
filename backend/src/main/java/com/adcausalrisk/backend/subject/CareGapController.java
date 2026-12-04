package com.adcausalrisk.backend.subject;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Care gaps for one subject's 360 drawer. */
@RestController
public class CareGapController {
    private final CareGapService service;

    public CareGapController(CareGapService service) {
        this.service = service;
    }

    @GetMapping("/api/subjects/{id}/care-gaps")
    public Envelope<CareGapService.CareGapReport> gaps(
            @PathVariable long id, Authentication authentication) {
        return Envelope.success(
                service.inspect(id, (AppUserPrincipal) authentication.getPrincipal()));
    }
}
