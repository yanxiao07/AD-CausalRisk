package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Server-side, idempotent batch grants for validation cohorts.
 *
 * <p>A preview is a snapshot of the admin's choice: project, explicit cases, explicit researchers and
 * the authorization reference. The returned hash is the only thing the client can echo back; the
 * server never trusts the client's counts or eligibility claims.
 */
@Service
public class ValidationGrantBatchService {
    private static final int MAX_SUBJECTS = 200;
    private static final int MAX_RESEARCHERS = 50;

    public record PreviewRequest(String projectCode, List<String> subjectCodes,
                                 List<String> researcherUsernames, String authorizationRef) {}

    public record BatchRequest(String projectCode, List<String> subjectCodes,
                               List<String> researcherUsernames, String authorizationRef,
                               String previewHash) {}

    public record PreviewCase(long subjectId, String subjectCode, String alias, boolean identityConfirmed) {}

    public record PreviewResearcher(long userId, String username, String displayName) {}

    public record IdentityGroup(String alias, List<String> subjectCodes) {}

    public record Issue(String subjectCode, String username, String message) {}

    public record Preview(String previewHash, String projectCode, String authorizationRef,
                          List<PreviewCase> cases, List<PreviewResearcher> researchers,
                          List<PreviewResearcher> selectedResearchers,
                          int caseCount, int patientCount, int researcherCount,
                          int newCount, int existingCount, int skippedCount,
                          List<IdentityGroup> unconfirmedIdentityGroups, List<Issue> issues) {}

    public record BatchRow(String subjectCode, String researcher, String state, String message) {}

    public record BatchResult(String batchId, boolean replayed, String projectCode, String authorizationRef,
                              String previewHash, int caseCount, int patientCount, int researcherCount,
                              int createdCount, int existingCount, int skippedCount,
                              List<BatchRow> rows, Instant createdAt) {}

    private record Project(String code, String status, String ethicsRef, LocalDate approvalExpiresAt) {}

    private record CaseRow(long subjectId, String subjectCode, String alias, Long issuedUserId) {}

    private record ResearcherRow(long userId, String username, String displayName) {}

    private record ExistingEnrollment(String id, String reviewStatus) {}

    private record GrantRow(String subjectCode, long subjectId, long researcherId, String researcherUsername,
                            Long consentRecordId, String existingId, String state, String message) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditService audit;
    private final ResearchProjectService projects;

    public ValidationGrantBatchService(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                                       AuditService audit, ResearchProjectService projects) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.projects = projects;
    }

    @Transactional(readOnly = true)
    public Preview preview(AppUserPrincipal actor, PreviewRequest request) {
        requireAdmin(actor);
        return previewInternal(request);
    }

    @Transactional
    public BatchResult submit(AppUserPrincipal actor, String idempotencyKey, BatchRequest request) {
        requireAdmin(actor);
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 120) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 必填且不超过 120 字");
        }
        if (request == null || request.previewHash() == null || request.previewHash().isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "previewHash 必填");
        }
        normalizeAuthorizationRef(request.authorizationRef(), true);
        BatchResult existing = findBatch(actor, idempotencyKey, request.previewHash());
        if (existing != null) {
            return existing;
        }

        Preview preview = previewInternal(new PreviewRequest(request.projectCode(), request.subjectCodes(),
                request.researcherUsernames(), request.authorizationRef()));
        if (!preview.previewHash().equals(request.previewHash())) {
            BatchResult replay = findBatch(actor, idempotencyKey, request.previewHash());
            if (replay != null) {
                return replay;
            }
            throw new BusinessException(ErrorCode.PREVIEW_STALE, "预览已失效，请重新预览后再提交");
        }
        if (preview.skippedCount() > 0) {
            throw new BusinessException(ErrorCode.PREVIEW_STALE, "预览中有不可授权项，请重新预览");
        }
        if (preview.newCount() + preview.existingCount() == 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "没有可登记的授权项");
        }

        lockSubjects(preview.cases());
        List<GrantRow> rows = validateAndBuildRows(preview);

        String batchId = UUID.randomUUID().toString();
        LocalDateTime now = LocalDateTime.now(clock);
        Instant createdAt = clock.instant();
        try {
            jdbc.update("""
                    INSERT INTO validation_grant_batch
                        (id,idempotency_key,preview_hash,project_code,authorization_ref,created_by,created_at,
                         case_count,patient_count,researcher_count,created_count,existing_count,skipped_count,result_json)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, batchId, idempotencyKey, preview.previewHash(), preview.projectCode(),
                    preview.authorizationRef(), actor.userId(), now, preview.caseCount(), preview.patientCount(),
                    preview.researcherCount(), 0, 0, 0, "{}");
        } catch (DuplicateKeyException duplicate) {
            BatchResult replay = findBatch(actor, idempotencyKey, request.previewHash());
            if (replay != null) {
                return replay;
            }
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "相同幂等键的批次正在处理中，请稍后重试");
        }

        for (GrantRow row : rows) {
            if (row.existingId() == null) {
                jdbc.update("""
                        INSERT INTO validation_cohort_enrollment
                            (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                             review_status,reviewed_by,reviewed_at,review_note,consent_record_id)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                        """, UUID.randomUUID().toString(), preview.projectCode(), row.subjectId(), row.researcherId(),
                        preview.authorizationRef(), actor.userId(), now, "APPROVED", actor.userId(), now,
                        "批量授权登记", row.consentRecordId());
            } else {
                jdbc.update("""
                        UPDATE validation_cohort_enrollment
                        SET authorization_ref=?, granted_by=?, granted_at=?, review_status='APPROVED',
                            reviewed_by=?, reviewed_at=?, review_note=?, consent_record_id=?
                        WHERE id=?
                        """, preview.authorizationRef(), actor.userId(), now, actor.userId(), now,
                        "批量授权登记", row.consentRecordId(), row.existingId());
            }
        }

        BatchResult result = new BatchResult(batchId, false, preview.projectCode(), preview.authorizationRef(),
                preview.previewHash(), preview.caseCount(), preview.patientCount(), preview.researcherCount(),
                preview.newCount(), preview.existingCount(), 0,
                rows.stream().map(r -> new BatchRow(r.subjectCode(), r.researcherUsername(), r.state(), r.message())).toList(),
                createdAt);
        jdbc.update("""
                UPDATE validation_grant_batch
                SET created_count=?, existing_count=?, skipped_count=0, result_json=?
                WHERE id=?
                """, result.createdCount(), result.existingCount(), writeJson(result), batchId);
        audit.recordQuietly(actor.userId(), "VALIDATION_GRANT_BATCH_CREATED",
                "batch=" + batchId + " project=" + preview.projectCode() + " created=" + result.createdCount()
                        + " existing=" + result.existingCount());
        return result;
    }

    private Preview previewInternal(PreviewRequest request) {
        if (request == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "预览请求不能为空");
        }
        Project project = requireActiveProject(request.projectCode());
        String authorizationRef = normalizeAuthorizationRef(request.authorizationRef(), false);
        List<String> selectedCodes = normalizeCodes(request.subjectCodes());
        List<CaseRow> allCases = eligibleCases(selectedCodes);
        List<Issue> issues = new ArrayList<>();
        Set<String> foundCodes = allCases.stream().map(CaseRow::subjectCode).collect(java.util.stream.Collectors.toSet());
        for (String code : selectedCodes) {
            if (!foundCodes.contains(code)) {
                issues.add(new Issue(code, null, "该档案不满足 care 档案、最新科研同意或医生 handoff 快照条件"));
            }
        }
        if (allCases.size() > MAX_SUBJECTS) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "单批最多选择 " + MAX_SUBJECTS + " 个档案");
        }

        List<ResearcherRow> allResearchers = projectResearchers(project.code());
        Map<String, ResearcherRow> byUsername = new LinkedHashMap<>();
        allResearchers.forEach(r -> byUsername.put(r.username(), r));
        List<String> requestedUsernames = normalizeUsernames(request.researcherUsernames());
        List<ResearcherRow> selectedResearchers = new ArrayList<>();
        if (!requestedUsernames.isEmpty()) {
            if (requestedUsernames.size() > MAX_RESEARCHERS) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "单批最多选择 " + MAX_RESEARCHERS + " 位研究员");
            }
            for (String username : requestedUsernames) {
                ResearcherRow researcher = byUsername.get(username);
                if (researcher == null) {
                    issues.add(new Issue(null, username, "不是该项目当前有效的研究员成员"));
                } else {
                    selectedResearchers.add(researcher);
                }
            }
        }

        Map<Long, Map<Long, ExistingEnrollment>> existing = existingEnrollments(
                project.code(), allCases, selectedResearchers);
        int newCount = 0;
        int existingCount = 0;
        for (CaseRow c : allCases) {
            for (ResearcherRow r : selectedResearchers) {
                ExistingEnrollment e = existing.getOrDefault(c.subjectId(), Map.of()).get(r.userId());
                if (e == null) {
                    newCount++;
                } else {
                    existingCount++;
                }
            }
        }

        Set<Long> patientIds = new HashSet<>();
        Map<String, List<String>> groupByAlias = new LinkedHashMap<>();
        for (CaseRow c : allCases) {
            if (c.issuedUserId() != null) {
                patientIds.add(c.issuedUserId());
            } else {
                groupByAlias.computeIfAbsent(c.alias() == null ? "未命名档案" : c.alias(), k -> new ArrayList<>())
                        .add(c.subjectCode());
            }
        }
        List<IdentityGroup> unconfirmed = new ArrayList<>();
        groupByAlias.forEach((alias, codes) -> unconfirmed.add(new IdentityGroup(alias, codes)));
        int patientCount = patientIds.size() + unconfirmed.size();

        int skippedCount = issues.size();
        String hash = previewHash(project.code(), authorizationRef, allCases, selectedResearchers,
                patientCount, newCount, existingCount, skippedCount);
        return new Preview(hash, project.code(), authorizationRef,
                allCases.stream().map(c -> new PreviewCase(c.subjectId(), c.subjectCode(), c.alias(),
                        c.issuedUserId() != null)).toList(),
                allResearchers.stream().map(r -> new PreviewResearcher(r.userId(), r.username(), r.displayName())).toList(),
                selectedResearchers.stream().map(r -> new PreviewResearcher(r.userId(), r.username(), r.displayName())).toList(),
                allCases.size(), patientCount, selectedResearchers.size(), newCount, existingCount,
                skippedCount, unconfirmed, issues);
    }

    private List<GrantRow> validateAndBuildRows(Preview preview) {
        List<GrantRow> rows = new ArrayList<>();
        for (PreviewCase c : preview.cases()) {
            for (PreviewResearcher r : preview.selectedResearchers()) {
                ResearchProjectService.Eligibility eligible = projects.eligibility(
                        preview.projectCode(), c.subjectId(), r.userId());
                if (!eligible.eligible()) {
                    throw new BusinessException(ErrorCode.PREVIEW_STALE,
                            "预览已失效：" + c.subjectCode() + "/" + r.username() + " " + eligible.reason());
                }
                ExistingEnrollment existing = existingEnrollment(preview.projectCode(), c.subjectId(), r.userId());
                rows.add(new GrantRow(c.subjectCode(), c.subjectId(), r.userId(), r.username(), eligible.consentRecordId(),
                        existing == null ? null : existing.id(),
                        existing == null ? "CREATED" : "EXISTING",
                        existing == null ? "新增授权" : "已存在授权，更新为已通过"));
                if (rows.size() > MAX_SUBJECTS * MAX_RESEARCHERS) {
                    throw new BusinessException(ErrorCode.VALIDATION_ERROR, "单批授权项过多");
                }
            }
        }
        return rows;
    }

    private BatchResult findBatch(AppUserPrincipal actor, String key, String hash) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id,preview_hash,result_json FROM validation_grant_batch
                WHERE created_by=? AND idempotency_key=?
                """, actor.userId(), key);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        if (!hash.equals(row.get("preview_hash"))) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "相同幂等键已用于不同预览，请重新预览");
        }
        try {
            BatchResult stored = json.readValue(String.valueOf(row.get("result_json")), BatchResult.class);
            if (stored == null || stored.createdAt() == null) {
                throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "相同幂等键的批次正在处理中，请稍后重试");
            }
            return new BatchResult(stored.batchId(), true, stored.projectCode(), stored.authorizationRef(),
                    stored.previewHash(), stored.caseCount(), stored.patientCount(), stored.researcherCount(),
                    stored.createdCount(), stored.existingCount(), stored.skippedCount(), stored.rows(),
                    stored.createdAt());
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "批次结果不可读取，请稍后重试");
        }
    }

    private List<CaseRow> eligibleCases(List<String> selectedCodes) {
        String filter = selectedCodes.isEmpty() ? "" : " AND s.subject_code IN (" + placeholders(selectedCodes.size()) + ")";
        Object[] args = selectedCodes.toArray();
        return jdbc.query("""
                SELECT s.id,s.subject_code,s.alias,
                    (SELECT r.issued_user_id FROM patient_account_request r
                     WHERE r.subject_id=s.id AND r.issued_user_id IS NOT NULL
                     ORDER BY r.id DESC LIMIT 1) AS issued_user_id
                FROM subject s
                WHERE s.data_version LIKE 'care-%'
                  AND EXISTS (SELECT 1 FROM research_table_snapshot sh
                              WHERE sh.subject_id=s.id AND sh.doctor_handoff=TRUE)
                  AND EXISTS (SELECT 1 FROM patient_consent_record c
                              WHERE c.subject_id=s.id AND c.research_use=TRUE
                                AND c.id=(SELECT latest.id FROM patient_consent_record latest
                                          WHERE latest.subject_id=s.id
                                          ORDER BY latest.recorded_at DESC, latest.id DESC LIMIT 1))
                """ + filter + " ORDER BY s.id", (row, i) -> new CaseRow(
                row.getLong("id"), row.getString("subject_code"), row.getString("alias"),
                (Long) row.getObject("issued_user_id")), args);
    }

    private List<ResearcherRow> projectResearchers(String projectCode) {
        return jdbc.query("""
                SELECT m.user_id,u.username,COALESCE(u.display_name,u.username) AS display_name
                FROM research_project_member m
                JOIN sys_user u ON u.id=m.user_id
                WHERE m.project_code=? AND m.active=TRUE AND m.member_role='RESEARCHER' AND u.status='ACTIVE'
                ORDER BY u.username
                """, (row, i) -> new ResearcherRow(row.getLong("user_id"), row.getString("username"),
                row.getString("display_name")), projectCode);
    }

    private Map<Long, Map<Long, ExistingEnrollment>> existingEnrollments(
            String projectCode, List<CaseRow> cases, List<ResearcherRow> researchers) {
        if (cases.isEmpty() || researchers.isEmpty()) {
            return Map.of();
        }
        List<Long> subjectIds = cases.stream().map(CaseRow::subjectId).toList();
        List<Long> researcherIds = researchers.stream().map(ResearcherRow::userId).toList();
        String sql = """
                SELECT id,subject_id,researcher_id,review_status
                FROM validation_cohort_enrollment
                WHERE project_code=? AND subject_id IN (%s) AND researcher_id IN (%s)
                """.formatted(placeholders(subjectIds.size()), placeholders(researcherIds.size()));
        List<Object> args = new ArrayList<>();
        args.add(projectCode);
        args.addAll(subjectIds);
        args.addAll(researcherIds);
        Map<Long, Map<Long, ExistingEnrollment>> result = new HashMap<>();
        jdbc.query(sql, rs -> {
            result.computeIfAbsent(rs.getLong("subject_id"), k -> new HashMap<>())
                    .put(rs.getLong("researcher_id"),
                            new ExistingEnrollment(rs.getString("id"), rs.getString("review_status")));
        }, args.toArray());
        return result;
    }

    private ExistingEnrollment existingEnrollment(String projectCode, long subjectId, long researcherId) {
        List<ExistingEnrollment> rows = jdbc.query("""
                SELECT id,review_status FROM validation_cohort_enrollment
                WHERE project_code=? AND subject_id=? AND researcher_id=?
                """, (rs, i) -> new ExistingEnrollment(rs.getString("id"), rs.getString("review_status")),
                projectCode, subjectId, researcherId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void lockSubjects(List<PreviewCase> cases) {
        if (cases.isEmpty()) {
            return;
        }
        List<Long> ids = cases.stream().map(PreviewCase::subjectId).sorted().toList();
        String sql = "SELECT id FROM subject WHERE id IN (" + placeholders(ids.size()) + ") ORDER BY id FOR UPDATE";
        jdbc.queryForList(sql, Long.class, ids.toArray());
    }

    private Project requireActiveProject(String code) {
        String normalized = normalizeCode(code);
        List<Project> rows = jdbc.query("""
                SELECT project_code,status,ethics_ref,approval_expires_at
                FROM research_project WHERE project_code=?
                """, (rs, i) -> new Project(rs.getString("project_code"), rs.getString("status"),
                rs.getString("ethics_ref"), rs.getObject("approval_expires_at", LocalDate.class)), normalized);
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究项目不存在");
        }
        Project project = rows.get(0);
        if (!"ACTIVE".equals(project.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究项目未处于 ACTIVE 状态");
        }
        if (project.ethicsRef() == null || project.approvalExpiresAt() == null
                || project.approvalExpiresAt().isBefore(LocalDate.now(clock))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究项目批件未登记或已过期");
        }
        return project;
    }

    private String previewHash(String projectCode, String authorizationRef, List<CaseRow> cases,
                               List<ResearcherRow> researchers, int patientCount, int newCount,
                               int existingCount, int skippedCount) {
        String casePart = cases.stream().map(CaseRow::subjectId).sorted().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
        String researcherPart = researchers.stream().map(ResearcherRow::userId).sorted().map(String::valueOf)
                .collect(java.util.stream.Collectors.joining(","));
        String payload = String.join("|", projectCode, authorizationRef, casePart, researcherPart,
                String.valueOf(patientCount), String.valueOf(newCount), String.valueOf(existingCount),
                String.valueOf(skippedCount));
        return sha256(payload);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String writeJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批次结果序列化失败");
        }
    }

    private static void requireAdmin(AppUserPrincipal actor) {
        if (actor == null || !actor.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅管理员可登记验证授权");
        }
    }

    private static String normalizeCode(String code) {
        if (code == null || !code.matches("[A-Z0-9][A-Z0-9_-]{0,49}")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "项目编号格式无效");
        }
        return code;
    }

    private static String normalizeAuthorizationRef(String ref, boolean required) {
        String value = ref == null ? "" : ref.trim();
        if (value.length() > 150) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "授权依据不超过 150 字");
        }
        if (required && value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "授权依据必填");
        }
        return value;
    }

    private static List<String> normalizeCodes(List<String> codes) {
        if (codes == null) {
            return List.of();
        }
        return codes.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty())
                .distinct().toList();
    }

    private static List<String> normalizeUsernames(List<String> usernames) {
        if (usernames == null) {
            return List.of();
        }
        return usernames.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty())
                .distinct().toList();
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }
}
