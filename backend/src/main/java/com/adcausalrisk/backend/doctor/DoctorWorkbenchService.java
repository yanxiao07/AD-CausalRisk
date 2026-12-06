package com.adcausalrisk.backend.doctor;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.workbench.FailureQueueService;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Read-only aggregation for the doctor workbench.
 *
 * <p>Every query is restricted to subjects the doctor can MANAGE. Counts are computed before
 * limiting the preview rows, so a card and the queue it links to use the same scope.
 */
@Service
public class DoctorWorkbenchService {

    private static final double HIGH_RESEARCH_RISK_THRESHOLD = 0.20;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final FailureQueueService failureQueue;

    public DoctorWorkbenchService(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                                  FailureQueueService failureQueue) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.failureQueue = failureQueue;
    }

    public record Item(
            Long subjectId,
            String subjectCode,
            String alias,
            String title,
            String detail,
            Instant occurredAt,
            String target) {}

    public record Queue(String key, String label, long count, List<Item> items, String target) {}

    public record Workbench(
            Instant generatedAt,
            int limit,
            Queue pendingReview,
            Queue highRiskResearch,
            Queue highRiskLegacy,
            Queue followUpOverdue,
            Queue qualityExceptions,
            Queue reportsUnsigned,
            Queue failedAssessments) {}

    public Workbench load(AppUserPrincipal user, int requestedLimit) {
        requireDoctor(user);
        int limit = Math.max(1, Math.min(20, requestedLimit <= 0 ? 5 : requestedLimit));
        String manage = manageScope("s.id");
        return new Workbench(
                clock.instant(),
                limit,
                pendingReview(user, manage, limit),
                highRiskResearch(user, manage, limit),
                highRiskLegacy(user, manage, limit),
                overdueFollowUps(user, manage, limit),
                qualityExceptions(user, manage, limit),
                unsignedReports(user, manage, limit),
                failedAssessments(user, manage, limit));
    }

    /**
     * All pending reviews, regardless of risk level or source. The high-risk card stays
     * separate so the doctor can still triage the urgent slice first.
     */
    private Queue pendingReview(AppUserPrincipal user, String manage, int limit) {
        String researchSql = """
                SELECT t.id task_id,t.created_at,s.id subject_id,s.subject_code,s.alias
                FROM research_table_task t
                JOIN research_table_snapshot rs ON rs.id=t.snapshot_id
                JOIN subject s ON s.id=rs.subject_id
                WHERE t.status='COMPLETED' AND t.review_status='PENDING'
                  AND t.result_json IS NOT NULL AND
                """ + manage + " ORDER BY t.created_at DESC,t.id DESC";
        List<Item> all = new ArrayList<>(jdbc.query(researchSql, (rs, rowNum) -> new Item(
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                "研究结果待复核",
                "研究模型结果等待医生确认。",
                instant(rs.getTimestamp("created_at")),
                "/reviews?tab=research&taskId=" + rs.getLong("task_id")), user.userId()));

        String legacySql = """
                SELECT r.id assessment_id,r.created_at,s.id subject_id,s.subject_code,s.alias
                FROM risk_assessment r JOIN subject s ON s.id=r.subject_id
                WHERE r.review_status='PENDING' AND
                """ + manage + " ORDER BY r.created_at DESC,r.id DESC";
        all.addAll(jdbc.query(legacySql, (rs, rowNum) -> new Item(
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                "旧规则结果待复核",
                "旧规则评估等待医生确认。",
                instant(rs.getTimestamp("created_at")),
                "/reviews?tab=legacy&assessmentId=" + rs.getLong("assessment_id")), user.userId()));

        all.sort(Comparator.comparing(Item::occurredAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return queue("pendingReview", "待复核结果", all, limit,
                "/reviews?tab=research&managedOnly=true&status=PENDING");
    }

    private Queue highRiskResearch(AppUserPrincipal user, String manage, int limit) {
        String sql = """
                SELECT t.id task_id,t.created_at,t.result_json,s.id subject_id,s.subject_code,s.alias
                FROM research_table_task t
                JOIN research_table_snapshot rs ON rs.id=t.snapshot_id
                JOIN subject s ON s.id=rs.subject_id
                WHERE t.status='COMPLETED' AND t.review_status='PENDING'
                  AND t.result_json IS NOT NULL AND
                """ + manage + " ORDER BY t.created_at DESC,t.id DESC";
        List<Item> all = jdbc.query(sql, (rs, rowNum) -> researchReviewItem(rs), user.userId());
        List<Item> high = new ArrayList<>();
        for (Item item : all) {
            if (item != null) high.add(item);
        }
        return queue("highRiskResearch", "高危研究复核", high, limit,
                "/reviews?tab=research&managedOnly=true&status=PENDING&riskLevel=HIGH");
    }

    private Item researchReviewItem(ResultSet rs) throws SQLException {
        try {
            JsonNode result = json.readTree(rs.getString("result_json"));
            JsonNode cif = result.path("prediction").path("adCif24m");
            if (!cif.isNumber() || cif.asDouble() < HIGH_RESEARCH_RISK_THRESHOLD) return null;
            return new Item(
                    rs.getLong("subject_id"),
                    rs.getString("subject_code"),
                    rs.getString("alias"),
                    "高危研究结果待复核",
                    String.format("AD 24 个月风险 %.2f%%，复核后确认是否发布。", cif.asDouble() * 100),
                    instant(rs.getTimestamp("created_at")),
                    "/reviews?tab=research&taskId=" + rs.getLong("task_id"));
        } catch (Exception ignored) {
            return null;
        }
    }

    private Queue highRiskLegacy(AppUserPrincipal user, String manage, int limit) {
        String sql = """
                SELECT r.id assessment_id,r.created_at,r.risk_level,s.id subject_id,s.subject_code,s.alias
                FROM risk_assessment r JOIN subject s ON s.id=r.subject_id
                WHERE r.review_status='PENDING' AND r.risk_level='HIGH' AND
                """ + manage + " ORDER BY r.created_at DESC,r.id DESC";
        List<Item> items = jdbc.query(sql, (rs, rowNum) -> new Item(
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                "高危旧规则结果待复核",
                "规则评估为高风险，尚未完成人工复核。",
                instant(rs.getTimestamp("created_at")),
                "/reviews?tab=legacy&assessmentId=" + rs.getLong("assessment_id")), user.userId());
        return queue("highRiskLegacy", "高危旧规则复核", items, limit,
                "/reviews?tab=legacy&managedOnly=true&status=PENDING&riskLevel=HIGH");
    }

    private Queue overdueFollowUps(AppUserPrincipal user, String manage, int limit) {
        Timestamp todayStart = Timestamp.from(
                LocalDate.now(clock).atStartOfDay(clock.getZone()).toInstant());
        String sql = """
                SELECT f.id follow_up_id,f.scheduled_at,f.purpose,s.id subject_id,s.subject_code,s.alias
                FROM follow_up_plan f JOIN subject s ON s.id=f.subject_id
                WHERE f.status='PLANNED' AND f.scheduled_at<?
                  AND
                """ + manage + " ORDER BY f.scheduled_at,f.id";
        List<Item> items = jdbc.query(sql, (rs, rowNum) -> new Item(
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                "随访逾期",
                rs.getString("purpose"),
                instant(rs.getTimestamp("scheduled_at")),
                "/followups?view=ALL&due=overdue&managedOnly=true"), todayStart, user.userId());
        return queue("followUpOverdue", "随访逾期", items, limit,
                "/followups?view=ALL&due=overdue&managedOnly=true");
    }

    private Queue qualityExceptions(AppUserPrincipal user, String manage, int limit) {
        String sql = """
                SELECT q.id,q.quality_status,q.issues,q.checked_at,s.id subject_id,s.subject_code,s.alias
                FROM subject s JOIN quality_check q ON q.id=(
                    SELECT q2.id FROM quality_check q2 WHERE q2.subject_id=s.id
                    ORDER BY q2.checked_at DESC,q2.id DESC LIMIT 1)
                WHERE q.quality_status IN ('WARN','BLOCKED') AND
                """ + manage + " ORDER BY q.checked_at DESC,q.id DESC";
        List<Item> items = jdbc.query(sql, (rs, rowNum) -> new Item(
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                "BLOCKED".equals(rs.getString("quality_status")) ? "质控阻断" : "质控需关注",
                truncate(rs.getString("issues"), 160),
                instant(rs.getTimestamp("checked_at")),
                "/quality?status=ISSUES"), user.userId());
        return queue("qualityExceptions", "质控异常", items, limit, "/quality?status=ISSUES");
    }

    private Queue unsignedReports(AppUserPrincipal user, String manage, int limit) {
        String sql = """
                SELECT t.id task_id,t.created_at,s.id subject_id,s.subject_code,s.alias
                FROM research_table_task t
                JOIN research_table_snapshot rs ON rs.id=t.snapshot_id
                JOIN subject s ON s.id=rs.subject_id
                LEFT JOIN patient_research_publication p ON p.id=(
                    SELECT p2.id FROM patient_research_publication p2
                    WHERE p2.task_id=t.id ORDER BY p2.id DESC LIMIT 1)
                WHERE t.status='COMPLETED' AND t.review_status='CONFIRMED'
                  AND (p.id IS NULL OR p.action<>'PUBLISHED') AND
                """ + manage + " ORDER BY t.created_at DESC,t.id DESC";
        List<Item> items = jdbc.query(sql, (rs, rowNum) -> new Item(
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                "报告待签字",
                "结果已确认，尚未向患者发布说明。",
                instant(rs.getTimestamp("created_at")),
                "/reviews?tab=research&taskId=" + rs.getLong("task_id")), user.userId());
        return queue("reportsUnsigned", "报告待签字", items, limit,
                "/reports?publication=UNSIGNED");
    }

    private Queue failedAssessments(AppUserPrincipal user, String manage, int limit) {
        FailureQueueService.FailureQueue failures = failureQueue.load(user, "ALL", "ALL", 1, limit);
        List<Item> items = failures.items().stream()
                .map(failure -> new Item(
                        failure.subjectId(),
                        failure.subjectCode(),
                        failure.alias(),
                        "LEGACY".equals(failure.type()) ? "旧规则评估失败" : "研究评估失败",
                        truncate(failure.errorMessage() == null ? failure.errorCode() : failure.errorMessage(), 160),
                        failure.occurredAt(),
                        failure.target()))
                .toList();
        return new Queue("failedAssessments", "评估失败/宿主不可用", failures.total(), items,
                "/workbench/failures");
    }

    private static Queue queue(String key, String label, List<Item> items, int limit, String target) {
        return new Queue(key, label, items.size(), items.stream().limit(limit).toList(), target);
    }

    private static String manageScope(String subjectAlias) {
        return "EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=" + subjectAlias
                + " AND p.user_id=? AND p.permission_type='MANAGE')";
    }

    private static void requireDoctor(AppUserPrincipal user) {
        if (!user.roleCodes().contains("DOCTOR") || user.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅医生可查看工作台待办");
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
