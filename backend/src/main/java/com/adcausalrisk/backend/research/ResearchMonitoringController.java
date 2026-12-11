package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/research/monitoring")
public class ResearchMonitoringController {
    private final ResearchMonitoringService monitoring;

    ResearchMonitoringController(ResearchMonitoringService monitoring) {
        this.monitoring = monitoring;
    }

    @GetMapping
    public Envelope<?> catalog(@AuthenticationPrincipal AppUserPrincipal actor) {
        return Envelope.success(monitoring.catalog(actor));
    }

    @PostMapping(path = "/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Envelope<?> run(@AuthenticationPrincipal AppUserPrincipal actor, @RequestBody byte[] request) {
        return Envelope.success(monitoring.run(actor, request));
    }

    @GetMapping("/runs/{id}")
    public Envelope<?> read(@AuthenticationPrincipal AppUserPrincipal actor, @PathVariable String id) {
        return Envelope.success(monitoring.get(actor, id));
    }
}
