package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.notification.NotificationService;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectAccessPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Manages the validation-case workflow and its role hand-offs. */
@Service
public class ValidationWorkflowService {
    private static final int COMMENT_LIMIT = 500;
    private static final int TODO_LIMIT = 100;

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final SubjectAccessPolicy access;
    private final ResearchProjectService projects;
    private final NotificationService notifications;
    private final Clock clock;
    private final ValidationCohortService cohorts;
    private final ObjectMapper json;

    public ValidationWorkflowService(
            JdbcTemplate jdbc, AuditService audit, SubjectAccessPolicy access,
            ResearchProjectService projects, NotificationService notifications, Clock clock,
            ValidationCohortService cohorts, ObjectMapper json) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.access = access;
        this.projects = projects;
        this.notifications = notifications;
        this.clock = clock;
        this.cohorts = cohorts;
        this.json = json;
    }

    public record Transition(String action, String comment, String reportId) {}

    public record Event(long id, String fromStatus, String toStatus, String action,
                        Long actorId, String actorName, String comment, String nextRole, Instant createdAt,
                        String reportId, String cohortVersionId) {}

    public record Workflow(String enrollmentId, String project, String subjectCode, String status, List<Event> history,
                           ReviewReport reviewReport) {}

    public record ReviewReport(String id, String cohortVersionId, Instant createdAt, int includedCases,
                               double meanPrediction, double brierLower, double brierUpper, boolean started) {}

    public record Todo(String enrollmentId, String project, String subjectCode, String alias,
                       String status, String nextAction, Instant updatedAt) {}

    private record CaseRow(String enrollmentId, String project, long subjectId, String subjectCode,
                           long researcherId, String status) {}

    private record Decision(String nextStatus, String role, String nextRole) {}

    private record ReportEvidence(String id, String snapshotSha256, String content, String enrollmentIds, Instant createdAt) {}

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
        boolean reviewAction = "START_REVIEW".equals(action) || "CLOSE".equals(action);
        boolean reportAction = "REPORT".equals(action) || reviewAction;
        String version = (reportAction || "START".equals(action)) ? frozenVersionForCase(row) : null;
        if ((reportAction || "START".equals(action)) && version == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "请先冻结包含该授权病例的当前研究队列");
        }
        ReviewReport report = reportAction ? latestReportForCase(row, version) : null;
        if (reportAction && report == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "当前冻结队列尚无有效验证报告");
        }
        if (reviewAction && !report.id().equals(request.reportId())) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "请刷新并选择当前报告后复核");
        }
        if ("CLOSE".equals(action) && !report.started()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请先进入当前报告的医生复核");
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
                    (enrollment_id,from_status,to_status,action,actor_id,comment,next_role,report_id,created_at,cohort_version_id)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, row.enrollmentId(), row.status(), decision.nextStatus(), action,
                actor.userId(), comment, decision.nextRole(), report == null ? null : report.id(),
                Timestamp.from(now), version);
        audit.recordQuietly(actor.userId(), "VALIDATION_WORKFLOW_" + action,
                "enrollmentId=" + row.enrollmentId() + " " + row.status() + "->" + decision.nextStatus()
                        + (report == null ? "" : " reportId=" + report.id())
                        + (comment == null ? "" : " comment=" + comment));
        notifyNextRole(decision);
        return view(actor, enrollmentId);
    }

    public Workflow view(AppUserPrincipal actor, String enrollmentId) {
        CaseRow row = find(enrollmentId);
        requireViewer(actor, row);
        // The archive code is clinical identifying detail. A researcher only needs it once the
        // grant is actually authorized; until then the workflow must not leak it.
        boolean hideCode = actor.roleCodes().contains("RESEARCHER")
                && !researcherIdentityVisible(row);
        ReviewReport report = null;
        if (actor.roleCodes().contains("DOCTOR") && access.canManage(actor, row.subjectId())
                && ("REPORTED".equals(row.status()) || "DOCTOR_REVIEW".equals(row.status()))
                && projects.eligibility(row.project(), row.subjectId(), row.researcherId()).eligible()) {
            String version = frozenVersionForCase(row);
            if (version != null) report = latestReportForCase(row, version);
        }
        return new Workflow(row.enrollmentId(), row.project(),
                hideCode ? null : row.subjectCode(), row.status(), history(enrollmentId), report);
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
        List<Todo> result = new ArrayList<>();
        for (CaseRow row : visibleTodoRows(actor, role, statuses)) {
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

    private List<CaseRow> visibleTodoRows(AppUserPrincipal actor, String role, String statuses) {
        List<CaseRow> visible = new ArrayList<>();
        String afterId = "";
        // The limit applies to the caller's queue. Scan by ID so unrelated cases cannot consume it.
        while (visible.size() < TODO_LIMIT) {
            List<CaseRow> batch = jdbc.query("""
                    SELECT e.id,e.project_code,e.subject_id,e.researcher_id,s.subject_code,e.workflow_status
                    FROM validation_cohort_enrollment e JOIN subject s ON s.id=e.subject_id
                    WHERE e.workflow_status IN ('%s') AND e.id > ?
                    ORDER BY e.id LIMIT ?
                    """.formatted(statuses), this::mapRow, afterId, TODO_LIMIT);
            for (CaseRow row : batch) {
                boolean permitted = switch (role) {
                    case "RESEARCHER" -> row.researcherId() == actor.userId()
                            && projects.isActiveMember(row.project(), actor.userId());
                    case "DOCTOR" -> access.canManage(actor, row.subjectId());
                    default -> true;
                };
                if (permitted) visible.add(row);
                if (visible.size() == TODO_LIMIT) return visible;
            }
            if (batch.size() < TODO_LIMIT) break;
            afterId = batch.getLast().enrollmentId();
        }
        return visible;
    }

    private List<Event> history(String enrollmentId) {
        return jdbc.query("""
                SELECT e.id,e.from_status,e.to_status,e.action,e.actor_id,u.username,
                       e.comment,e.next_role,e.created_at,e.report_id,e.cohort_version_id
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
                rs.getTimestamp("created_at").toInstant(), rs.getString("report_id"),
                rs.getString("cohort_version_id"));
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
            case "REPORTED:START_REVIEW", "DOCTOR_REVIEW:START_REVIEW" -> new Decision("DOCTOR_REVIEW", "DOCTOR", "DOCTOR");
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

    private String frozenVersionForCase(CaseRow row) {
        String version = cohorts.latestFrozenVersion(row.project(), row.researcherId());
        return version != null && cohorts.frozenEnrollments(version).contains(row.enrollmentId())
                ? version : null;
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

    private ReviewReport latestReportForCase(CaseRow row, String version) {
        List<ReportEvidence> candidates = jdbc.query("""
                SELECT id,snapshot_sha256,report_json,enrollment_ids_json,created_at
                FROM validation_cohort_report
                WHERE project_code=? AND researcher_id=? AND cohort_version_id=?
                  AND enrollment_ids_json LIKE ?
                ORDER BY created_at DESC,id DESC LIMIT 1
                """, (rs, index) -> new ReportEvidence(rs.getString("id"), rs.getString("snapshot_sha256"),
                        rs.getString("report_json"), rs.getString("enrollment_ids_json"), rs.getTimestamp("created_at").toInstant()),
                row.project(), row.researcherId(), version, "%\"" + row.enrollmentId() + "\"%");
        if (candidates.isEmpty()) return null;
        ReportEvidence candidate = candidates.getFirst();
        try {
            ValidationReportService.Report report = json.readValue(candidate.content(), ValidationReportService.Report.class);
            if (report == null || !"COMPLETED".equals(report.status()) || report.includedCases() <= 0
                    || !candidate.id().equals(report.id()) || !row.project().equals(report.project())
                    || !candidate.snapshotSha256().equals(report.snapshotSha256())
                    || report.metrics() == null || !report.metrics().valid(report.includedCases())) return null;
            var storedIds = json.readTree(candidate.enrollmentIds());
            if (storedIds == null || !storedIds.isArray()) return null;
            Set<String> included = new HashSet<>();
            for (var id : storedIds) {
                if (!id.isTextual() || !included.add(id.textValue())) return null;
            }
            if (included.size() != report.includedCases() || !included.contains(row.enrollmentId())
                    || !cohorts.frozenEnrollments(version).containsAll(included)
                    || !cohorts.projectGrants(row.project(), row.researcherId()).containsAll(included)) return null;

            var metrics = report.metrics();
            return new ReviewReport(report.id(), version, candidate.createdAt(), report.includedCases(),
                    metrics.meanPrediction(), metrics.brierBounds().lower(), metrics.brierBounds().upper(),
                    hasStartedReview(row.enrollmentId(), report.id(), version));
        } catch (IOException invalid) {
            return null;
        }
    }

    private boolean hasStartedReview(String enrollmentId, String reportId, String version) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_workflow_event e
                WHERE e.enrollment_id=? AND e.action='START_REVIEW' AND e.report_id=?
                  AND e.cohort_version_id=?
                  AND e.id > COALESCE((SELECT MAX(r.id) FROM validation_workflow_event r
                                       WHERE r.enrollment_id=e.enrollment_id AND r.action IN ('START','RETURN')), 0)
                """, Integer.class, enrollmentId, reportId, version);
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

    private void notifyNextRole(Decision decision) {
        if (decision.nextRole() == null || decision.nextRole().isBlank()) return;
        String target = switch (decision.nextRole()) {
            case "ADMIN" -> "/admin/validation";
            case "RESEARCHER" -> "/researcher";
            case "DOCTOR" -> "/reviews?tab=research";
            default -> null;
        };
        notifications.createForRole(decision.nextRole(), "验证流程有待办",
                "请打开本角色的验证待办查看已授权病例。", target, clock.instant());
    }

    private BusinessException invalid() {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, "当前状态不允许该流转");
    }

    private BusinessException denied() {
        return new BusinessException(ErrorCode.ACCESS_DENIED);
    }
}
