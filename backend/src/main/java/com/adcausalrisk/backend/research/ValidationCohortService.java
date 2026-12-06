package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.*;
import com.adcausalrisk.backend.patient.PatientConsentService;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.util.*;

@Service
class ValidationCohortService {
    private static final int PAGE_SIZE = 20;
    private static final List<String> INPUTS = List.of("age_years", "education_years", "mmse", "cdr_sb",
            "cdr_global", "adas__total13", "faq__faqtotal");
    private static final Set<String> OUTCOMES = Set.of("AD", "OTHER_DEMENTIA", "NO_EVENT", "UNKNOWN");
    private static final Set<String> LOSS_REASONS = Set.of("LOST_TO_FOLLOW_UP", "WITHDREW",
            "REFUSED", "TRANSFERRED", "DECEASED", "OTHER");

    /**
     * The single read-side authorization predicate. Every report/export/read path uses it:
     * an enrollment must be re-approved, the project must still be active with an in-date ethics
     * approval, the researcher must still be an active member, and the patient's latest consent
     * row must explicitly allow research use. "No consent row" is not permission.
     */
    private static final String AUTHORIZATION_ALLOWS = """
            AND e.review_status='APPROVED'
            AND EXISTS (
                SELECT 1 FROM research_project project
                WHERE project.project_code=e.project_code
                  AND project.status='ACTIVE'
                  AND project.ethics_ref IS NOT NULL
                  AND project.approval_expires_at IS NOT NULL
                  AND project.approval_expires_at >= CURRENT_DATE
            )
            AND EXISTS (
                SELECT 1 FROM research_project_member member
                WHERE member.project_code=e.project_code
                  AND member.user_id=e.researcher_id
                  AND member.active=TRUE
            )
            AND EXISTS (
                SELECT 1 FROM patient_consent_record consent
                WHERE consent.subject_id=s.id AND consent.research_use=TRUE
                  AND consent.id=(SELECT latest.id FROM patient_consent_record latest
                                  WHERE latest.subject_id=s.id
                                  ORDER BY latest.recorded_at DESC, latest.id DESC LIMIT 1)
            )
            """;
    private static final String COHORT = """
            FROM validation_cohort_enrollment e JOIN subject s ON e.subject_id=s.id
            WHERE e.researcher_id=? AND s.data_version LIKE 'care-%'
            """ + AUTHORIZATION_ALLOWS;
    private static final String CASE_SOURCE = """
            FROM validation_cohort_enrollment e
            JOIN subject s ON s.id=e.subject_id
            JOIN validation_case_prediction p ON p.subject_id=s.id
            JOIN (
                SELECT ranked.id
                FROM (
                    SELECT p2.id,
                           ROW_NUMBER() OVER (
                               PARTITION BY p2.subject_id,p2.artifact_sha256
                               ORDER BY p2.created_at DESC,p2.id DESC) AS rn
                    FROM validation_case_prediction p2
                    WHERE p2.risk IS NOT NULL
                ) ranked
                WHERE ranked.rn=1
            ) latest ON latest.id=p.id
            JOIN research_table_snapshot ss ON ss.id=p.snapshot_id
            LEFT JOIN validation_follow_up f ON f.subject_id=s.id
            WHERE e.researcher_id=? AND s.data_version LIKE 'care-%'
            """ + AUTHORIZATION_ALLOWS;
    /**
     * One row per authorized subject, using the newest prediction across artifacts.
     * The cohort table is subject-level; artifact-specific rows are still available
     * through {@link #projectCases} for report generation and model comparison.
     */
    private static final String SUBJECT_CASE_SOURCE = """
            FROM validation_cohort_enrollment e
            JOIN subject s ON s.id=e.subject_id
            JOIN validation_case_prediction p ON p.subject_id=s.id
            JOIN (
                SELECT ranked.id
                FROM (
                    SELECT p2.id,
                           ROW_NUMBER() OVER (
                               PARTITION BY p2.subject_id
                               ORDER BY p2.created_at DESC,p2.id DESC) AS rn
                    FROM validation_case_prediction p2
                    WHERE p2.risk IS NOT NULL
                ) ranked
                WHERE ranked.rn=1
            ) latest ON latest.id=p.id
            JOIN research_table_snapshot ss ON ss.id=p.snapshot_id
            LEFT JOIN validation_follow_up f ON f.subject_id=s.id
            WHERE e.researcher_id=? AND s.data_version LIKE 'care-%'
            """ + AUTHORIZATION_ALLOWS;
    private static final String CASES = """
            SELECT e.id,e.project_code,'COMPLETED' AS status,NULL AS result_json,
                ss.request_json,ss.model_json,p.input_sha256,f.outcome,f.observed_date,
                p.risk,p.clinical_use,s.sex,s.data_version
            """ + CASE_SOURCE;
    private static final String SUBJECT_CASES = """
            SELECT e.id,e.project_code,'COMPLETED' AS status,NULL AS result_json,
                ss.request_json,ss.model_json,p.input_sha256,f.outcome,f.observed_date,
                p.risk,p.clinical_use,s.sex,s.data_version
            """ + SUBJECT_CASE_SOURCE;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final AuditService audit;
    private final PatientConsentService consents;
    private final ResearchProjectService projects;

    /**
     * 复核用的独立读事务。见 {@link #latestResearchUse(Long)}：报告事务可能早已建立
     * REPEATABLE READ 快照，必须换一个事务才读得到撤回后的最新表态。
     */
    private final TransactionTemplate freshRead;

    ValidationCohortService(JdbcTemplate jdbc, ObjectMapper json, Clock clock, AuditService audit,
                            PatientConsentService consents, ResearchProjectService projects,
                            PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.consents = consents;
        this.projects = projects;
        this.freshRead = new TransactionTemplate(transactions);
        this.freshRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.freshRead.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    record Grant(String project, String subjectCode, String researcher, String authorizationRef) {}
    record FollowUp(String outcome, LocalDate observedDate, String sourceRef,
                    String lossReason, LocalDate lastConfirmedDate) {
        FollowUp(String outcome, LocalDate observedDate, String sourceRef) {
            this(outcome, observedDate, sourceRef, null, null);
        }
    }
    record Case(String caseCode, String project, String predictionStatus, LocalDate indexDate,
                LocalDate horizonDate, BigDecimal adRisk, String model, String artifactSha256,
                Boolean clinicalUse, String inputSha256, Map<String, BigDecimal> inputs,
                LocalDate observedDate, String outcome24m, String sex, @JsonIgnore String dataVersion,
                @JsonIgnore String clinicalInputSha256) {}
    record ScopeOption(String project, String artifactSha256, String model) {}
    private record Target(String project, long subjectId, long researcherId) {}

    @Transactional(readOnly = true)
    public PageResult<Case> cohort(AppUserPrincipal actor, int page) {
        requireRole(actor, "RESEARCHER");
        if (page < 1) throw invalid("页码须为正整数");
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM (" + SUBJECT_CASES + ") counted",
                Long.class, actor.userId());
        var cases = jdbc.query(SUBJECT_CASES + """
                ORDER BY e.project_code,e.granted_at,e.id LIMIT ? OFFSET ?
                """, this::projectCase, actor.userId(), PAGE_SIZE, (long) (page - 1) * PAGE_SIZE);
        return new PageResult<>(cases, page, PAGE_SIZE, total);
    }

    /**
     * Artifact-specific rows for report generation. A subject can legitimately have
     * one row per model artifact here; the cohort UI must not use this method directly.
     */
    List<Case> projectCases(AppUserPrincipal actor, String project, int limit) {
        requireRole(actor, "RESEARCHER");
        return jdbc.query(CASES + " AND e.project_code=? ORDER BY e.id LIMIT ?",
                this::projectCase, actor.userId(), project, limit);
    }

    String latestFrozenVersion(String project, long researcherId) {
        return jdbc.queryForList("""
                SELECT v.id FROM research_cohort_version v
                WHERE v.project_code=? AND v.status='FROZEN'
                  AND (v.created_by=? OR EXISTS (
                    SELECT 1 FROM research_cohort_case c
                    JOIN validation_cohort_enrollment e ON e.id=c.enrollment_id
                    WHERE c.cohort_version_id=v.id AND e.researcher_id=?))
                ORDER BY v.version_no DESC LIMIT 1
                """, String.class, project, researcherId, researcherId).stream().findFirst().orElse(null);
    }

    Set<String> frozenEnrollments(String versionId) {
        return new HashSet<>(jdbc.queryForList("""
                SELECT enrollment_id FROM research_cohort_case
                WHERE cohort_version_id=? AND enrollment_id IS NOT NULL
                """, String.class, versionId));
    }

    List<Case> frozenProjectCases(AppUserPrincipal actor, String project, String versionId, int limit) {
        requireRole(actor, "RESEARCHER");
        return jdbc.query(CASES + """
                 AND e.project_code=? AND EXISTS (
                    SELECT 1 FROM research_cohort_case c
                    WHERE c.cohort_version_id=? AND c.enrollment_id=e.id)
                 ORDER BY e.id LIMIT ?
                """, this::projectCase, actor.userId(), project, versionId, limit);
    }

    /**
     * One row per subject for cohort construction and completeness calculations.
     */
    List<Case> projectSubjects(AppUserPrincipal actor, String project, int limit) {
        requireRole(actor, "RESEARCHER");
        return jdbc.query(SUBJECT_CASES + " AND e.project_code=? ORDER BY e.id LIMIT ?",
                this::projectCase, actor.userId(), project, limit);
    }

    public List<ScopeOption> scopes(AppUserPrincipal actor) {
        requireRole(actor, "RESEARCHER");
        return jdbc.query("SELECT DISTINCT e.project_code,ss.model_json " + CASE_SOURCE
                        + " ORDER BY e.project_code",
                (row, i) -> {
                    JsonNode model = node(row.getString("model_json"));
                    return new ScopeOption(row.getString("project_code"), model.path("artifactSha256").asText(),
                            modelLabel(model));
                }, actor.userId()).stream().filter(option -> option.artifactSha256().matches("[a-f0-9]{64}")
                        && option.model() != null).distinct().toList();
    }

    /**
     * 当前仍然可以出现在报告里的入组记录。与 {@link #COHORT} 同一条授权条件：
     * 患者撤回科研使用后，这些档案即使入组记录还在，也不能再进入新的报告。
     */
    Set<String> projectGrants(AppUserPrincipal actor, String project) {
        requireRole(actor, "RESEARCHER");
        return projectGrants(project, actor.userId());
    }

    Set<String> projectGrants(String project, long researcherId) {
        return new HashSet<>(jdbc.queryForList("SELECT e.id " + COHORT + " AND e.project_code=?",
                String.class, researcherId, project));
    }

    Set<String> lockProjectGrants(AppUserPrincipal actor, String project) {
        requireRole(actor, "RESEARCHER");
        return new HashSet<>(jdbc.queryForList("SELECT e.id " + COHORT
                + " AND e.project_code=? ORDER BY e.id FOR UPDATE",
                String.class, actor.userId(), project));
    }

    /**
     * 保存报告前的最后一道复核：入组记录还在，不代表患者此刻仍然同意科研使用。
     * 请求是几秒前发出的，患者可能在报告算完之前撤回，所以必须在写入前按最新表态再查一次。
     * 任何一例已撤回都整体拒绝，不做「剔除后继续保存」——患者看到的队列已经是 0 例，
     * 再产出一份包含该病例的报告会自相矛盾。
     *
     * <p>光再查一次仍有窗口：撤回可以落在这次查询之后、报告写入之前，接口返回 200，
     * 报告里却带着已撤回患者的数据。所以复核前先锁住涉及档案的 {@code subject} 行
     * （与 {@link PatientConsentService#saveConsent} 加锁的是同一行），并一直持有到
     * 报告写入所在事务提交：撤回要么整体先完成（这里复核即拒绝），要么排到报告落库之后。
     */
    void requireResearchUseStillGranted(List<String> enrollmentIds) {
        if (enrollmentIds.isEmpty()) return;
        String placeholders = String.join(",", Collections.nCopies(enrollmentIds.size(), "?"));
        List<Long> subjectIds = lockSubjectsOf(enrollmentIds, placeholders);
        if (subjectIds.isEmpty()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        List<Long> withdrawn = freshRead.execute(status -> {
            List<Long> hit = new ArrayList<>();
            for (Long subjectId : subjectIds) {
                if (!Boolean.TRUE.equals(latestResearchUse(subjectId))) hit.add(subjectId);
            }
            return hit;
        });
        if (withdrawn != null && !withdrawn.isEmpty()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED,
                    "患者没有明确科研使用授权或已撤回科研使用授权，不能保存包含该档案的验证报告");
        }
    }

    /**
     * 复核用的最新表态，必须在独立事务里读。
     *
     * <p>报告事务从算报告起就持有自己的 REPEATABLE READ 快照：撤回若在快照建立之后提交，
     * 同一个事务里无论普通 SELECT 还是 {@code FOR UPDATE} 读到的都是旧值，复核就会放行过期授权。
     * 换一个事务（REQUIRES_NEW + READ COMMITTED）才读得到最新已提交的表态。
     *
     * <p>读完之后也不会再有撤回插进来：调用方已经持有这些档案的 {@code subject} 行锁，
     * 而撤回路径（{@link PatientConsentService#saveConsent}）写表态前必须先拿同一行锁。
     *
     * <p>判断口径与 {@link #AUTHORIZATION_ALLOWS} 一致：只看最新一行，未表态（查不到行）不放行。
     */
    private Boolean latestResearchUse(Long subjectId) {
        List<Boolean> rows = jdbc.queryForList("""
                SELECT research_use FROM patient_consent_record
                WHERE subject_id=? ORDER BY recorded_at DESC, id DESC LIMIT 1
                """, Boolean.class, subjectId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 先按入组记录取出档案 id，再对档案行加锁。锁语句刻意不写在带 join 的查询里：
     * 只有单表 {@code FOR UPDATE} 才明确锁住 subject 行，也就锁住了这张表的授权表态。
     */
    private List<Long> lockSubjectsOf(List<String> enrollmentIds, String placeholders) {
        List<Long> subjectIds = jdbc.queryForList("""
                SELECT DISTINCT s.id FROM validation_cohort_enrollment e JOIN subject s ON s.id=e.subject_id
                WHERE e.id IN (""" + placeholders + ") ORDER BY s.id",
                Long.class, enrollmentIds.toArray());
        if (subjectIds.isEmpty()) return subjectIds;
        String subjectPlaceholders = String.join(",", Collections.nCopies(subjectIds.size(), "?"));
        jdbc.queryForList("SELECT id FROM subject WHERE id IN (" + subjectPlaceholders + ")"
                + " ORDER BY id FOR UPDATE", Long.class, subjectIds.toArray());
        return subjectIds;
    }

    @Transactional
    public void grant(AppUserPrincipal actor, Grant request) {
        requireRole(actor, "ADMIN");
        var target = target(request, true);
        var eligibility = projects.eligibility(target.project(), target.subjectId(), target.researcherId());
        if (!eligibility.eligible()) {
            throw invalid("不能登记该验证授权：" + eligibility.reason());
        }
        String reference = required(request.authorizationRef(), 150);
        var existing = jdbc.queryForList("""
                SELECT id FROM validation_cohort_enrollment WHERE project_code=? AND subject_id=? AND researcher_id=?
                """, String.class, target.project(), target.subjectId(), target.researcherId());
        if (existing.isEmpty()) {
            jdbc.update("""
                    INSERT INTO validation_cohort_enrollment
                        (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                         review_status,reviewed_by,reviewed_at,consent_record_id)
                    VALUES (?,?,?,?,?,?,?, 'APPROVED', ?, ?, ?)
                    """, UUID.randomUUID().toString(), target.project(), target.subjectId(), target.researcherId(),
                    reference, actor.userId(), now(), actor.userId(), now(), eligibility.consentRecordId());
        } else {
            jdbc.update("""
                    UPDATE validation_cohort_enrollment
                    SET authorization_ref=?,granted_by=?,review_status='APPROVED',workflow_status='AUTHORIZED',reviewed_by=?,
                        reviewed_at=?,review_note=NULL,consent_record_id=?
                    WHERE id=?
                    """, reference, actor.userId(), actor.userId(), now(), eligibility.consentRecordId(),
                    existing.getFirst());
        }
        audit.recordQuietly(actor.userId(), "VALIDATION_COHORT_GRANTED", auditTarget(target));
    }

    @Transactional
    public void revoke(AppUserPrincipal actor, Grant request) {
        requireRole(actor, "ADMIN");
        var target = target(request, false);
        // Keep the enrollment row (and its workflow events) for audit/history. Revocation
        // must close both the workflow state and the research grant so queue/report/export
        // authorization checks stop immediately.
        int changes = jdbc.update("""
                UPDATE validation_cohort_enrollment
                SET workflow_status='REVOKED', review_status='REJECTED',
                    reviewed_by=?, reviewed_at=?, review_note=?, consent_record_id=NULL
                WHERE project_code=? AND subject_id=? AND researcher_id=?
                """, actor.userId(), now(), "管理员撤销验证资料授权",
                target.project(), target.subjectId(), target.researcherId());
        if (changes > 0) audit.recordQuietly(actor.userId(), "VALIDATION_COHORT_REVOKED", auditTarget(target));
    }

    public FollowUp followUp(AppUserPrincipal actor, long subjectId) {
        requireDoctor(actor, subjectId, false);
        requireResearchUseForRead(subjectId);
        return jdbc.query("""
                SELECT outcome,observed_date,source_ref,loss_reason,last_confirmed_date
                FROM validation_follow_up WHERE subject_id=?
                """, (row, ignored) -> new FollowUp(row.getString(1), date(row, 2), row.getString(3),
                        row.getString(4), date(row, 5)), subjectId)
                .stream().findFirst().orElse(null);
    }

    @Transactional
    public FollowUp saveFollowUp(AppUserPrincipal actor, long subjectId, FollowUp request) {
        requireDoctor(actor, subjectId, true);
        if (request.outcome() == null || !OUTCOMES.contains(request.outcome())
                || request.observedDate() == null || request.observedDate().isAfter(LocalDate.now(clock))) {
            throw invalid("请选择有效结局并填写不晚于今天的记录日期");
        }
        String source = required(request.sourceRef(), 150);
        String lossReason = request.lossReason();
        if (lossReason != null && !lossReason.isBlank() && !LOSS_REASONS.contains(lossReason)) {
            throw invalid("失访原因不在允许范围内");
        }
        if (!"UNKNOWN".equals(request.outcome()) && lossReason != null && !lossReason.isBlank()) {
            throw invalid("已知结局不能填写失访原因");
        }
        if (request.lastConfirmedDate() != null && request.lastConfirmedDate().isAfter(LocalDate.now(clock))) {
            throw invalid("最后确认日期不能晚于今天");
        }
        requireResearchUse(subjectId, "录入科研随访记录");
        requireFollowUpContact(subjectId);
        int updated = jdbc.update("""
                UPDATE validation_follow_up SET outcome=?,observed_date=?,source_ref=?,loss_reason=?,
                    last_confirmed_date=?,recorded_by=?,recorded_at=?
                WHERE subject_id=?
                """, request.outcome(), request.observedDate(), source,
                lossReason == null || lossReason.isBlank() ? null : lossReason,
                request.lastConfirmedDate(), actor.userId(), now(), subjectId);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO validation_follow_up (outcome,observed_date,source_ref,loss_reason,
                        last_confirmed_date,recorded_by,recorded_at,subject_id)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, request.outcome(), request.observedDate(), source,
                    lossReason == null || lossReason.isBlank() ? null : lossReason,
                    request.lastConfirmedDate(), actor.userId(), now(), subjectId);
        }
        audit.recordQuietly(actor.userId(), "VALIDATION_FOLLOW_UP_RECORDED", "subjectId=" + subjectId);
        return new FollowUp(request.outcome(), request.observedDate(), source,
                lossReason == null || lossReason.isBlank() ? null : lossReason, request.lastConfirmedDate());
    }

    private Case projectCase(ResultSet row, int ignored) throws SQLException {
        String status = row.getString("status");
        LocalDate observedDate = row.getObject("observed_date", LocalDate.class);
        JsonNode request = node(row.getString("request_json"));
        JsonNode model = node(row.getString("model_json"));
        LocalDate index = request.hasNonNull("indexDate") ? LocalDate.parse(request.path("indexDate").asText()) : null;
        LocalDate horizon = index == null ? null : index.plusMonths(24);
        Map<String, BigDecimal> inputs = new LinkedHashMap<>();
        for (String key : INPUTS) {
            JsonNode value = request.path("features").path(key).path("value");
            if (value.isNumber()) inputs.put(key, value.decimalValue());
        }
        BigDecimal risk = row.getBigDecimal("risk");
        if (risk != null && (risk.signum() < 0 || risk.compareTo(BigDecimal.ONE) > 0)) risk = null;
        Boolean clinicalUse = row.getObject("clinical_use") == null ? null : row.getBoolean("clinical_use");
        String sex = row.getString("sex");
        String dataVersion = row.getString("data_version");
        return new Case(row.getString("id"), row.getString("project_code"), status == null ? "PENDING" : status,
                index, horizon, risk, modelLabel(model), model.path("artifactSha256").asText(null),
                clinicalUse, row.getString("input_sha256"), inputs,
                observedDate, outcome24m(index, horizon, row.getString("outcome"), observedDate),
                sex, dataVersion, clinicalInputSha256(inputs, sex, dataVersion, request));
    }

    private String clinicalInputSha256(Map<String, BigDecimal> inputs, String sex,
                                       String dataVersion, JsonNode request) {
        if (!request.path("dataVersion").isTextual() || !request.path("availabilityPolicy").isTextual()
                || request.path("predictionWindowMonths").asInt() != 24
                || !request.path("features").isObject() || request.path("features").isEmpty()) return null;
        TreeMap<String, Object> canonical = new TreeMap<>();
        canonical.put("sex", sex == null ? "" : sex);
        canonical.put("dataVersion", request.path("dataVersion").asText(dataVersion));
        canonical.put("availabilityPolicy", request.path("availabilityPolicy").asText());
        canonical.put("predictionWindowMonths", request.path("predictionWindowMonths").asInt());
        if (inputs != null) canonical.put("inputs", new TreeMap<>(inputs));
        canonical.put("provenance", provenance(request));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsBytes(canonical)));
        } catch (Exception unavailable) {
            throw new IllegalStateException("Validation input projection failed", unavailable);
        }
    }

    private static Map<String, Object> provenance(JsonNode request) {
        TreeMap<String, Object> provenance = new TreeMap<>();
        JsonNode features = request.path("features");
        if (!features.isObject()) return provenance;
        features.fields().forEachRemaining(entry -> {
            JsonNode feature = entry.getValue();
            TreeMap<String, Object> fields = new TreeMap<>();
            for (String key : List.of("value", "sourceRef", "unit", "measuredDate", "availableDate", "dateBasis")) {
                fields.put(key, feature.get(key));
            }
            provenance.put(entry.getKey(), fields);
        });
        return provenance;
    }

    private static String modelLabel(JsonNode model) {
        String family = model.path("family").asText(null);
        return family == null ? null : family + " / " + model.path("specification").asText("");
    }

    static String outcome24m(LocalDate index, LocalDate horizon, String outcome, LocalDate date) {
        if (index == null || date == null || outcome == null || !date.isAfter(index) || "UNKNOWN".equals(outcome)) {
            return "UNKNOWN";
        }
        if (date.isAfter(horizon)) return "NO_EVENT";
        if ("NO_EVENT".equals(outcome) && date.isBefore(horizon)) return "UNKNOWN";
        return outcome;
    }

    /**
     * 科研使用必须有患者最新一次明确允许。未表态不再视为放行——没有记录就无法证明授权存在；
     * 已经入组的记录保留，退出由管理员显式撤销。
     */
    private void requireResearchUse(long subjectId, String action) {
        var consent = consents.decisionOf(subjectId);
        if (!consent.decided()) {
            throw invalid("缺少患者明确允许科研使用的最新授权，不能" + action);
        }
        if (!consent.researchUse()) {
            throw invalid("患者已于 " + consent.recordedAt() + " 撤回科研使用授权，不能" + action);
        }
    }

    /**
     * 科研随访属于科研使用：患者撤回科研使用后，医生连读取都不应看到既有结局。
     * 这里用 403 而不是 400，因为请求本身有效，只是没有读取该科研数据的授权。
     */
    private void requireResearchUseForRead(long subjectId) {
        var consent = consents.decisionOf(subjectId);
        if (!consent.decided()) {
            throw new BusinessException(
                    ErrorCode.ACCESS_DENIED,
                    "缺少患者明确允许科研使用的最新授权，不能读取科研随访记录");
        }
        if (!consent.researchUse()) {
            throw new BusinessException(
                    ErrorCode.ACCESS_DENIED,
                    "患者已于 " + consent.recordedAt() + " 撤回科研使用授权，不能读取科研随访记录");
        }
    }

    /** 患者明确关闭「随访联系」后不再录入科研随访；临床复诊走 follow-up 模块，不受此开关影响。 */
    private void requireFollowUpContact(long subjectId) {
        var consent = consents.decisionOf(subjectId);
        if (!consent.decided()) {
            throw invalid("缺少患者明确允许随访联系的最新授权，不能录入科研随访记录");
        }
        if (!consent.followUpContact()) {
            throw invalid("患者已于 " + consent.recordedAt() + " 撤回随访联系授权，不能录入科研随访记录");
        }
    }

    private Target target(Grant request, boolean active) {
        String project = required(request.project(), 50).toUpperCase(Locale.ROOT);
        if (!project.matches("[A-Z0-9][A-Z0-9_-]{0,49}")) throw invalid("项目编号仅支持字母、数字、短横线和下划线");
        var subjects = jdbc.queryForList("""
                SELECT id FROM subject WHERE subject_code=? AND data_version LIKE 'care-%' FOR UPDATE
                """, Long.class, required(request.subjectCode(), 50));
        if (subjects.isEmpty()) throw invalid("未找到普通患者档案");
        var users = jdbc.queryForList("SELECT id FROM sys_user WHERE username=?" + (active ? """
                 AND status='ACTIVE'
                 AND EXISTS (SELECT 1 FROM user_role ur JOIN sys_role r ON r.id=ur.role_id
                             WHERE ur.user_id=sys_user.id AND r.role_code='RESEARCHER')
                 AND NOT EXISTS (SELECT 1 FROM user_role ur JOIN sys_role r ON r.id=ur.role_id
                                 WHERE ur.user_id=sys_user.id AND r.role_code='PATIENT')
                """ : ""), Long.class, required(request.researcher(), 50));
        if (users.isEmpty()) throw invalid("未找到可用的研究员账号");
        return new Target(project, subjects.getFirst(), users.getFirst());
    }

    private void requireDoctor(AppUserPrincipal actor, long subjectId, boolean lock) {
        requireRole(actor, "DOCTOR");
        if (jdbc.queryForList("""
                SELECT s.id FROM subject s WHERE s.id=? AND s.data_version LIKE 'care-%'
                AND EXISTS (SELECT 1 FROM subject_permission p
                    WHERE p.subject_id=s.id AND p.user_id=? AND p.permission_type='MANAGE')
                AND NOT EXISTS (SELECT 1 FROM patient_account_request a WHERE a.subject_id=s.id
                    AND COALESCE(a.responsible_doctor_id,a.requested_by)<>?)
                """ + (lock ? " FOR UPDATE" : ""), Long.class, subjectId, actor.userId(), actor.userId()).isEmpty()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private static void requireRole(AppUserPrincipal actor, String role) {
        if (actor.roleCodes().contains("PATIENT") || !actor.roleCodes().contains(role)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private JsonNode node(String value) throws SQLException {
        if (value == null) return json.missingNode();
        try {
            return json.readTree(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException error) {
            throw new SQLException("Invalid stored validation snapshot or report", error);
        }
    }

    private Timestamp now() { return Timestamp.from(clock.instant()); }

    private static LocalDate date(ResultSet row, int column) throws SQLException {
        return row.getObject(column, LocalDate.class);
    }

    private static String auditTarget(Target target) {
        return "project=" + target.project() + " subjectId=" + target.subjectId() + " researcherId=" + target.researcherId();
    }

    private static String required(String value, int max) {
        if (value == null || value.isBlank() || value.strip().length() > max) throw invalid("请填写有效的必填字段");
        return value.strip();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }
}