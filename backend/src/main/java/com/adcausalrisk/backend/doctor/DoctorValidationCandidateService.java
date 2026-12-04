package com.adcausalrisk.backend.doctor;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.research.ResearchProjectService;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectAccessPolicy;
import com.adcausalrisk.backend.audit.AuditService;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Doctor-initiated validation candidates: a doctor marks a manageable care archive as DRAFT. */
@Service
public class DoctorValidationCandidateService {
    private static final int NOTE_LIMIT = 150;

    private final JdbcTemplate jdbc;
    private final SubjectAccessPolicy access;
    private final ResearchProjectService projects;
    private final AuditService audit;
    private final Clock clock;

    public DoctorValidationCandidateService(
            JdbcTemplate jdbc, SubjectAccessPolicy access, ResearchProjectService projects,
            AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.access = access;
        this.projects = projects;
        this.audit = audit;
        this.clock = clock;
    }

    public record ResearcherOption(long userId, String username, String displayName) {}

    public record ProjectOption(String projectCode, String name, List<ResearcherOption> researchers) {}

    public record CandidateRequest(Long subjectId, String projectCode, Long researcherId, String note) {}

    public record CandidateView(
            String enrollmentId, String projectCode, String projectName, long subjectId,
            String subjectCode, long researcherId, String researcherUsername, String status) {}

    public List<ProjectOption> options(AppUserPrincipal user) {
        requireDoctor(user);
        Map<String, List<ResearcherOption>> researchers = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        jdbc.query("""
                SELECT p.project_code,p.name,u.id,u.username,COALESCE(u.display_name,u.username)
                FROM research_project p
                JOIN research_project_member m ON m.project_code=p.project_code AND m.active=TRUE
                     AND m.member_role='RESEARCHER'
                JOIN sys_user u ON u.id=m.user_id AND u.status='ACTIVE'
                WHERE p.status='ACTIVE' AND p.approval_expires_at IS NOT NULL
                  AND p.approval_expires_at>=?
                ORDER BY p.name,p.project_code,u.username
                """, row -> {
                    String code = row.getString(1);
                    names.putIfAbsent(code, row.getString(2));
                    researchers.computeIfAbsent(code, ignored -> new ArrayList<>())
                            .add(new ResearcherOption(row.getLong(3), row.getString(4), row.getString(5)));
                }, LocalDate.now(clock));
        List<ProjectOption> result = new ArrayList<>();
        for (Map.Entry<String, List<ResearcherOption>> entry : researchers.entrySet()) {
            result.add(new ProjectOption(entry.getKey(), names.get(entry.getKey()), entry.getValue()));
        }
        return result;
    }

    @Transactional
    public CandidateView create(AppUserPrincipal user, CandidateRequest request) {
        requireDoctor(user);
        if (request == null || request.subjectId() == null || request.subjectId() <= 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "缺少患者档案");
        }
        long subjectId = request.subjectId();
        if (!access.canManage(user, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "只能标记自己负责的档案");
        }
        String projectCode = normalize(request.projectCode());
        if (projectCode.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择研究项目");
        }
        if (request.researcherId() == null || request.researcherId() <= 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择研究员");
        }
        ResearchProjectService.Eligibility eligibility = projects.eligibility(
                projectCode, subjectId, request.researcherId());
        if (!eligibility.eligible()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "不能标记该验证病例：" + eligibility.reason());
        }
        Integer duplicate = jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_cohort_enrollment
                WHERE project_code=? AND subject_id=? AND researcher_id=?
                """, Integer.class, projectCode, subjectId, request.researcherId());
        if (duplicate != null && duplicate > 0) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "该患者已在项目中登记为验证病例");
        }
        String note = request.note() == null ? "" : request.note().trim();
        if (note.length() > NOTE_LIMIT) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "标记说明不能超过 150 字");
        }
        if (note.isEmpty()) note = "医生标记，待管理员确认";
        String id = UUID.randomUUID().toString();
        Timestamp now = Timestamp.from(clock.instant());
        try {
            jdbc.update("""
                    INSERT INTO validation_cohort_enrollment
                        (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                         workflow_status,review_status,consent_record_id)
                    VALUES(?,?,?,?,?,?,?,'DRAFT','REVIEW_REQUIRED',?)
                    """, id, projectCode, subjectId, request.researcherId(), note, user.userId(), now,
                    eligibility.consentRecordId());
        } catch (org.springframework.dao.DuplicateKeyException duplicateKey) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "该患者已在项目中登记为验证病例");
        }
        jdbc.update("""
                INSERT INTO validation_workflow_event
                    (enrollment_id,from_status,to_status,action,actor_id,comment,next_role,created_at)
                VALUES(?,NULL,'DRAFT','CREATE',?,?, 'ADMIN',?)
                """, id, user.userId(), note, now);
        audit.recordQuietly(user.userId(), "VALIDATION_CANDIDATE_CREATED",
                "enrollmentId=" + id + ",project=" + projectCode + ",subjectId=" + subjectId);
        return view(id);
    }

    private CandidateView view(String id) {
        return jdbc.query("""
                SELECT e.id,e.project_code,p.name,e.subject_id,s.subject_code,e.researcher_id,u.username,
                       e.workflow_status
                FROM validation_cohort_enrollment e
                JOIN research_project p ON p.project_code=e.project_code
                JOIN subject s ON s.id=e.subject_id
                JOIN sys_user u ON u.id=e.researcher_id
                WHERE e.id=?
                """, (row, index) -> new CandidateView(
                        row.getString(1), row.getString(2), row.getString(3), row.getLong(4),
                        row.getString(5), row.getLong(6), row.getString(7), row.getString(8)), id)
                .stream().findFirst().orElseThrow(() -> new BusinessException(
                        ErrorCode.INTERNAL_ERROR, "验证病例创建后读取失败"));
    }

    private void requireDoctor(AppUserPrincipal user) {
        if (user == null || !user.roleCodes().contains("DOCTOR")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅医生可以标记验证病例");
        }
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
