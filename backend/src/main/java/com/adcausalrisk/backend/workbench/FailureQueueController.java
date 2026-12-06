package com.adcausalrisk.backend.workbench;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workbench")
public class FailureQueueController {

    private final FailureQueueService service;

    public FailureQueueController(FailureQueueService service) {
        this.service = service;
    }

    @GetMapping("/failures")
    public Envelope<FailureQueueService.FailureQueue> failures(
            @AuthenticationPrincipal AppUserPrincipal user,
            @RequestParam(defaultValue = "ALL") String type,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return Envelope.success(service.load(user, type, status, page, pageSize));
    }
}
