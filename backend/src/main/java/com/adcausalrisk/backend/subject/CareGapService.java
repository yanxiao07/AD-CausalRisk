package com.adcausalrisk.backend.subject;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-subject care gaps used by the 360 drawer. */
@Service
public class CareGapService {
    private static final double HIGH_RESEARCH_RISK_THRESHOLD = 0.20;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final SubjectAccessPolicy access;
    private final Clock clock;

    public CareGapService(
            JdbcTemplate jdbc, ObjectMapper json, SubjectAccessPolicy access, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.access = access;
        this.clock = clock;
    }

    public record NextAction(String type, String label) {}

    public record Gap(
            String code, String label, String severity, String detail, NextAction nextAction) {}

    public record CareGapReport(
            long subjectId, Instant generatedAt, boolean manageable, List<Gap> gaps) {}

    public CareGapReport inspect(long subjectId, AppUserPrincipal user) {
        if (!user.roleCodes().contains("DOCTOR") && !user.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅临床人员可查看病历完整性");
        }
        if (!access.canView(user, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "无权查看该档案");
        }
        boolean manageable = access.canManage(user, subjectId);
        List<Gap> gaps = new ArrayList<>();

        Map<String, Boolean> features = new LinkedHashMap<>();
        jdbc.query(
                "SELECT feature_name,COUNT(feature_value) total FROM subject_feature WHERE subject_id=? AND is_current=TRUE "
                        + "GROUP BY feature_name",
                rs -> {
                    features.put(rs.getString("feature_name"), rs.getLong("total") > 0);
                },
                subjectId);
        if (!features.getOrDefault("APOE_E4_COUNT", false)) {
            gaps.add(new Gap(
                    "MISSING_APOE",
                    "缺少 APOE ε4 等位基因数",
                    "WARN",
                    "病历中没有 APOE 等位基因数，补录后可提高模型输入完整性。",
                    manageable ? new NextAction("ADD_FEATURE_APOE", "补录 APOE") : null));
        }
        boolean missingLeft = !features.getOrDefault("MRI_HIPPOCAMPUS_L", false);
        boolean missingRight = !features.getOrDefault("MRI_HIPPOCAMPUS_R", false);
        if (missingLeft || missingRight) {
            String side = missingLeft && missingRight ? "双侧" : missingLeft ? "左侧" : "右侧";
            gaps.add(new Gap("MISSING_HIPPOCAMPUS_MRI", "缺少海马 MRI 指标", "WARN",
                    "病历中缺少" + side + "海马影像指标。",
                    manageable ? new NextAction(missingLeft ? "ADD_FEATURE_MRI" : "ADD_FEATURE_MRI_R",
                            "补录海马 MRI") : null));
        }

        List<LocalDate> visits = jdbc.queryForList(
                "SELECT visit_date FROM visit WHERE subject_id=? AND is_current=TRUE "
                        + "ORDER BY visit_date DESC,id DESC LIMIT 1",
                LocalDate.class, subjectId);
        LocalDate lastVisit = visits.isEmpty() ? null : visits.getFirst();
        long futureFollowUps = count(
                "SELECT COUNT(*) FROM follow_up_plan WHERE subject_id=? AND status='PLANNED' "
                        + "AND scheduled_at>=?",
                subjectId,
                Timestamp.from(clock.instant()));
        if (lastVisit == null) {
            gaps.add(new Gap(
                    "NO_VISIT",
                    "尚无基线访视",
                    "CRITICAL",
                    "档案没有当前访视记录，无法形成纵向随访。",
                    manageable ? new NextAction("ADD_VISIT", "录入访视") : null));
        } else if (futureFollowUps == 0) {
            long months = ChronoUnit.DAYS.between(lastVisit, LocalDate.now(clock));
            boolean due = months >= 365;
            gaps.add(new Gap(
                    due ? "FOLLOW_UP_DUE" : "MISSING_FOLLOW_UP",
                    due ? "随访已到期但未安排" : "尚无后续随访安排",
                    "WARN",
                    due
                            ? "距上一次访视已超过 12 个月，且没有未来随访计划。"
                            : "已保存访视，但没有未来的随访计划。",
                    manageable ? new NextAction("SCHEDULE_FOLLOW_UP", "安排随访") : null));
        }

        List<String> quality = jdbc.queryForList("""
                SELECT quality_status FROM quality_check WHERE subject_id=?
                ORDER BY checked_at DESC,id DESC LIMIT 1
                """, String.class, subjectId);
        if (!quality.isEmpty() && !"PASS".equals(quality.getFirst())) {
            boolean blocked = "BLOCKED".equals(quality.getFirst());
            gaps.add(new Gap("QUALITY_ISSUES", blocked ? "最新质控存在阻断项" : "最新质控需要关注",
                    blocked ? "CRITICAL" : "WARN", "打开质控查看问题并补充资料。",
                    manageable ? new NextAction("OPEN_QUALITY", "查看质控") : null));
        }
        if (count("""
                SELECT COUNT(*) FROM subject_permission p
                JOIN sys_user u ON u.id=p.user_id AND u.status='ACTIVE'
                JOIN user_role ur ON ur.user_id=u.id JOIN sys_role r ON r.id=ur.role_id
                WHERE p.subject_id=? AND r.role_code='PATIENT'
                """, subjectId) == 0) {
            gaps.add(new Gap("MISSING_PATIENT_ACCOUNT", "尚无可用的患者账号绑定",
                    "WARN", "请在档案的患者账号区域核对申请和发放状态。", null));
        }
        if (count("""
                SELECT COUNT(*) FROM risk_assessment WHERE subject_id=?
                """, subjectId) == 0 && count("""
                SELECT COUNT(*) FROM research_table_task t JOIN research_table_snapshot s ON s.id=t.snapshot_id
                WHERE s.subject_id=? AND t.status='COMPLETED'
                """, subjectId) == 0) {
            gaps.add(new Gap("NO_ASSESSMENT_RESULT", "尚无已完成评估结果",
                    "WARN", "请核对当前访视、质控和评估申请状态。", null));
        }

        long legacyHigh = count(
                "SELECT COUNT(*) FROM risk_assessment WHERE subject_id=? AND review_status='PENDING' "
                        + "AND risk_level='HIGH'",
                subjectId);
        long researchHigh = highRiskResearchCount(subjectId);
        if (legacyHigh + researchHigh > 0) {
            List<String> parts = new ArrayList<>();
            if (legacyHigh > 0) parts.add("旧规则 " + legacyHigh + " 条");
            if (researchHigh > 0) parts.add("研究 " + researchHigh + " 条");
            gaps.add(new Gap(
                    "HIGH_RISK_UNREVIEWED",
                    "存在高危未复核结果",
                    "CRITICAL",
                    String.join("，", parts) + " 尚未完成医生复核。",
                    new NextAction(
                            researchHigh > 0 ? "OPEN_RESEARCH_REVIEW" : "OPEN_LEGACY_REVIEW",
                            "去复核")));
        }
        return new CareGapReport(subjectId, clock.instant(), manageable, gaps);
    }

    private long highRiskResearchCount(long subjectId) {
        List<String> results = jdbc.queryForList(
                "SELECT t.result_json FROM research_table_task t "
                        + "JOIN research_table_snapshot rs ON rs.id=t.snapshot_id "
                        + "WHERE rs.subject_id=? AND t.status='COMPLETED' "
                        + "AND t.review_status='PENDING' AND t.result_json IS NOT NULL",
                String.class,
                subjectId);
        long count = 0;
        for (String result : results) {
            try {
                JsonNode cif = json.readTree(result).path("prediction").path("adCif24m");
                if (cif.isNumber() && cif.asDouble() >= HIGH_RESEARCH_RISK_THRESHOLD) count++;
            } catch (Exception ignored) {
                // A malformed historical result should not hide the other care gaps.
            }
        }
        return count;
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }
}
