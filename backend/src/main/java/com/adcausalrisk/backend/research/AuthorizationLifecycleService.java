package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.notification.NotificationService;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** Daily lifecycle for research project approvals: expire and warn before they lapse. */
@Service
public class AuthorizationLifecycleService {
    public record ExpiringProject(String projectCode, String name, String ethicsRef,
                                  LocalDate approvalExpiresAt, long daysLeft) {}

    private final JdbcTemplate jdbc;
    private final NotificationService notifications;
    private final AuditService audit;
    private final Clock clock;
    private final boolean enabled;

    public AuthorizationLifecycleService(
            JdbcTemplate jdbc,
            NotificationService notifications,
            AuditService audit,
            Clock clock,
            @Value("${app.validation.expiry-scan-enabled:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.audit = audit;
        this.clock = clock;
        this.enabled = enabled;
    }

    @Scheduled(cron = "0 10 0 * * *", zone = "Asia/Shanghai")
    public void scheduledScan() {
        if (enabled) expireOverdue();
    }

    @Transactional
    public int expireOverdue() {
        LocalDate today = LocalDate.now(clock);
        List<String> expired = jdbc.queryForList(
                "SELECT project_code FROM research_project "
                        + "WHERE status='ACTIVE' AND approval_expires_at IS NOT NULL AND approval_expires_at < ?",
                String.class,
                today);
        if (expired.isEmpty()) return 0;
        LocalDateTime now = LocalDateTime.now(clock);
        for (String code : expired) {
            jdbc.update("UPDATE research_project SET status='SUSPENDED',updated_at=? "
                    + "WHERE project_code=? AND status='ACTIVE'", now, code);
            audit.recordQuietly(null, "RESEARCH_PROJECT_EXPIRED", "project=" + code + " expired=" + today);
            notifications.createForRole(
                    "ADMIN",
                    "研究项目批件已失效",
                    "项目 " + code + " 的伦理批件已到期，已自动置为 SUSPENDED，请复核。",
                    "/admin/validation",
                    java.time.Instant.now());
        }
        return expired.size();
    }

    public List<ExpiringProject> expiring(int days) {
        int horizon = Math.max(1, Math.min(days, 365));
        LocalDate today = LocalDate.now(clock);
        return jdbc.query(
                "SELECT project_code,name,ethics_ref,approval_expires_at FROM research_project "
                        + "WHERE status='ACTIVE' AND approval_expires_at IS NOT NULL "
                        + "AND approval_expires_at BETWEEN ? AND ? ORDER BY approval_expires_at,project_code",
                (row, i) ->
                        new ExpiringProject(
                                row.getString(1),
                                row.getString(2),
                                row.getString(3),
                                row.getDate(4).toLocalDate(),
                                java.time.temporal.ChronoUnit.DAYS.between(today, row.getDate(4).toLocalDate())),
                today,
                today.plusDays(horizon));
    }
}
