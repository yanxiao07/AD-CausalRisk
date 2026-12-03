package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/research/projects")
public class ResearchCohortController {
    private final ResearchCohortService cohorts;

    public ResearchCohortController(ResearchCohortService cohorts) {
        this.cohorts = cohorts;
    }

    @GetMapping
    public Envelope<List<ResearchCohortService.ProjectSummary>> projects(
            @AuthenticationPrincipal AppUserPrincipal principal) {
        return Envelope.success(cohorts.projects(principal));
    }

    @GetMapping("/{projectCode}/cohorts")
    public Envelope<List<ResearchCohortService.VersionView>> versions(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String projectCode) {
        return Envelope.success(cohorts.versions(principal, projectCode));
    }

    @PostMapping("/{projectCode}/cohorts/preview")
    public Envelope<ResearchCohortService.Preview> preview(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String projectCode,
            @RequestBody ResearchCohortService.DraftRequest request) {
        return Envelope.success(cohorts.preview(principal, projectCode, request));
    }

    @PostMapping("/{projectCode}/cohorts")
    public Envelope<ResearchCohortService.VersionView> createDraft(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String projectCode,
            @RequestBody ResearchCohortService.DraftRequest request) {
        return Envelope.success(cohorts.createDraft(principal, projectCode, request));
    }

    @PutMapping("/{projectCode}/cohorts/{cohortId}")
    public Envelope<ResearchCohortService.VersionView> updateDraft(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String projectCode,
            @PathVariable String cohortId,
            @RequestBody ResearchCohortService.DraftRequest request) {
        return Envelope.success(cohorts.updateDraft(principal, projectCode, cohortId, request));
    }

    @PostMapping("/{projectCode}/cohorts/{cohortId}/freeze")
    public Envelope<ResearchCohortService.VersionView> freeze(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String projectCode,
            @PathVariable String cohortId) {
        return Envelope.success(cohorts.freeze(principal, projectCode, cohortId));
    }

    @GetMapping("/{projectCode}/completeness")
    public Envelope<ResearchCohortService.Completeness> completeness(
            @AuthenticationPrincipal AppUserPrincipal principal,
            @PathVariable String projectCode,
            @RequestParam(required = false) String cohortId) {
        return Envelope.success(cohorts.completeness(principal, projectCode, cohortId));
    }
}
