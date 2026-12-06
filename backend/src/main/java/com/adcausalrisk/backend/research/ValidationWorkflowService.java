package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.notification.NotificationService;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectAccessPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Manages the validation-case workflow and its role hand-offs. */
@Service
public class ValidationWorkflowService {
    private static final int COMMENT_LIMIT = 500;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final SubjectAccessPolicy access;
    private final ResearchProjectService projects;
    private final NotificationService notifications;
    private final Clock clock;

    public ValidationWorkflowService(
            JdbcTemplate jdbc, AuditService audit, SubjectAccessPolicy access,
            ResearchProjectService projects, NotificationService notifications, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.access = access;
        this.projects = projects;
        this.notifications = notifications;
        this.clock = clock;
    }

    public record Transition(String action, String comment) {}

    public record Event(long id, String fromStatus, String toStatus, String action,
                        Long actorId, String actorName, String comment, String nextRole, Instant createdAt) {}

    public record Workflow(String enrollmentId, String project, String subjectCode, String status, List<Event> history) {}

    public record Todo(String enrollmentId, String project, String subjectCode, String alias,
                       String status, String nextAction, Instant updatedAt) {}

    private record CaseRow(String enrollmentId, String project, long subjectId, String subjectCode,
                           long researcherId, String status) {}

    private record Decision(String nextStatus, String role, String nextRole) {}

    private record ReportEvidence(String id) {}

    @Transactional
    public Workflow transition(AppUserPrincipal actor, String enrollmentId, Transition request) {
        CaseRow row = lock(enrollmentId);
        String action = normalizedAction(request);
        Decision decision = decide(row.status(), action);
        requireActor(actor, row, decision.role());
        if (!"REVOKE".equals(action)) {
            ResearchProjectService.Eligibility eligibility =
                    projects.eligibility(row.project(), row.subjectId(), row.researcherId());
            if (!eligibility.eligible()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "当前验证授权已失效，不能推进：" + eligibility.reason());
            }
        }
        if ("START".equals(action) && latestFrozenCohort(row.project(), row.subjectId()) == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "请先构建并冻结包含该病例的研究队列，再开始验证分析");
        }
        boolean reportAction = "REPORT".equals(action) || "START_REVIEW".equals(action) || "CLOSE".equals(action);
        if (reportAction && latestFrozenCohort(row.project(), row.subjectId()) == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "该病例已不在当前冻结队列中，不能推进报告/复核状态");
        }
        ReportEvidence report = reportAction
                ? latestReportForCase(row.project(), row.enrollmentId())
                : null;
        if (reportAction && report == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "该病例尚无有效验证报告，不能推进报告/复核状态");
        }
        if ("CLOSE".equals(action)
                && !hasDoctorReviewAfterReport(row.project(), row.enrollmentId(), report.id())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "该报告尚未经医生复核，不能关闭验证");
        }
        String comment = trim(request.comment());
        Instant now = clock.instant();
        if ("AUTHORIZED".equals(decision.nextStatus())) {
            ResearchProjectService.Eligibility eligibility =
                    projects.eligibility(row.project(), row.subjectId(), row.researcherId());
            if (!eligibility.eligible()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                        "不能授权该验证病例：" + eligibility.reason());
            }
            jdbc.update("""
                    UPDATE validation_cohort_enrollment
                    SET workflow_status=?, review_status='APPROVED', reviewed_by=?, reviewed_at=?,
                        review_note=COALESCE(?, review_note)
                    WHERE id=?
                    """, decision.nextStatus(), actor.userId(), Timestamp.from(now), comment,
                    row.enrollmentId());
        } else if ("REVOKED".equals(decision.nextStatus())) {
            // Revocation is an authorization decision, not only a UI state. Close the
            // research grant in the same transaction so every report/queue/export query
            // stops seeing the case immediately, while workflow history is retained.
            jdbc.update("""
                    UPDATE validation_cohort_enrollment
                    SET workflow_status=?, review_status='REJECTED', reviewed_by=?, reviewed_at=?
                    WHERE id=?
                    """, decision.nextStatus(), actor.userId(), Timestamp.from(now), row.enrollmentId());
        } else {
            jdbc.update("""
                    UPDATE validation_cohort_enrollment SET workflow_status=? WHERE id=?
                    """, decision.nextStatus(), row.enrollmentId());
        }
        jdbc.update("""
                INSERT INTO validation_workflow_event
                    (enrollment_id,from_status,to_status,action,actor_id,comment,next_role,report_id,created_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, row.enrollmentId(), row.status(), decision.nextStatus(), action,
                actor.userId(), comment, decision.nextRole(), report == null ? null : report.id(),
                Timestamp.from(now));
        audit.recordQuietly(actor.userId(), "VALIDATION_WORKFLOW_" + action,
                "enrollmentId=" + row.enrollmentId() + " " + row.status() + "->" + decision.nextStatus()
                        + (comment == null ? "" : " comment=" + comment));
        notifyNextRole(row, action, decision);
        return view(actor, enrollmentId);
    }

    public Workflow view(AppUserPrincipal actor, String enrollmentId) {
        CaseRow row = find(enrollmentId);
        requireViewer(actor, row);
        // The archive code is clinical identifying detail. A researcher only needs it once the
        // grant is actually authorized; until then the workflow must not leak it.
        boolean hideCode = actor.roleCodes().contains("RESEARCHER")
                && !researcherIdentityVisible(row);
        return new Workflow(row.enrollmentId(), row.project(),
                hideCode ? null : row.subjectCode(), row.status(), history(enrollmentId));
    }

    public List<Todo> todos(AppUserPrincipal actor) {
        String role = currentRole(actor);
        if (role == null) throw new BusinessException(ErrorCode.ACCESS_DENIED);
        String statuses = switch (role) {
            case "ADMIN" -> "DRAFT','PENDING_ADMIN";
            case "RESEARCHER" -> "DRAFT','AUTHORIZED','IN_ANALYSIS','RETURNED";
            case "DOCTOR" -> "REPORTED','DOCTOR_REVIEW";
            default -> throw new BusinessException(ErrorCode.ACCESS_DENIED);
        };
        List<CaseRow> rows = jdbc.query("""
                SELECT e.id,e.project_code,e.subject_id,e.researcher_id,s.subject_code,e.workflow_status
                FROM validation_cohort_enrollment e JOIN subject s ON s.id=e.subject_id
                WHERE e.workflow_status IN ('""" + statuses + "') ORDER BY e.id LIMIT 100",
                this::mapRow);
        List<Todo> result = new ArrayList<>();
        for (CaseRow row : rows) {
            if ("RESEARCHER".equals(role)
                    && (row.researcherId() != actor.userId()
                    || !projects.isActiveMember(row.project(), actor.userId()))) continue;
            if ("DOCTOR".equals(role) && !access.canManage(actor, row.subjectId())) continue;
            String alias = jdbc.queryForObject("SELECT alias FROM subject WHERE id=?", String.class, row.subjectId());
            String next;
            if ("DRAFT".equals(row.status())) {
                next = "ADMIN".equals(role) ? "ACCEPT" : "RESEARCHER".equals(role) ? "SUBMIT" : null;
            } else if ("PENDING_ADMIN".equals(row.status())) {
                next = "ADMIN".equals(role) ? "AUTHORIZE" : null;
            } else if ("AUTHORIZED".equals(row.status())) {
                next = "RESEARCHER".equals(role) ? "START" : null;
            } else if ("IN_ANALYSIS".equals(row.status())) {
                next = "RESEARCHER".equals(role) ? "REPORT" : null;
            } else if ("REPORTED".equals(row.status())) {
                next = "DOCTOR".equals(role) ? "START_REVIEW" : null;
            } else if ("DOCTOR_REVIEW".equals(row.status())) {
                next = "DOCTOR".equals(role) ? "CLOSE" : null;
            } else if ("RETURNED".equals(row.status())) {
                next = "RESEARCHER".equals(role) ? "SUBMIT" : null;
            } else {
                next = null;
            }
            boolean hideBeforeApproval = "RESEARCHER".equals(role) && !researcherIdentityVisible(row);
            result.add(new Todo(row.enrollmentId(), row.project(),
                    hideBeforeApproval ? null : row.subjectCode(),
                    hideBeforeApproval ? null : alias,
                    row.status(), next, clock.instant()));
        }
        return result;
    }

    private List<Event> history(String enrollmentId) {
        return jdbc.query("""
                SELECT e.id,e.from_status,e.to_status,e.action,e.actor_id,u.username,
                       e.comment,e.next_role,e.created_at
                FROM validation_workflow_event e LEFT JOIN sys_user u ON u.id=e.actor_id
                WHERE e.enrollment_id=? ORDER BY e.id
                """, this::mapEvent, enrollmentId);
    }

    private CaseRow lock(String id) {
        List<CaseRow> rows = jdbc.query("""
                SELECT e.id,e.project_code,e.subject_id,e.researcher_id,s.subject_code,e.workflow_status
                FROM validation_cohort_enrollment e JOIN subject s ON s.id=e.subject_id
                WHERE e.id=? FOR UPDATE
                """, this::mapRow, id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND, "验证病例不存在");
        return rows.get(0);
    }

    private CaseRow find(String id) {
        List<CaseRow> rows = jdbc.query("""
                SELECT e.id,e.project_code,e.subject_id,e.researcher_id,s.subject_code,e.workflow_status
                FROM validation_cohort_enrollment e JOIN subject s ON s.id=e.subject_id
                WHERE e.id=?
                """, this::mapRow, id);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND, "验证病例不存在");
        return rows.get(0);
    }

    private CaseRow mapRow(ResultSet rs, int index) throws SQLException {
        return new CaseRow(rs.getString("id"), rs.getString("project_code"), rs.getLong("subject_id"),
                rs.getString("subject_code"), rs.getLong("researcher_id"), rs.getString("workflow_status"));
    }

    private Event mapEvent(ResultSet rs, int index) throws SQLException {
        return new Event(rs.getLong("id"), rs.getString("from_status"), rs.getString("to_status"),
                rs.getString("action"), (Long) rs.getObject("actor_id"), rs.getString("username"),
                rs.getString("comment"), rs.getString("next_role"),
                rs.getTimestamp("created_at").toInstant());
    }

    private void requireActor(AppUserPrincipal actor, CaseRow row, String role) {
        if (actor == null) throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        switch (role) {
            case "ADMIN" -> {
                if (!actor.roleCodes().contains("ADMIN")) throw denied();
            }
            case "RESEARCHER" -> {
                if (!actor.roleCodes().contains("RESEARCHER") || row.researcherId() != actor.userId()
                        || !projects.isActiveMember(row.project(), actor.userId())) throw denied();
            }
            case "DOCTOR" -> {
                if (!actor.roleCodes().contains("DOCTOR") || !access.canManage(actor, row.subjectId())) throw denied();
            }
            default -> throw denied();
        }
    }

    private void requireViewer(AppUserPrincipal actor, CaseRow row) {
        if (actor == null) throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        if (actor.roleCodes().contains("ADMIN")) return;
        if (actor.roleCodes().contains("RESEARCHER") && row.researcherId() == actor.userId()
                && projects.isActiveMember(row.project(), actor.userId())) return;
        if (actor.roleCodes().contains("DOCTOR") && access.canManage(actor, row.subjectId())) return;
        throw denied();
    }

    private Decision decide(String from, String action) {
        if ("REVOKE".equals(action)) {
            if (terminal(from)) throw invalid();
            return new Decision("REVOKED", "ADMIN", null);
        }
        if ("RETURN".equals(action)) {
            if (terminal(from)) throw invalid();
            return new Decision("RETURNED", "ADMIN", "RESEARCHER");
        }
        return switch (from + ":" + action) {
            case "DRAFT:SUBMIT", "RETURNED:SUBMIT" -> new Decision("PENDING_ADMIN", "RESEARCHER", "ADMIN");
            case "DRAFT:ACCEPT" -> new Decision("PENDING_ADMIN", "ADMIN", "ADMIN");
            case "PENDING_ADMIN:AUTHORIZE" -> new Decision("AUTHORIZED", "ADMIN", "RESEARCHER");
            case "AUTHORIZED:START" -> new Decision("IN_ANALYSIS", "RESEARCHER", "RESEARCHER");
            case "IN_ANALYSIS:REPORT" -> new Decision("REPORTED", "RESEARCHER", "DOCTOR");
            case "REPORTED:START_REVIEW" -> new Decision("DOCTOR_REVIEW", "DOCTOR", "DOCTOR");
            case "DOCTOR_REVIEW:CLOSE" -> new Decision("CLOSED", "DOCTOR", null);
            default -> throw invalid();
        };
    }

    private String normalizedAction(Transition request) {
        String action = request == null || request.action() == null ? "" : request.action().trim().toUpperCase();
        if (action.isEmpty()) throw invalid();
        return action;
    }

    private String trim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.length() > COMMENT_LIMIT) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "备注不能超过 500 字");
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String latestFrozenCohort(String project, long subjectId) {
        List<String> ids = jdbc.queryForList("""
                SELECT v.id FROM research_cohort_version v
                JOIN research_cohort_case c ON c.cohort_version_id=v.id
                WHERE v.project_code=? AND v.status='FROZEN' AND c.subject_id=?
                ORDER BY v.version_no DESC, v.id DESC LIMIT 1
                """, String.class, project, subjectId);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private static boolean allowsResearcherCode(String status) {
        return "AUTHORIZED".equals(status) || "IN_ANALYSIS".equals(status)
                || "REPORTED".equals(status) || "DOCTOR_REVIEW".equals(status)
                || "CLOSED".equals(status);
    }

    private boolean researcherIdentityVisible(CaseRow row) {
        return allowsResearcherCode(row.status())
                && projects.eligibility(row.project(), row.subjectId(), row.researcherId()).eligible();
    }

    private ReportEvidence latestReportForCase(String project, String enrollmentId) {
        // A report from an earlier analysis cycle must not satisfy a later START. Require the
        // report to have been written after the most recent START for this enrollment.
        List<Map<String, Object>> reports = jdbc.queryForList("""
                SELECT r.id,r.report_json FROM validation_cohort_report r
                WHERE r.project_code=? AND r.enrollment_ids_json LIKE ?
                  AND r.created_at >= COALESCE(
                      (SELECT MAX(e.created_at) FROM validation_workflow_event e
                       WHERE e.enrollment_id=? AND e.action='START'), r.created_at)
                ORDER BY r.created_at DESC,r.id DESC
                """, project, "%\"" + enrollmentId + "\"%", enrollmentId);
        for (Map<String, Object> row : reports) {
            String raw = (String) row.get("report_json");
            if (raw == null || raw.isBlank()) continue;
            try {
                JsonNode report = JSON.readTree(raw);
                JsonNode metrics = report.path("metrics");
                if (!"COMPLETED".equals(report.path("status").asText())
                        || report.path("includedCases").asInt(0) <= 0
                        || !metrics.isObject() || metrics.isEmpty()
                        || !metrics.path("knownCases").isNumber()
                        || !metrics.path("unknownCases").isNumber()
                        || !metrics.path("brierBounds").isObject()
                        || !metrics.path("meanPrediction").isNumber()
                        || !report.path("snapshotSha256").asText("").matches("[0-9a-f]{64}")) {
                    continue;
                }
                return new ReportEvidence((String) row.get("id"));
            } catch (Exception ignored) {
                // A malformed report is not evidence for a workflow transition.
            }
        }
        return null;
    }

    private boolean hasDoctorReviewAfterReport(String project, String enrollmentId, String reportId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_workflow_event e
                WHERE e.enrollment_id=? AND e.action='START_REVIEW' AND e.report_id=?
                  AND e.created_at >= COALESCE(
                      (SELECT MAX(r.created_at) FROM validation_cohort_report r
                       WHERE r.id=? AND r.project_code=? AND r.enrollment_ids_json LIKE ?), e.created_at)
                """, Integer.class, enrollmentId, reportId, reportId, project,
                "%\"" + enrollmentId + "\"%");
        return count != null && count > 0;
    }

    private boolean terminal(String status) {
        return "CLOSED".equals(status) || "REVOKED".equals(status);
    }

    private String currentRole(AppUserPrincipal actor) {
        if (actor == null) return null;
        if (actor.roleCodes().contains("ADMIN")) return "ADMIN";
        if (actor.roleCodes().contains("DOCTOR")) return "DOCTOR";
        if (actor.roleCodes().contains("RESEARCHER")) return "RESEARCHER";
        return null;
    }

    private void notifyNextRole(CaseRow row, String action, Decision decision) {
        if (decision.nextRole() == null || decision.nextRole().isBlank()) return;
        String target = switch (decision.nextRole()) {
            case "ADMIN" -> "/admin/validation";
            case "RESEARCHER" -> "/researcher";
            case "DOCTOR" -> "/reviews?tab=research";
            default -> null;
        };
        String title = "验证病例待处理：" + row.subjectCode();
        String detail = row.project() + " · " + action + " → " + decision.nextStatus();
        notifications.createForRole(decision.nextRole(), title, detail, target, clock.instant());
    }

    private BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, "当前状态不允许该流转");
    }

    private BusinessException denied() {
        return new BusinessException(ErrorCode.ACCESS_DENIED);
    }
}

