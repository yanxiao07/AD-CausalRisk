package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Researcher-facing cohort builder and outcome completeness view.
 *
 * <p>The cohort is deliberately built from the current validation cases, not from subject rows.
 * Frozen versions keep only the de-identified case code and subject id for auditing; every read
 * re-intersects the frozen set with the current authorization scope, so withdrawing consent,
 * removing a project member or revoking an enrollment takes effect immediately.</p>
 */
@Service
public class ResearchCohortService {
    private static final int MAX_CASES = 5000;
    private static final Set<String> STATUSES = Set.of("RUNNING", "COMPLETED", "BLOCKED", "FAILED",
            "OUTCOME_UNKNOWN", "PENDING");
    private static final Set<String> OUTCOMES = Set.of("AD", "OTHER_DEMENTIA", "NO_EVENT", "UNKNOWN");

    public record Criteria(BigDecimal minAdRisk, BigDecimal maxAdRisk,
                           List<String> includeStatuses, List<String> excludeStatuses,
                           List<String> includeOutcomes, List<String> excludeOutcomes,
                           boolean followUpDueOnly) {}

    public record DraftRequest(String name, Criteria criteria) {}
    public record ProjectSummary(String projectCode, String name, String status,
                                 LocalDate approvalExpiresAt, long approvedEnrollments) {}
    public record CasePreview(String caseCode, String predictionStatus, String outcome24m,
                              LocalDate indexDate, boolean followUpDue) {}
    public record Preview(String projectCode, String projectName, int caseCount, int knownOutcomeCount,
                          int unknownCount, int followUpDueCount, Criteria criteria,
                          List<CasePreview> cases) {}
    public record VersionView(String id, String projectCode, int versionNo, String name, String status,
                              Criteria criteria, int previewCaseCount, Integer frozenCaseCount,
                              long createdBy, Instant createdAt, Instant frozenAt) {}
    public record CompletenessCase(String caseCode, String state, boolean followUpDue,
                                   String lossReason) {}
    public record Completeness(String projectCode, String cohortId, int cohortVersion,
                               int eligible, int knownOutcome, int unknown, int followUpDue,
                               Map<String, Integer> lostByReason,
                               List<CompletenessCase> cases) {}

    private record Project(String code, String name, String status, LocalDate approvalExpiresAt) {}
    private record FrozenCase(long subjectId, String caseCode) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditService audit;
    private final ValidationCohortService validation;

    public ResearchCohortService(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                                 AuditService audit, ValidationCohortService validation) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.validation = validation;
    }

    @Transactional(readOnly = true)
    public List<ProjectSummary> projects(AppUserPrincipal actor) {
        requireResearcher(actor);
        return jdbc.query("""
                SELECT p.project_code,p.name,p.status,p.approval_expires_at,
                       (SELECT COUNT(*) FROM validation_cohort_enrollment e
                        WHERE e.project_code=p.project_code AND e.researcher_id=?
                          AND e.review_status='APPROVED') AS approved
                FROM research_project p
                JOIN research_project_member m ON m.project_code=p.project_code
                WHERE m.user_id=? AND m.active=TRUE
                ORDER BY p.name,p.project_code
                """, (row, i) -> new ProjectSummary(row.getString("project_code"), row.getString("name"),
                        row.getString("status"), row.getObject("approval_expires_at", LocalDate.class),
                        row.getLong("approved")), actor.userId(), actor.userId());
    }

    @Transactional(readOnly = true)
    public List<VersionView> versions(AppUserPrincipal actor, String projectCode) {
        Project project = requireResearcherProject(actor, projectCode);
        return jdbc.query("""
                SELECT id,project_code,version_no,name,status,criteria_json,preview_case_count,
                       frozen_case_count,created_by,created_at,frozen_at
                FROM research_cohort_version WHERE project_code=?
                ORDER BY version_no DESC
                """, (row, i) -> versionView(row), project.code());
    }

    @Transactional(readOnly = true)
    public Preview preview(AppUserPrincipal actor, String projectCode, DraftRequest request) {
        Project project = requireActiveProject(actor, projectCode);
        Criteria criteria = normalize(request.criteria());
        List<ValidationCohortService.Case> cases = matching(actor, project.code(), criteria);
        return new Preview(project.code(), project.name(), cases.size(), (int) cases.stream()
                .filter(c -> !isUnknown(c.outcome24m())).count(),
                (int) cases.stream().filter(c -> isUnknown(c.outcome24m())).count(),
                (int) cases.stream().filter(this::isFollowUpDue).count(), criteria,
                cases.stream().map(c -> new CasePreview(c.caseCode(), c.predictionStatus(),
                        c.outcome24m(), c.indexDate(), isFollowUpDue(c))).toList());
    }

    @Transactional
    public VersionView createDraft(AppUserPrincipal actor, String projectCode, DraftRequest request) {
        Project project = requireActiveProject(actor, projectCode);
        lockProject(project.code());
        String name = required(request.name(), 100);
        Criteria criteria = normalize(request.criteria());
        int count = matching(actor, project.code(), criteria).size();
        int next = nextVersion(project.code());
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO research_cohort_version
                    (id,project_code,version_no,name,status,criteria_json,preview_case_count,
                     created_by,created_at)
                VALUES (?,?,?,?, 'DRAFT', ?,?,?,?)
                """, id, project.code(), next, name, write(criteria), count, actor.userId(),
                java.sql.Timestamp.from(clock.instant()));
        audit.recordQuietly(actor.userId(), "RESEARCH_COHORT_DRAFT_CREATED",
                "cohortId=" + id + " project=" + project.code() + " version=" + next);
        return findVersion(project.code(), id);
    }

    @Transactional
    public VersionView updateDraft(AppUserPrincipal actor, String projectCode, String cohortId,
                                   DraftRequest request) {
        Project project = requireActiveProject(actor, projectCode);
        String name = required(request.name(), 100);
        Criteria criteria = normalize(request.criteria());
        int count = matching(actor, project.code(), criteria).size();
        int updated = jdbc.update("""
                UPDATE research_cohort_version SET name=?,criteria_json=?,preview_case_count=?
                WHERE id=? AND project_code=? AND status='DRAFT'
                """, name, write(criteria), count, cohortId, project.code());
        if (updated == 0) throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT,
                "只有草稿版本可以修改，冻结后的集合不可变");
        audit.recordQuietly(actor.userId(), "RESEARCH_COHORT_DRAFT_UPDATED",
                "cohortId=" + cohortId + " project=" + project.code());
        return findVersion(project.code(), cohortId);
    }

    @Transactional
    public VersionView freeze(AppUserPrincipal actor, String projectCode, String cohortId) {
        Project project = requireActiveProject(actor, projectCode);
        lockProject(project.code());
        Map<String, Object> version = jdbc.query("""
                SELECT id,version_no,name,status,criteria_json,preview_case_count
                FROM research_cohort_version WHERE id=? AND project_code=? FOR UPDATE
                """, rs -> rs.next() ? Map.of("id", rs.getString("id"), "status", rs.getString("status"),
                "version", rs.getInt("version_no"), "criteria", rs.getString("criteria_json")) : null,
                cohortId, project.code());
        if (version == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "项目队列版本不存在");
        if (!"DRAFT".equals(version.get("status"))) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "冻结版本不可再次冻结或修改");
        }
        Criteria criteria = read((String) version.get("criteria"));
        List<ValidationCohortService.Case> cases = matching(actor, project.code(), criteria);
        for (ValidationCohortService.Case c : cases) {
            jdbc.update("""
                    INSERT INTO research_cohort_case
                        (cohort_version_id,subject_id,enrollment_id,case_code)
                    VALUES (?,?,?,?)
                    """, cohortId, subjectId(c.caseCode()), c.caseCode(), c.caseCode());
        }
        Instant now = clock.instant();
        jdbc.update("""
                UPDATE research_cohort_version SET status='FROZEN',frozen_case_count=?,
                    frozen_by=?,frozen_at=? WHERE id=? AND status='DRAFT'
                """, cases.size(), actor.userId(), java.sql.Timestamp.from(now), cohortId);
        audit.recordQuietly(actor.userId(), "RESEARCH_COHORT_FROZEN",
                "cohortId=" + cohortId + " project=" + project.code() + " cases=" + cases.size());
        return findVersion(project.code(), cohortId);
    }

    @Transactional(readOnly = true)
    public Completeness completeness(AppUserPrincipal actor, String projectCode, String cohortId) {
        Project project = requireActiveProject(actor, projectCode);
        Map<String, Object> version = cohortId == null || cohortId.isBlank()
                ? jdbc.query("""
                    SELECT id,version_no FROM research_cohort_version
                    WHERE project_code=? AND status='FROZEN' ORDER BY version_no DESC LIMIT 1
                    """, rs -> rs.next() ? Map.of("id", rs.getString("id"),
                    "version", rs.getInt("version_no")) : null, project.code())
                : jdbc.query("""
                    SELECT id,version_no FROM research_cohort_version
                    WHERE project_code=? AND id=? AND status='FROZEN'
                    """, rs -> rs.next() ? Map.of("id", rs.getString("id"),
                    "version", rs.getInt("version_no")) : null, project.code(), cohortId);
        if (version == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                "没有可用的冻结队列版本，请先冻结一个队列");
        String id = (String) version.get("id");
        Map<String, ValidationCohortService.Case> current = new LinkedHashMap<>();
        for (ValidationCohortService.Case c : validation.projectSubjects(actor, project.code(), MAX_CASES)) {
            current.put(c.caseCode(), c);
        }
        List<FrozenCase> frozen = jdbc.query("""
                SELECT subject_id,case_code FROM research_cohort_case WHERE cohort_version_id=?
                ORDER BY case_code
                """, (row, i) -> new FrozenCase(row.getLong("subject_id"), row.getString("case_code")), id);
        List<CompletenessCase> rows = new ArrayList<>();
        Map<String, Integer> reasons = new TreeMap<>();
        int known = 0;
        int unknown = 0;
        int due = 0;
        for (FrozenCase f : frozen) {
            ValidationCohortService.Case c = current.get(f.caseCode());
            if (c == null) continue; // current authorization/consent no longer allows this case
            boolean isUnknown = isUnknown(c.outcome24m());
            boolean isDue = isFollowUpDue(c);
            String reason = isUnknown ? jdbc.query("""
                    SELECT loss_reason FROM validation_follow_up WHERE subject_id=?
                    """, rs -> rs.next() ? rs.getString(1) : null, f.subjectId()) : null;
            if (isUnknown) {
                unknown++;
                if (reason != null && !reason.isBlank()) reasons.merge(reason, 1, Integer::sum);
            } else {
                known++;
            }
            if (isDue) due++;
            rows.add(new CompletenessCase(f.caseCode(), isUnknown ? "UNKNOWN" : "KNOWN", isDue, reason));
        }
        return new Completeness(project.code(), id, (Integer) version.get("version"),
                rows.size(), known, unknown, due, reasons, rows);
    }

    private List<ValidationCohortService.Case> matching(AppUserPrincipal actor, String project,
                                                         Criteria criteria) {
        return validation.projectSubjects(actor, project, MAX_CASES).stream()
                .filter(c -> matches(c, criteria))
                .sorted(Comparator.comparing(ValidationCohortService.Case::caseCode))
                .toList();
    }

    private boolean matches(ValidationCohortService.Case c, Criteria criteria) {
        if (criteria.minAdRisk() != null || criteria.maxAdRisk() != null) {
            if (c.adRisk() == null) return false;
            if (criteria.minAdRisk() != null && c.adRisk().compareTo(criteria.minAdRisk()) < 0) return false;
            if (criteria.maxAdRisk() != null && c.adRisk().compareTo(criteria.maxAdRisk()) > 0) return false;
        }
        if (!criteria.includeStatuses().isEmpty() && !criteria.includeStatuses().contains(c.predictionStatus())) {
            return false;
        }
        if (criteria.excludeStatuses().contains(c.predictionStatus())) return false;
        if (!criteria.includeOutcomes().isEmpty()
                && !criteria.includeOutcomes().contains(outcome(c.outcome24m()))) return false;
        if (criteria.excludeOutcomes().contains(outcome(c.outcome24m()))) return false;
        return !criteria.followUpDueOnly() || isFollowUpDue(c);
    }

    private Criteria normalize(Criteria input) {
        if (input == null) input = new Criteria(null, null, List.of(), List.of(), List.of(), List.of(), false);
        BigDecimal min = input.minAdRisk();
        BigDecimal max = input.maxAdRisk();
        if (min != null && (min.compareTo(BigDecimal.ZERO) < 0 || min.compareTo(BigDecimal.ONE) > 0)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "AD 风险下限须在 0–1 之间");
        }
        if (max != null && (max.compareTo(BigDecimal.ZERO) < 0 || max.compareTo(BigDecimal.ONE) > 0)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "AD 风险上限须在 0–1 之间");
        }
        if (min != null && max != null && min.compareTo(max) > 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "AD 风险下限不能大于上限");
        }
        List<String> includeStatuses = upper(input.includeStatuses(), STATUSES, "预测状态");
        List<String> excludeStatuses = upper(input.excludeStatuses(), STATUSES, "排除预测状态");
        List<String> includeOutcomes = upper(input.includeOutcomes(), OUTCOMES, "结局");
        List<String> excludeOutcomes = upper(input.excludeOutcomes(), OUTCOMES, "排除结局");
        return new Criteria(min, max, includeStatuses, excludeStatuses,
                includeOutcomes, excludeOutcomes, input.followUpDueOnly());
    }

    private List<String> upper(List<String> values, Set<String> allowed, String label) {
        if (values == null) return List.of();
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String raw : values) {
            if (raw == null || raw.isBlank()) continue;
            String value = raw.trim().toUpperCase(java.util.Locale.ROOT);
            if (!allowed.contains(value)) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, label + "取值无效：" + raw);
            }
            result.add(value);
        }
        return List.copyOf(result);
    }

    private String outcome(String value) {
        return value == null || value.isBlank() ? "UNKNOWN" : value;
    }

    private boolean isUnknown(String value) {
        return value == null || value.isBlank() || "UNKNOWN".equals(value);
    }

    private boolean isFollowUpDue(ValidationCohortService.Case c) {
        return isUnknown(c.outcome24m()) && c.horizonDate() != null
                && !c.horizonDate().isAfter(LocalDate.now(clock));
    }

    private Project requireResearcherProject(AppUserPrincipal actor, String projectCode) {
        requireResearcher(actor);
        Project project = jdbc.query("""
                SELECT p.project_code,p.name,p.status,p.approval_expires_at
                FROM research_project p JOIN research_project_member m ON m.project_code=p.project_code
                WHERE p.project_code=? AND m.user_id=? AND m.active=TRUE
                """, rs -> rs.next() ? new Project(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getObject(4, LocalDate.class)) : null, projectCode, actor.userId());
        if (project == null) throw new BusinessException(ErrorCode.ACCESS_DENIED, "不是该研究项目的有效成员");
        return project;
    }

    private Project requireActiveProject(AppUserPrincipal actor, String projectCode) {
        Project project = requireResearcherProject(actor, projectCode);
        if (!"ACTIVE".equals(project.status()) || project.approvalExpiresAt() == null
                || project.approvalExpiresAt().isBefore(LocalDate.now(clock))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究项目未处于 ACTIVE 或批件已过期");
        }
        return project;
    }

    private void requireResearcher(AppUserPrincipal actor) {
        if (actor == null || !actor.roleCodes().contains("RESEARCHER")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅研究员可维护研究队列");
        }
    }

    private void lockProject(String code) {
        jdbc.query("SELECT project_code FROM research_project WHERE project_code=? FOR UPDATE",
                rs -> null, code);
    }

    private int nextVersion(String project) {
        Integer max = jdbc.queryForObject("""
                SELECT COALESCE(MAX(version_no),0) FROM research_cohort_version WHERE project_code=?
                """, Integer.class, project);
        return (max == null ? 0 : max) + 1;
    }

    private VersionView findVersion(String project, String id) {
        return jdbc.query("""
                SELECT id,project_code,version_no,name,status,criteria_json,preview_case_count,
                       frozen_case_count,created_by,created_at,frozen_at
                FROM research_cohort_version WHERE project_code=? AND id=?
                """, (row, i) -> versionView(row), project, id).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, "项目队列版本不存在"));
    }

    private VersionView versionView(java.sql.ResultSet row) throws java.sql.SQLException {
        java.sql.Timestamp frozen = row.getTimestamp("frozen_at");
        return new VersionView(row.getString("id"), row.getString("project_code"), row.getInt("version_no"),
                row.getString("name"), row.getString("status"), read(row.getString("criteria_json")),
                row.getInt("preview_case_count"),
                (Integer) row.getObject("frozen_case_count"), row.getLong("created_by"),
                row.getTimestamp("created_at").toInstant(), frozen == null ? null : frozen.toInstant());
    }

    private long subjectId(String caseCode) {
        Long value = jdbc.query("SELECT subject_id FROM validation_cohort_enrollment WHERE id=?",
                rs -> rs.next() ? rs.getLong(1) : null, caseCode);
        if (value == null) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "验证病例已不存在");
        return value;
    }

    private String write(Criteria criteria) {
        try {
            return json.writeValueAsString(criteria);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法保存队列条件", e);
        }
    }

    private Criteria read(String value) {
        try {
            return json.readValue(value, Criteria.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取队列条件", e);
        }
    }

    private String required(String value, int max) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "队列名称不能为空");
        }
        String result = value.trim();
        if (result.length() > max) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "队列名称过长");
        return result;
    }
}
