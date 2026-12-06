package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.patient.PatientConsentService;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Research project master data and the single authorization policy shared by the validation
 * cohort, its reports and exports.
 *
 * <p>The policy is deliberately explicit on every request: the project must be active, its ethics
 * approval must still be in date, the researcher must be an active member, the patient's latest
 * consent row must explicitly allow research use, and the subject must already have a doctor
 * handoff snapshot. An absent consent row means "not reviewed", never "allowed".
 */
@Service
public class ResearchProjectService {
    private static final Set<String> STATUSES = Set.of("ACTIVE", "SUSPENDED", "ARCHIVED", "REVIEW_REQUIRED");
    private static final Set<String> MEMBER_ROLES = Set.of("RESEARCHER", "DOCTOR", "ADMIN");

    public record MemberView(long userId, String username, String displayName, String memberRole,
                             boolean active) {}

    public record ProjectView(String projectCode, String name, String status, String ethicsRef,
                              LocalDate approvalExpiresAt, boolean approvalValid,
                              List<MemberView> members, long approvedGrants, long reviewRequiredGrants) {}

    public record ProjectRequest(String projectCode, String name, String status, String ethicsRef,
                                 LocalDate approvalExpiresAt) {}

    public record MemberRequest(String username, String memberRole, Boolean active) {}

    public record Eligibility(boolean eligible, String reason, Long consentRecordId) {}

    public record Revalidation(int approved, int reviewRequired) {}

    private final JdbcTemplate jdbc;
    private final PatientConsentService consents;
    private final AuditService audit;
    private final Clock clock;

    ResearchProjectService(JdbcTemplate jdbc, PatientConsentService consents, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.consents = consents;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<ProjectView> list(AppUserPrincipal actor) {
        requireAdmin(actor);
        return jdbc.query("""
                SELECT project_code,name,status,ethics_ref,approval_expires_at
                FROM research_project ORDER BY project_code
                """, (row, i) -> view(row)).stream().toList();
    }

    @Transactional
    public ProjectView create(AppUserPrincipal actor, ProjectRequest request) {
        requireAdmin(actor);
        String code = normalizeCode(request.projectCode());
        String name = required(request.name(), 150, "项目名称");
        String status = normalizeStatus(request.status());
        validateApprovalFields(status, request.ethicsRef(), request.approvalExpiresAt());
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM research_project WHERE project_code=?", Integer.class, code);
        if (exists != null && exists > 0) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "项目编号已存在");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        jdbc.update("""
                INSERT INTO research_project
                    (project_code,name,status,ethics_ref,approval_expires_at,created_by,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, code, name, status, blankToNull(request.ethicsRef()), request.approvalExpiresAt(),
                actor.userId(), now, now);
        audit.recordQuietly(actor.userId(), "RESEARCH_PROJECT_CREATED", "project=" + code + " status=" + status);
        return view(code);
    }

    @Transactional
    public ProjectView update(AppUserPrincipal actor, String code, ProjectRequest request) {
        requireAdmin(actor);
        String normalized = normalizeCode(code);
        requireProject(normalized);
        String name = required(request.name(), 150, "项目名称");
        String status = normalizeStatus(request.status());
        validateApprovalFields(status, request.ethicsRef(), request.approvalExpiresAt());
        jdbc.update("""
                UPDATE research_project SET name=?,status=?,ethics_ref=?,approval_expires_at=?,updated_at=?
                WHERE project_code=?
                """, name, status, blankToNull(request.ethicsRef()), request.approvalExpiresAt(),
                LocalDateTime.now(clock), normalized);
        audit.recordQuietly(actor.userId(), "RESEARCH_PROJECT_UPDATED", "project=" + normalized + " status=" + status);
        return view(normalized);
    }

    @Transactional
    public ProjectView setMember(AppUserPrincipal actor, String code, MemberRequest request) {
        requireAdmin(actor);
        String normalized = normalizeCode(code);
        requireProject(normalized);
        String username = required(request.username(), 80, "成员账号");
        String role = request.memberRole() == null || request.memberRole().isBlank()
                ? "RESEARCHER" : request.memberRole().toUpperCase(Locale.ROOT);
        if (!MEMBER_ROLES.contains(role)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "成员角色仅支持 RESEARCHER/DOCTOR/ADMIN");
        }
        List<Long> users = jdbc.queryForList(
                "SELECT id FROM sys_user WHERE username=? AND status='ACTIVE'", Long.class, username);
        if (users.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "未找到可用的成员账号");
        }
        long userId = users.getFirst();
        if ("RESEARCHER".equals(role) && !hasRole(userId, "RESEARCHER")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "该账号没有研究员角色");
        }
        boolean active = request.active() == null || request.active();
        Integer existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM research_project_member WHERE project_code=? AND user_id=?
                """, Integer.class, normalized, userId);
        if (existing != null && existing > 0) {
            jdbc.update("""
                    UPDATE research_project_member SET member_role=?,active=? WHERE project_code=? AND user_id=?
                    """, role, active, normalized, userId);
        } else {
            jdbc.update("""
                    INSERT INTO research_project_member
                        (project_code,user_id,member_role,active,added_by,added_at)
                    VALUES (?,?,?,?,?,?)
                    """, normalized, userId, role, active, actor.userId(), LocalDateTime.now(clock));
        }
        audit.recordQuietly(actor.userId(), "RESEARCH_PROJECT_MEMBER_CHANGED",
                "project=" + normalized + " user=" + username + " role=" + role + " active=" + active);
        return view(normalized);
    }

    @Transactional
    public Revalidation revalidate(AppUserPrincipal actor, String code) {
        requireAdmin(actor);
        String normalized = normalizeCode(code);
        requireProject(normalized);
        // An explicit revocation is a durable decision. Revalidation repairs eligibility for
        // ordinary cases, but it must not silently turn a revoked grant back into an approved one;
        // only an explicit new grant may do that.
        List<EnrollmentRow> rows = jdbc.query("""
                SELECT id,subject_id,researcher_id FROM validation_cohort_enrollment
                WHERE project_code=? AND workflow_status NOT IN ('REVOKED','CLOSED')
                  AND review_status <> 'REJECTED'
                """, (row, i) -> new EnrollmentRow(row.getString(1), row.getLong(2), row.getLong(3)), normalized);
        int approved = 0;
        int reviewRequired = 0;
        for (EnrollmentRow row : rows) {
            Eligibility result = eligibility(normalized, row.subjectId(), row.researcherId());
            if (result.eligible()) {
                int updated = jdbc.update("""
                        UPDATE validation_cohort_enrollment
                        SET review_status='APPROVED',reviewed_by=?,reviewed_at=?,review_note=NULL,consent_record_id=?
                        WHERE id=? AND workflow_status NOT IN ('REVOKED','CLOSED') AND review_status <> 'REJECTED'
                        """, actor.userId(), LocalDateTime.now(clock), result.consentRecordId(), row.id());
                approved += updated;
            } else {
                int updated = jdbc.update("""
                        UPDATE validation_cohort_enrollment
                        SET review_status='REVIEW_REQUIRED',reviewed_by=?,reviewed_at=?,review_note=?
                        WHERE id=? AND workflow_status NOT IN ('REVOKED','CLOSED') AND review_status <> 'REJECTED'
                        """, actor.userId(), LocalDateTime.now(clock), limit(result.reason(), 500), row.id());
                reviewRequired += updated;
            }
        }
        audit.recordQuietly(actor.userId(), "VALIDATION_COHORT_REVALIDATED",
                "project=" + normalized + " approved=" + approved + " reviewRequired=" + reviewRequired);
        return new Revalidation(approved, reviewRequired);
    }

    /** Used by workflow views so a removed project member cannot keep reading case details. */
    @Transactional(readOnly = true)
    public boolean isActiveMember(String projectCode, long userId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM research_project_member
                WHERE project_code=? AND user_id=? AND active=TRUE
                """, Integer.class, normalizeCode(projectCode), userId);
        return count != null && count > 0;
    }

    /**
     * The current eligibility decision. New grants and every read/export call this method so a
     * revoked membership or consent cannot be bypassed by an old enrollment row.
     */
    @Transactional(readOnly = true)
    public Eligibility eligibility(String projectCode, long subjectId, long researcherId) {
        List<ProjectRow> projects = jdbc.query("""
                SELECT project_code,name,status,ethics_ref,approval_expires_at FROM research_project
                WHERE project_code=?
                """, (row, i) -> new ProjectRow(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getObject(5, LocalDate.class)), normalizeCode(projectCode));
        if (projects.isEmpty()) return new Eligibility(false, "项目不存在", null);
        ProjectRow project = projects.getFirst();
        if (!"ACTIVE".equals(project.status())) return new Eligibility(false, "项目不是 ACTIVE", null);
        if (project.ethicsRef() == null || project.ethicsRef().isBlank()) {
            return new Eligibility(false, "项目缺少伦理批件", null);
        }
        if (project.approvalExpiresAt() == null || project.approvalExpiresAt().isBefore(LocalDate.now(clock))) {
            return new Eligibility(false, "项目批件已过期", null);
        }
        List<Long> member = jdbc.queryForList("""
                SELECT user_id FROM research_project_member
                WHERE project_code=? AND user_id=? AND active=TRUE
                """, Long.class, project.projectCode(), researcherId);
        if (member.isEmpty()) return new Eligibility(false, "研究员不是项目有效成员", null);
        Integer snapshots = jdbc.queryForObject("""
                SELECT COUNT(*) FROM research_table_snapshot WHERE subject_id=? AND doctor_handoff=TRUE
                """, Integer.class, subjectId);
        if (snapshots == null || snapshots == 0) {
            return new Eligibility(false, "档案还没有医生 handoff 快照", null);
        }
        PatientConsentService.ConsentDecision consent = consents.decisionOf(subjectId);
        if (!consent.decided() || !consent.researchUse()) {
            return new Eligibility(false, "缺少患者明确科研使用授权（可能未表态或已撤回科研使用授权）", null);
        }
        Long consentRecordId = jdbc.queryForObject("""
                SELECT id FROM patient_consent_record WHERE subject_id=?
                ORDER BY recorded_at DESC,id DESC LIMIT 1
                """, Long.class, subjectId);
        return new Eligibility(true, null, consentRecordId);
    }

    public void requireEligible(String projectCode, long subjectId, long researcherId) {
        Eligibility result = eligibility(projectCode, subjectId, researcherId);
        if (!result.eligible()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "不能登记该验证授权：" + result.reason());
        }
    }

    private ProjectView view(String code) {
        ProjectRow project = jdbc.query("""
                SELECT project_code,name,status,ethics_ref,approval_expires_at FROM research_project
                WHERE project_code=?
                """, (row, i) -> new ProjectRow(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getObject(5, LocalDate.class)), code)
                .stream().findFirst().orElseThrow(() -> new BusinessException(
                        ErrorCode.VALIDATION_ERROR, "项目不存在"));
        List<MemberView> members = jdbc.query("""
                SELECT m.user_id,u.username,COALESCE(u.display_name,u.username),m.member_role,m.active
                FROM research_project_member m JOIN sys_user u ON u.id=m.user_id
                WHERE m.project_code=? ORDER BY u.username
                """, (row, i) -> new MemberView(row.getLong(1), row.getString(2), row.getString(3),
                row.getString(4), row.getBoolean(5)), code);
        long approved = countGrants(code, "APPROVED");
        long review = countGrants(code, "REVIEW_REQUIRED");
        boolean valid = project.approvalExpiresAt() != null
                && !project.approvalExpiresAt().isBefore(LocalDate.now(clock));
        return new ProjectView(project.projectCode(), project.name(), project.status(), project.ethicsRef(),
                project.approvalExpiresAt(), valid, members, approved, review);
    }

    private ProjectView view(ResultSet row) throws SQLException {
        String code = row.getString("project_code");
        return view(code);
    }

    private long countGrants(String code, String status) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_cohort_enrollment WHERE project_code=? AND review_status=?
                """, Long.class, code, status);
        return count == null ? 0 : count;
    }

    private void requireProject(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM research_project WHERE project_code=?", Integer.class, code);
        if (count == null || count == 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "项目不存在");
        }
    }

    private boolean hasRole(long userId, String role) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM user_role ur JOIN sys_role r ON r.id=ur.role_id
                WHERE ur.user_id=? AND r.role_code=?
                """, Integer.class, userId, role);
        return count != null && count > 0;
    }

    private static void requireAdmin(AppUserPrincipal actor) {
        if (!actor.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅管理员可管理科研项目");
        }
    }

    private static String normalizeCode(String code) {
        String value = required(code, 50, "项目编号").toUpperCase(Locale.ROOT);
        if (!value.matches("[A-Z0-9][A-Z0-9_-]{0,49}")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    "项目编号仅支持字母、数字、短横线和下划线");
        }
        return value;
    }

    private static String normalizeStatus(String status) {
        String value = status == null || status.isBlank() ? "REVIEW_REQUIRED" : status.toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(value)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "项目状态无效");
        }
        return value;
    }

    private void validateApprovalFields(String status, String ethicsRef, LocalDate expires) {
        if ("ACTIVE".equals(status)) {
            if (ethicsRef == null || ethicsRef.isBlank()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "ACTIVE 项目必须有伦理批件编号");
            }
            if (expires == null || expires.isBefore(LocalDate.now(clock))) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "ACTIVE 项目必须有有效的批件到期日");
            }
        }
    }

    private static String required(String value, int max, String label) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, label + "不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, label + "长度不能超过 " + max);
        }
        return trimmed;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String limit(String value, int max) {
        return value == null ? null : value.length() <= max ? value : value.substring(0, max);
    }

    private record ProjectRow(String projectCode, String name, String status, String ethicsRef,
                              LocalDate approvalExpiresAt) {}

    private record EnrollmentRow(String id, long subjectId, long researcherId) {}
}
