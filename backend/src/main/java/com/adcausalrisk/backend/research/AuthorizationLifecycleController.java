package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.Envelope;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class AuthorizationLifecycleController {
    private final AuthorizationLifecycleService lifecycle;

    public AuthorizationLifecycleController(AuthorizationLifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @GetMapping("/api/admin/research-projects/expiring")
    public Envelope<List<AuthorizationLifecycleService.ExpiringProject>> expiring(
            @RequestParam(defaultValue = "30") int days, Authentication auth) {
        AppUserPrincipal actor = (AppUserPrincipal) auth.getPrincipal();
        if (!actor.roleCodes().contains("ADMIN")) {
            throw new com.adcausalrisk.backend.common.BusinessException(
                    com.adcausalrisk.backend.common.ErrorCode.ACCESS_DENIED, "仅管理员可查看到期授权");
        }
        return Envelope.success(lifecycle.expiring(days));
    }

    /** Operational endpoint; the daily 00:10 scheduler is the normal trigger. */
    @PostMapping("/api/admin/research-projects/expire-now")
    public Envelope<Integer> expireNow(Authentication auth) {
        AppUserPrincipal actor = (AppUserPrincipal) auth.getPrincipal();
        if (!actor.roleCodes().contains("ADMIN")) {
            throw new com.adcausalrisk.backend.common.BusinessException(
                    com.adcausalrisk.backend.common.ErrorCode.ACCESS_DENIED, "仅管理员可触发到期扫描");
        }
        return Envelope.success(lifecycle.expireOverdue());
    }
}
