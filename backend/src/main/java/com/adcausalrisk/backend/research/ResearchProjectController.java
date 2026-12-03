package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class ResearchProjectController {
    private final ResearchProjectService service;

    public ResearchProjectController(ResearchProjectService service) {
        this.service = service;
    }

    @GetMapping("/api/admin/research-projects")
    public Envelope<?> list(@AuthenticationPrincipal AppUserPrincipal actor) {
        return Envelope.success(service.list(actor));
    }

    @PostMapping("/api/admin/research-projects")
    public Envelope<?> create(@RequestBody ResearchProjectService.ProjectRequest request,
                              @AuthenticationPrincipal AppUserPrincipal actor) {
        return Envelope.success(service.create(actor, request));
    }

    @PutMapping("/api/admin/research-projects/{code}")
    public Envelope<?> update(@PathVariable String code,
                              @RequestBody ResearchProjectService.ProjectRequest request,
                              @AuthenticationPrincipal AppUserPrincipal actor) {
        return Envelope.success(service.update(actor, code, request));
    }

    @PutMapping("/api/admin/research-projects/{code}/members")
    public Envelope<?> member(@PathVariable String code,
                              @RequestBody ResearchProjectService.MemberRequest request,
                              @AuthenticationPrincipal AppUserPrincipal actor) {
        return Envelope.success(service.setMember(actor, code, request));
    }

    @PostMapping("/api/admin/research-projects/{code}/revalidate")
    public Envelope<?> revalidate(@PathVariable String code,
                                  @AuthenticationPrincipal AppUserPrincipal actor) {
        return Envelope.success(service.revalidate(actor, code));
    }
}
