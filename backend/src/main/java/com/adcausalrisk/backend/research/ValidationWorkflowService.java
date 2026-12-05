package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.notification.NotificationService;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectAccessPolicy;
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

/** Manages the validation-case workflow and its role hand-offs. */
@Service
public class ValidationWorkflowService {
    private static final int COMMENT_LIMIT = 500;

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

    @Transactional
    public Workflow transition(AppUserPrincipal actor, String enrollmentId, Transition request) {
        CaseRow row = lock(enrollmentId);
        String action = normalizedAction(request);
        Decision decision = decide(row.status(), action);
        requireActor(actor, row, decision.role());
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
        } else {
            jdbc.update("""
                    UPDATE validation_cohort_enrollment SET workflow_status=? WHERE id=?
                    """, decision.nextStatus(), row.enrollmentId());
        }
        jdbc.update("""
                INSERT INTO validation_workflow_event
                    (enrollment_id,from_status,to_status,action,actor_id,comment,next_role,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, row.enrollmentId(), row.status(), decision.nextStatus(), action,
                actor.userId(), comment, decision.nextRole(),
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
        return new Workflow(row.enrollmentId(), row.project(), row.subjectCode(), row.status(), history(enrollmentId));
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
            if ("RESEARCHER".equals(role) && row.researcherId() != actor.userId()) continue;
            if ("DOCTOR".equals(role) && !access.canManage(actor, row.subjectId())) continue;
            String alias = jdbc.queryForObject("SELECT alias FROM subject WHERE id=?", String.class, row.subjectId());
            String next = "DRAFT".equals(row.status()) ? "ACCEPT"
                    : "DOCTOR_REVIEW".equals(row.status()) ? "CLOSE"
                    : "REPORTED".equals(row.status()) ? "START_REVIEW"
                    : "IN_ANALYSIS".equals(row.status()) ? "REPORT"
                    : "AUTHORIZED".equals(row.status()) ? "START"
                    : "RETURNED".equals(row.status()) ? "SUBMIT" : null;
            result.add(new Todo(row.enrollmentId(), row.project(), row.subjectCode(), alias,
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
                if (!actor.roleCodes().contains("RESEARCHER") || row.researcherId() != actor.userId()) throw denied();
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
        if (actor.roleCodes().contains("RESEARCHER") && row.researcherId() == actor.userId()) return;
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

