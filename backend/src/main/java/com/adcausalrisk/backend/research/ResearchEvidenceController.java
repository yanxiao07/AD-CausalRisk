package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
public class ResearchEvidenceController {
    private final ResearchEvidenceService evidence;

    private final ResearchExperimentPackages packages;
    private final AuditService audit;

    public ResearchEvidenceController(ResearchEvidenceService evidence, ResearchExperimentPackages packages,
                                      AuditService audit) {
        this.evidence = evidence;
        this.packages = packages;
        this.audit = audit;
    }

    @GetMapping("/api/research/evidence")
    public Envelope<?> catalog(Authentication auth) {
        return Envelope.success(evidence.catalog((AppUserPrincipal) auth.getPrincipal()));
    }

    @GetMapping("/api/research/evidence/experiment-configs/{kind}")
    public ResponseEntity<byte[]> downloadExperimentConfig(@PathVariable String kind, Authentication auth) {
        var user = (AppUserPrincipal) auth.getPrincipal();
        ResearchEvidenceService.authorize(user);
        var attachment = packages.download(kind);
        audit.recordQuietly(user.userId(), "RESEARCH_EXPERIMENT_CONFIG_DOWNLOAD",
                "kind=" + kind + " sha256=" + attachment.sha256());
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(attachment.filename()).build().toString())
                .header("X-Content-SHA256", attachment.sha256())
                .body(attachment.bytes());
    }

    @GetMapping("/api/research/evidence/{key}")
    public Envelope<?> report(@PathVariable String key, Authentication auth) {
        return Envelope.success(evidence.evidence(key, (AppUserPrincipal) auth.getPrincipal()));
    }
}
