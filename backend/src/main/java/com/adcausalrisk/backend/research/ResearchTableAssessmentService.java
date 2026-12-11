package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.common.PageResult;
import com.adcausalrisk.backend.importjob.IdempotencyRecordRepository;
import com.adcausalrisk.backend.importjob.csv.CsvParser;
import com.adcausalrisk.backend.importjob.csv.CsvRecord;
import com.adcausalrisk.backend.importjob.entity.IdempotencyRecord;
import com.adcausalrisk.backend.qualitycheck.CurrentArchiveQuality;
import com.adcausalrisk.backend.qualitycheck.QualityCheckService;
import com.adcausalrisk.backend.research.ResearchTableSnapshots.Snapshot;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectAccessPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.adcausalrisk.backend.research.ResearchTableProtocol.sha256;
import static com.adcausalrisk.backend.research.ResearchTableSnapshots.MANUAL_FEATURES;
import static com.adcausalrisk.backend.research.ResearchTableSnapshots.requireResearchRole;
import static com.adcausalrisk.backend.research.ResearchTaskExecution.OUTCOME_UNKNOWN;

@Service
class ResearchTableAssessmentService {
    private static final String OPERATION = "RESEARCH_TABLE_ASSESSMENT";
    private static final String TASK_QUERY = """
            SELECT t.id,t.snapshot_id,t.run_id,t.status,t.error_code,t.result_json,t.created_at,t.updated_at,
                   t.review_status,t.reviewed_by,t.reviewed_at,t.review_comment,
                   s.subject_id,s.authorized_user_id,s.data_scope,sub.subject_code,sub.alias AS subject_alias
            FROM research_table_task t
            JOIN research_table_snapshot s ON s.id=t.snapshot_id
            JOIN subject sub ON sub.id=s.subject_id
            """;

    record Task(long taskId, long snapshotId, long subjectId, String subjectCode, String subjectAlias,
                String runId, String status, String errorCode, String dataScope, JsonNode result,
                Instant createdAt, Instant updatedAt,
                String reviewStatus, Long reviewedBy, Instant reviewedAt, String reviewComment) {}

    record ReviewQueue(List<Task> items, long total, int page, int pageSize) {}
    record PatientPublication(boolean published, String message, String templateCode, Instant publishedAt) {}
    record TaskSummary(long tasksToday, long completedToday, long failedToday, long averageSeconds,
                       List<Task> recent) {}

    record Metrics(long tasksToday, long completed, long blocked, long failed, long running,
                   long pendingReview, long syncedSnapshots, long averageSeconds) {}
    record BatchItem(long subjectId, Long snapshotId, String hostSyncStatus, Long taskId,
                     String taskStatus, String message) {}
    record BatchResult(List<BatchItem> items, int succeeded, int failed) {}

    private record BatchVisit(
            String visitDate,
            BigDecimal mmse,
            BigDecimal cdrSb,
            String rawMmse,
            String rawCdrSb,
            String subjectDataVersion,
            String qualityStatus,
            String qualityDigest,
            String qualityDataVersion) {}

    private record Submission(long taskId, Snapshot snapshot, String executionId) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final IdempotencyRecordRepository idempotency;
    private final SubjectAccessPolicy access;
    private final ResearchTableClient client;
    private final ResearchTableSnapshots snapshots;
    private final ResearchTableProtocol protocol;
    private final ControlledResearchCompletion controlledCompletion;
    private final ResearchTaskLease lease;
    private final ResearchTaskExecution execution;
    private final QualityCheckService qualityChecks;
    private final CurrentArchiveQuality archiveQuality;
    private final PatientConclusionTemplateService conclusionTemplates;
    private final AuditService audit;
    private final Clock clock;
    private final ValidationPredictionIndex predictionIndex;
    ResearchTableAssessmentService(JdbcTemplate jdbc, PlatformTransactionManager manager,
            IdempotencyRecordRepository idempotency, SubjectAccessPolicy access,
            ResearchTableClient client, ResearchTableSnapshots snapshots,
            ResearchTableProtocol protocol,
            ResearchTaskLease lease, ResearchTaskExecution execution, QualityCheckService qualityChecks,
            AuditService audit, Clock clock,
            ControlledResearchCompletion controlledCompletion,
            CurrentArchiveQuality archiveQuality,
            PatientConclusionTemplateService conclusionTemplates, ValidationPredictionIndex predictionIndex) {
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(manager);
        this.idempotency = idempotency;
        this.access = access;
        this.client = client;
        this.snapshots = snapshots;
        this.protocol = protocol;
        this.controlledCompletion = controlledCompletion;
        this.lease = lease;
        this.execution = execution;
        this.qualityChecks = qualityChecks;
        this.archiveQuality = archiveQuality;
        this.conclusionTemplates = conclusionTemplates;
        this.audit = audit;
        this.clock = clock;
        this.predictionIndex = predictionIndex;
    }

    Task submit(long snapshotId, String key, AppUserPrincipal principal) {
        return submit(snapshotId, null, key, principal);
    }

    Task submit(long snapshotId, Long subjectId, String key, AppUserPrincipal principal) {
        requireResearchRole(principal);
        return submitBound(snapshotId, subjectId, key, principal, false, null);
    }

    Task submitDoctorFixture(long snapshotId, long subjectId, AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("DOCTOR") || principal.roleCodes().contains("PATIENT")
                || !access.hasExplicitManageGrant(principal.userId(), subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return submitBound(snapshotId, subjectId, "doctor-assessment-" + snapshotId, principal, true, null);
    }

    record ControlledDispatch(long requestId, long qualityId) {}

    Task submitControlledRequest(long snapshotId, long subjectId, ControlledDispatch dispatch, AppUserPrincipal principal) {
        requireResearchRole(principal);
        return submitBound(snapshotId, subjectId, "controlled-assessment-" + dispatch.requestId(), principal, false, dispatch);
    }

    private Task submitBound(long snapshotId, Long subjectId, String key, AppUserPrincipal principal,
                             boolean doctorFixture, ControlledDispatch dispatch) {
        if (key.isBlank() || key.length() > 100 || !key.equals(key.trim())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "幂等键须为1至100个字符");
        }
        String digest = snapshotKey(snapshotId);
        Submission submission;
        try {
            submission = transaction.execute(status -> reserve(snapshotId, subjectId, key, digest, principal, doctorFixture, dispatch));
        } catch (DataIntegrityViolationException race) {
            return replay(key, digest, principal).map(id -> find(id, principal)).orElseThrow(() -> race);
        }
        long taskId = submission.taskId();
        if (submission.snapshot() != null) {
            audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SUBMIT",
                    "taskId=" + taskId + " executionId=" + submission.executionId());
            execution.execute(taskId, submission.snapshot(), submission.executionId(),
                    dispatch == null ? null : controlledCompletion.endpoint());
            Task task = find(taskId, principal);
            audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_RESULT",
                    "taskId=" + taskId + " status=" + task.status());
            return task;
        }
        return find(taskId, principal);
    }

    /**
     * Turn the latest observed visit of each selected subject into a seven-variable
     * snapshot. Only MMSE and CDR-SB are available in the visit table; every other
     * variable is deliberately recorded as NOT_COLLECTED rather than imputed.
     */
    BatchResult batch(List<Long> requested, boolean evaluate, AppUserPrincipal principal) {
        requireResearchRole(principal);
        if (requested == null || requested.isEmpty() || requested.size() > 50) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择 1-50 个受试者");
        }
        Set<Long> subjectIds = new LinkedHashSet<>();
        for (Long id : requested) {
            if (id != null && id > 0) {
                subjectIds.add(id);
            }
        }
        if (subjectIds.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择 1-50 个受试者");
        }
        List<BatchItem> items = new ArrayList<>();
        for (long subjectId : subjectIds) {
            try {
                if (!access.canReadRawScores(principal, subjectId)) {
                    items.add(new BatchItem(subjectId, null, null, null, null, "没有该受试者的原始数据权限"));
                    continue;
                }
                BatchVisit visit = jdbc.query("""
                        SELECT v.visit_date,v.mmse,v.cdr_sb,v.raw_mmse,v.raw_cdr_sb,
                               s.data_version AS subject_data_version,
                               q.quality_status,q.input_digest AS quality_digest,
                               q.data_version AS quality_data_version
                        FROM visit v JOIN subject s ON s.id=v.subject_id
                        LEFT JOIN quality_check q ON q.id=(
                            SELECT q2.id FROM quality_check q2
                             WHERE q2.subject_id=v.subject_id
                             ORDER BY q2.checked_at DESC,q2.id DESC LIMIT 1)
                        WHERE v.subject_id=? AND v.is_current=TRUE
                        ORDER BY v.visit_date DESC,v.id DESC LIMIT 1
                        """, (row, index) -> new BatchVisit(
                        row.getDate("visit_date").toLocalDate().toString(),
                        row.getBigDecimal("mmse"), row.getBigDecimal("cdr_sb"),
                        row.getString("raw_mmse"), row.getString("raw_cdr_sb"),
                        row.getString("subject_data_version"), row.getString("quality_status"),
                        row.getString("quality_digest"), row.getString("quality_data_version")),
                        subjectId).stream().findFirst().orElse(null);
                if (visit == null) {
                    items.add(new BatchItem(subjectId, null, null, null, null, "没有可用于生成快照的访视数据"));
                    continue;
                }
                if (!"PASS".equals(visit.qualityStatus())) {
                    items.add(new BatchItem(subjectId, null, null, null, null,
                            visit.qualityStatus() == null
                                    ? "该受试者尚未完成质控，请先在质控页完成审核"
                                    : "最新质控状态为 " + visit.qualityStatus() + "，请先处理质控异常"));
                    continue;
                }
                if (visit.qualityDigest() == null
                        || !visit.qualityDigest().equals(qualityChecks.inputDigest(subjectId))) {
                    items.add(new BatchItem(subjectId, null, null, null, null,
                            "最新质控未绑定当前数据（已有新访视或数据更正），请重新质控"));
                    continue;
                }
                if (visit.qualityDataVersion() == null
                        || !visit.qualityDataVersion().equals(visit.subjectDataVersion())) {
                    items.add(new BatchItem(subjectId, null, null, null, null,
                            "最新质控的数据版本早于当前档案，请重新质控"));
                    continue;
                }
                BigDecimal mmse;
                BigDecimal cdrSb;
                try {
                    mmse = rawScore(visit.rawMmse(), visit.mmse());
                    cdrSb = rawScore(visit.rawCdrSb(), visit.cdrSb());
                } catch (NumberFormatException invalid) {
                    items.add(new BatchItem(subjectId, null, null, null, null,
                            "原始认知分数不可解析，请先修正访视数据"));
                    continue;
                }
                ObjectNode features = JsonNodeFactory.instance.objectNode();
                for (String feature : MANUAL_FEATURES) {
                    features.putNull(feature);
                }
                putIfPresent(features, "mmse", mmse);
                putIfPresent(features, "cdr_sb", cdrSb);
                var registration = snapshots.registerManualAndSync(subjectId, features, visit.visitDate(),
                        visit.subjectDataVersion(), null, principal);
                Long taskId = null;
                String taskStatus = null;
                String message = null;
                if (evaluate && "SYNCED".equals(registration.hostSyncStatus())) {
                    Task task = submit(registration.snapshotId(), "batch-" + registration.snapshotId(), principal);
                    taskId = task.taskId();
                    taskStatus = task.status();
                } else if (evaluate) {
                    message = "快照已登记，但尚未同步到研究宿主，暂未评估";
                }
                items.add(new BatchItem(subjectId, registration.snapshotId(), registration.hostSyncStatus(),
                        taskId, taskStatus, message));
            } catch (BusinessException problem) {
                items.add(new BatchItem(subjectId, null, null, null, null, problem.getMessage()));
            } catch (RuntimeException problem) {
                items.add(new BatchItem(subjectId, null, null, null, null, "批量生成失败"));
            }
        }
        int succeeded = (int) items.stream().filter(item -> item.snapshotId() != null).count();
        return new BatchResult(items, succeeded, items.size() - succeeded);
    }

    private static BigDecimal rawScore(String raw, BigDecimal derived) {
        if (raw == null || raw.isBlank()) return derived;
        return new BigDecimal(raw.trim());
    }

    private static void putIfPresent(ObjectNode features, String name, BigDecimal value) {
        if (value == null) {
            features.putNull(name);
        } else {
            // Python parses JSON numbers as doubles; normalize JDBC BigDecimal here so a
            // DECIMAL 24.00 and a JSON 24.0 produce the same canonical digest.
            features.put(name, value.doubleValue());
        }
    }

    /** Today's research throughput for the researcher workbench (owner-scoped). */
    TaskSummary summary(String dataScope, AppUserPrincipal principal) {
        requireResearchRole(principal);
        Instant start = LocalDate.now(clock).atStartOfDay(clock.getZone()).toInstant();
        List<Object> args = new ArrayList<>(List.of(principal.userId(), Timestamp.from(start)));
        if (dataScope != null) args.add(dataScope);
        String scope = dataScope == null ? "" : " AND s.data_scope=?";
        List<Task> tasks = jdbc.query(TASK_QUERY + " WHERE s.authorized_user_id=? AND t.created_at>=?"
                + scope + " ORDER BY t.created_at DESC,t.id DESC", (row, index) -> {
                    try {
                        return mapTask(row, principal);
                    } catch (BusinessException denied) {
                        if (denied.errorCode() == ErrorCode.ACCESS_DENIED) {
                            return null;
                        }
                        throw denied;
                    }
                }, args.toArray())
                .stream().filter(java.util.Objects::nonNull).toList();
        long completed = tasks.stream().filter(task -> "COMPLETED".equals(task.status())).count();
        long failed = tasks.stream().filter(task -> "FAILED".equals(task.status())
                || OUTCOME_UNKNOWN.equals(task.status())).count();
        long average = Math.round(tasks.stream().filter(task -> "COMPLETED".equals(task.status()))
                .mapToLong(task -> Math.max(0, Duration.between(task.createdAt(), task.updatedAt()).toSeconds()))
                .average().orElse(0));
        return new TaskSummary(tasks.size(), completed, failed, average,
                tasks.stream().limit(5).toList());
    }

    Metrics metrics(String dataScope, AppUserPrincipal principal) {
        requireMetricsRole(principal);
        Instant start = LocalDate.now(clock).atStartOfDay(clock.getZone()).toInstant();
        String scope;
        List<Object> args = new ArrayList<>();
        if (principal.roleCodes().contains("ADMIN")) {
            scope = "";
        } else if (principal.roleCodes().contains("DOCTOR")) {
            scope = " AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.subject_id"
                    + " AND p.user_id=? AND p.permission_type IN ('VIEW','MANAGE'))";
            args.add(principal.userId());
        } else {
            scope = " AND s.authorized_user_id=?";
            args.add(principal.userId());
        }
        if (dataScope != null) {
            scope += " AND s.data_scope=?";
            args.add(dataScope);
        }
        args.add(Timestamp.from(start));
        List<Object[]> rows = jdbc.query("""
                SELECT t.status,t.review_status,t.created_at,t.updated_at
                FROM research_table_task t
                JOIN research_table_snapshot s ON s.id=t.snapshot_id
                WHERE 1=1
                """ + scope + " AND t.created_at>=?", (row, index) -> new Object[] {
                row.getString(1), row.getString(2), row.getTimestamp(3), row.getTimestamp(4)
        }, args.toArray());

        long completed = 0;
        long blocked = 0;
        long failed = 0;
        long running = 0;
        long pendingReview = 0;
        long durationSeconds = 0;
        long durationCount = 0;
        for (Object[] row : rows) {
            String status = (String) row[0];
            String review = (String) row[1];
            if ("COMPLETED".equals(status)) {
                completed++;
                if ("PENDING".equals(review)) {
                    pendingReview++;
                }
                Timestamp created = (Timestamp) row[2];
                Timestamp updated = (Timestamp) row[3];
                if (created != null && updated != null) {
                    durationSeconds += Math.max(0, Duration.between(created.toInstant(), updated.toInstant()).getSeconds());
                    durationCount++;
                }
            } else if ("BLOCKED".equals(status)) {
                blocked++;
            } else if ("FAILED".equals(status) || OUTCOME_UNKNOWN.equals(status)) {
                failed++;
            } else if ("RUNNING".equals(status)) {
                running++;
            }
        }

        List<Object> syncArgs = args.subList(0, args.size() - 1);
        Long synced = jdbc.queryForObject(
                "SELECT COUNT(*) FROM research_table_snapshot s WHERE s.host_sync_status='SYNCED'" + scope,
                Long.class, syncArgs.toArray());
        long averageSeconds = durationCount == 0 ? 0 : durationSeconds / durationCount;
        return new Metrics(rows.size(), completed, blocked, failed, running, pendingReview,
                synced == null ? 0 : synced, averageSeconds);
    }

    JsonNode timepointGraph(long snapshotId, long subjectId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        Snapshot snapshot = snapshots.forGraph(snapshotId, subjectId, principal);
        var binding = snapshot.binding();
        var lookup = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("snapshotId", snapshotId).put("subjectId", subjectId).put("runId", binding.runId())
                .put("requestSha256", binding.requestSha256()).put("inputSha256", binding.inputSha256())
                .put("contextSha256", binding.contextSha256());
        JsonNode result = graphReply(lookup);
        Snapshot current = snapshots.forGraph(snapshotId, subjectId, principal);
        if (!snapshot.binding().equals(current.binding()) || !snapshot.dataScope().equals(current.dataScope())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return ResearchGraphReceipt.validate(result, lookup, snapshot.dataScope(),
                snapshot.request().path("indexDate").asText(), snapshot.request().path("availabilityPolicy").asText());
    }

    JsonNode timepointGraphExample(String example, AppUserPrincipal principal) {
        requireResearchRole(principal);
        if (!Set.of("before-index", "unknown-availability").contains(example)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "未知的时点图谱测试样例");
        }
        var lookup = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("example", example);
        return ResearchGraphReceipt.validate(graphReply(lookup), lookup, "CONSTRUCTED_EXAMPLE", null, "AS_OF_INDEX");
    }

    private JsonNode graphReply(JsonNode lookup) {
        try {
            var reply = client.graphTimepoint(lookup.toString().getBytes(StandardCharsets.UTF_8));
            if (reply != null && reply.httpStatus() == 200) return reply.body();
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "时点图谱宿主回执无效");
        }
        throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "时点图谱宿主未就绪或未登记此快照");
    }

    private Submission reserve(long snapshotId, Long subjectId, String key, String digest, AppUserPrincipal principal,
                               boolean doctorFixture, ControlledDispatch dispatch) {
        // Serialize this actor's reservations across snapshots and release the lock before HTTP.
        jdbc.queryForObject("SELECT id FROM sys_user WHERE id=? FOR UPDATE", Long.class, principal.userId());
        if (doctorFixture || dispatch != null) {
            jdbc.queryForObject("SELECT id FROM subject WHERE id=? FOR UPDATE", Long.class, subjectId);
        }
        Snapshot snapshot = snapshots.lockForSubmission(snapshotId, subjectId, principal, doctorFixture);
        Optional<Long> existing = replay(key, digest, principal);
        if (existing.isPresent()) {
            return new Submission(existing.get(), null, null);
        }
        if (dispatch != null) reserveControlledDispatch(dispatch, snapshot, principal);
        String syncStatus = jdbc.queryForObject(
                "SELECT host_sync_status FROM research_table_snapshot WHERE id=?", String.class, snapshotId);
        if (!"SYNCED".equals(syncStatus)) {
            throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE,
                    "该快照尚未同步到研究宿主，请等待登记完成或联系管理员");
        }
        var tasks = jdbc.queryForList("SELECT id FROM research_table_task WHERE snapshot_id=?", Long.class, snapshotId);
        if (!tasks.isEmpty()) {
            if (doctorFixture && snapshots.isCareFixture(snapshot.request())) return new Submission(tasks.get(0), null, null);
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "该冻结快照已有关联任务");
        }
        jdbc.update("UPDATE research_table_snapshot SET authorized_user_id=? WHERE id=? AND doctor_handoff=TRUE",
                principal.userId(), snapshotId);
        client.requireConfigured();
        var keys = new GeneratedKeyHolder();
        Timestamp now = Timestamp.from(clock.instant());
        String executionId = UUID.randomUUID().toString();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO research_table_task(snapshot_id,run_id,status,error_code,execution_id,
                        created_at,updated_at)
                    VALUES(?,?,?,?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, snapshotId);
            statement.setString(2, snapshot.request().get("runId").textValue());
            statement.setString(3, "RUNNING");
            statement.setString(4, null);
            statement.setString(5, executionId);
            statement.setTimestamp(6, now);
            statement.setTimestamp(7, now);
            return statement;
        }, keys);
        long id = keys.getKey().longValue();
        idempotency.saveAndFlush(new IdempotencyRecord(principal.userId(), OPERATION, key, digest, id));
        // Claim inside the reservation transaction. An unowned RUNNING row never reaches another
        // instance, while the conditional UPDATE still gives the task a visible lease.
        if (!lease.claim(id, executionId)) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "研究任务无法取得执行租约");
        }
        return new Submission(id, snapshot, executionId);
    }

    private void reserveControlledDispatch(ControlledDispatch dispatch, Snapshot snapshot, AppUserPrincipal principal) {
        var binding = snapshot.binding();
        requireControlledDispatch(dispatch.qualityId(), snapshot, principal);
        int changed = jdbc.update("""
                UPDATE controlled_assessment_request SET snapshot_id=?
                WHERE id=? AND subject_id=? AND quality_check_id=? AND snapshot_id IS NULL
                """, binding.snapshotId(), dispatch.requestId(), binding.subjectId(), dispatch.qualityId());
        if (changed != 1) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "评估申请已关联任务，请刷新状态");
        }
    }

    private void requireControlledDispatch(long qualityId, Snapshot snapshot, AppUserPrincipal principal) {
        var binding = snapshot.binding();
        var gate = archiveQuality.forSubject(binding.subjectId());
        if (!"CONTROLLED_RESEARCH".equals(snapshot.dataScope()) || !principal.roleCodes().contains("RESEARCHER")
                || !hasExplicitReviewGrant(principal.userId(), binding.subjectId())
                || !"RETROSPECTIVE_SNAPSHOT".equals(snapshot.request().path("availabilityPolicy").asText())
                || !java.util.Objects.equals(qualityId, gate.id()) || !gate.matchesVisit(snapshot.request())
                || !binding.requestSha256().equals(protocol.digest(snapshot.request()))
                || !binding.inputSha256().equals(protocol.digest(protocol.admissionCore(snapshot.request(), snapshot.model())))
                || !controlledCompletion.permits(client.configuredAssessmentEndpoint(), binding)) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "当前质控、档案授权或执行许可已变化");
        }
    }

    private Optional<Long> replay(String key, String digest, AppUserPrincipal principal) {
        return idempotency.findByUserIdAndOperationAndIdempotencyKey(principal.userId(), OPERATION, key)
                .map(record -> {
                    if (!digest.equals(record.getRequestDigest())) {
                        throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "幂等键已绑定其他冻结快照");
                    }
                    return record.getResultId();
                });
    }

    private record ReportScope(String filter, List<Object> params) {}

    /**
     * The report list, report detail and export share one authorization rule. A doctor needs an
     * explicit VIEW/MANAGE grant for the subject; a researcher is limited to their own snapshots
     * unless they have full raw-score visibility, in which case every researcher snapshot is
     * readable. This intentionally does not fall back to the broader task detail rule.
     */
    private ReportScope reportScope(AppUserPrincipal principal) {
        requireReportRole(principal);
        List<Object> params = new ArrayList<>();
        String filter;
        if (principal.roleCodes().contains("DOCTOR")) {
            filter = " AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.subject_id"
                    + " AND p.user_id=? AND p.permission_type IN ('VIEW','MANAGE'))";
            params.add(principal.userId());
        } else {
            filter = " AND s.authorized_user_id=?";
            params.add(principal.userId());
            if (!access.hasFullRawScoreVisibility(principal)) {
                filter += " AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.subject_id"
                        + " AND p.user_id=? AND p.permission_type IN ('VIEW','MANAGE'))";
                params.add(principal.userId());
            }
        }
        return new ReportScope(filter, List.copyOf(params));
    }

    Task report(long id, AppUserPrincipal principal) {
        return reportRow(id, principal, (row, index) -> mapTask(row, principal));
    }

    ValidationPredictionIndex.Status validationIndexStatus(long id, AppUserPrincipal principal) {
        String status = reportRow(id, principal, (row, index) -> {
            requireTaskRead(row, principal);
            return row.getString("status");
        });
        return predictionIndex.status(id, status);
    }

    private <T> T reportRow(long id, AppUserPrincipal principal,
                            org.springframework.jdbc.core.RowMapper<T> mapper) {
        ReportScope scope = reportScope(principal);
        List<Object> params = new ArrayList<>();
        params.add(id);
        params.addAll(scope.params());
        return jdbc.query(TASK_QUERY + " WHERE t.id=?" + scope.filter(), mapper, params.toArray())
                .stream()
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    Task find(long id, AppUserPrincipal principal) {
        requireArchiveRole(principal);
        return jdbc.query(TASK_QUERY + " WHERE t.id=?", (row, index) -> mapTask(row, principal),
                id).stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    ReviewQueue reviewQueue(String status, int page, int pageSize, String dataScope, boolean managedOnly,
                            AppUserPrincipal principal) {
        requireReviewRole(principal);
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, pageSize));
        boolean all = status == null || status.isBlank() || "ALL".equalsIgnoreCase(status);
        String reviewFilter = all ? "" : " AND t.review_status=?";
        String permissionFilter =
                " AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.subject_id"
                        + " AND p.user_id=? AND p.permission_type "
                        + (managedOnly ? "='MANAGE')" : "IN ('VIEW','MANAGE'))");
        String from = """
                FROM research_table_task t
                JOIN research_table_snapshot s ON s.id=t.snapshot_id
                JOIN subject sub ON sub.id=s.subject_id
                WHERE t.status='COMPLETED'
                """ + reviewFilter + permissionFilter
                + (managedOnly ? " AND t.result_json IS NOT NULL" : "") + (dataScope == null ? "" : " AND s.data_scope=?");
        List<Object> params = new ArrayList<>();
        if (!all) params.add(status.toUpperCase(Locale.ROOT));
        params.add(principal.userId());
        if (dataScope != null) params.add(dataScope);

        Long total = jdbc.queryForObject("SELECT COUNT(*) " + from, Long.class, params.toArray());
        String select = """
                SELECT t.id,t.snapshot_id,t.run_id,t.status,t.error_code,t.result_json,t.created_at,t.updated_at,
                       t.review_status,t.reviewed_by,t.reviewed_at,t.review_comment,
                       s.subject_id,s.authorized_user_id,s.data_scope,sub.subject_code,sub.alias AS subject_alias
                """ + from + " ORDER BY t.created_at DESC,t.id DESC LIMIT ? OFFSET ?";
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((long) (safePage - 1) * safeSize);
        List<Task> items = jdbc.query(select, (row, index) -> mapTask(row, principal), pageParams.toArray());
        return new ReviewQueue(items, total == null ? 0 : total, safePage, safeSize);
    }

    ReviewQueue reports(String status, int page, int pageSize, String dataScope, Long subjectId, AppUserPrincipal principal) {
        return reports(status, page, pageSize, dataScope, subjectId, null, principal);
    }

    ReviewQueue reports(String status, int page, int pageSize, String dataScope, Long subjectId,
                        String publication, AppUserPrincipal principal) {
        ReportScope scope = reportScope(principal);
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, pageSize));
        boolean all = status == null || status.isBlank() || "ALL".equalsIgnoreCase(status);
        String statusFilter = all ? " AND t.status<>'RUNNING'" : " AND t.status=?";
        List<Object> params = new ArrayList<>();
        if (!all) params.add(status.toUpperCase(Locale.ROOT));
        params.addAll(scope.params());
        if (dataScope != null) params.add(dataScope);
        if (subjectId != null) params.add(subjectId);
        String publicationFilter = "";
        if ("UNSIGNED".equalsIgnoreCase(publication)) {
            publicationFilter = """
                     AND t.status='COMPLETED' AND t.review_status='CONFIRMED'
                     AND NOT EXISTS (
                       SELECT 1 FROM patient_research_publication p
                       WHERE p.task_id=t.id AND p.action='PUBLISHED'
                         AND p.id=(SELECT MAX(p2.id) FROM patient_research_publication p2 WHERE p2.task_id=t.id)
                     )
                    """;
        }
        String from = """
                FROM research_table_task t
                JOIN research_table_snapshot s ON s.id=t.snapshot_id
                JOIN subject sub ON sub.id=s.subject_id
                WHERE 1=1
                """ + statusFilter + scope.filter() + (dataScope == null ? "" : " AND s.data_scope=?")
                        + (subjectId == null ? "" : " AND s.subject_id=?") + publicationFilter;
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + from, Long.class, params.toArray());
        String select = """
                SELECT t.id,t.snapshot_id,t.run_id,t.status,t.error_code,t.result_json,t.created_at,t.updated_at,
                       t.review_status,t.reviewed_by,t.reviewed_at,t.review_comment,
                       s.subject_id,s.authorized_user_id,s.data_scope,sub.subject_code,sub.alias AS subject_alias
                """ + from + " ORDER BY t.created_at DESC,t.id DESC LIMIT ? OFFSET ?";
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(safeSize);
        pageParams.add((long) (safePage - 1) * safeSize);
        List<Task> items = jdbc.query(select, (row, index) -> mapTask(row, principal), pageParams.toArray());
        return new ReviewQueue(items, total == null ? 0 : total, safePage, safeSize);
    }

    Task review(long taskId, String decision, String comment, AppUserPrincipal principal) {
        requireReviewRole(principal);
        String normalized = decision == null ? "" : decision.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("CONFIRMED", "NEEDS_DATA", "REJECTED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "复核结论不合法");
        }
        String text = comment == null ? "" : comment.trim();
        if (text.isEmpty() || text.length() > 2000) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "复核意见必填且不能超过 2000 字");
        }
        Task task = find(taskId, principal);
        if (!hasExplicitReviewGrant(principal.userId(), task.subjectId())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        if (!"COMPLETED".equals(task.status())) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "仅已完成的研究任务可复核");
        }
        int updated = jdbc.update("""
                UPDATE research_table_task
                SET review_status=?,reviewed_by=?,reviewed_at=?,review_comment=?
                WHERE id=? AND status='COMPLETED' AND review_status='PENDING'
                """, normalized, principal.userId(), Timestamp.from(clock.instant()), text, taskId);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "该研究任务已被复核，请刷新后查看");
        }
        audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_REVIEW",
                "taskId=" + taskId + " decision=" + normalized);
        return find(taskId, principal);
    }

    PatientPublication publication(long id, AppUserPrincipal actor) {
        requirePublicationReview(id, actor);
        return lastPublication(id);
    }

    PatientPublication changePublication(long id, String message, boolean publish, AppUserPrincipal actor) {
        return changePublication(id, null, message, publish, actor);
    }

    PatientPublication changePublication(long id, String templateCode, String message, boolean publish,
            AppUserPrincipal actor) {
        String text = message == null ? "" : message.strip();
        if (publish && (text.isEmpty() || text.length() > 1000)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "患者说明须填写 1 至 1000 个字符");
        }
        String code = templateCode == null ? null : templateCode.strip();
        if (publish) {
            conclusionTemplates.requireActive(code);
        }
        return transaction.execute(ignored -> {
            requireReviewRole(actor);
            jdbc.query("SELECT id FROM research_table_task WHERE id=? FOR UPDATE", (row, index) -> row.getLong(1), id);
            var task = requirePublicationReview(id, actor);
            if (!"COMPLETED".equals(task.status()) || !"CONFIRMED".equals(task.reviewStatus())) {
                throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "请先确认本次医生复核");
            }
            var previous = lastPublication(id);
            String nextCode = publish ? code : null;
            String nextMessage = publish ? text : null;
            boolean unchanged = previous.published() == publish
                    && java.util.Objects.equals(previous.message(), nextMessage)
                    && java.util.Objects.equals(previous.templateCode(), nextCode);
            if (unchanged) {
                return previous;
            }
            var next = new PatientPublication(publish, nextMessage, nextCode,
                    publish ? clock.instant() : null);
            jdbc.update("""
                    INSERT INTO patient_research_publication(task_id,actor_id,action,message,template_code,recorded_at)
                    VALUES(?,?,?,?,?,?)
                    """, id, actor.userId(), publish ? "PUBLISHED" : "WITHDRAWN", next.message(),
                    next.templateCode(), Timestamp.from(clock.instant()));
            audit.recordQuietly(actor.userId(), publish ? "PATIENT_SUMMARY_PUBLISHED" : "PATIENT_SUMMARY_WITHDRAWN",
                    "taskId=" + id + (next.templateCode() == null ? "" : " template=" + next.templateCode()));
            return next;
        });
    }

    private Task requirePublicationReview(long id, AppUserPrincipal actor) {
        requireReviewRole(actor);
        Task task = find(id, actor);
        if (!access.hasExplicitManageGrant(actor.userId(), task.subjectId())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅有档案管理权限的医生可以发布患者说明");
        }
        return task;
    }

    private PatientPublication lastPublication(long id) {
        return jdbc.query("""
                SELECT action,message,template_code,recorded_at FROM patient_research_publication
                WHERE task_id=? ORDER BY id DESC LIMIT 1
                """, (row, index) -> new PatientPublication(
                        "PUBLISHED".equals(row.getString(1)),
                        row.getString(2),
                        row.getString(3),
                        "PUBLISHED".equals(row.getString(1)) && row.getTimestamp(4) != null
                                ? row.getTimestamp(4).toInstant() : null), id)
                .stream().findFirst().orElseGet(() -> new PatientPublication(false, null, null, null));
    }

    /** Research results that belong to one subject, readable by the treating doctor as well. */
    List<Task> archive(long subjectId, AppUserPrincipal principal) {
        requireArchiveRole(principal);
        if (!access.canReadRawScores(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        if (principal.roleCodes().contains("DOCTOR")) {
            return jdbc.query(TASK_QUERY + """
                     WHERE s.subject_id=?
                     ORDER BY t.created_at DESC,t.id DESC LIMIT 50
                    """, (row, index) -> mapTask(row, principal), subjectId);
        }
        return jdbc.query(TASK_QUERY + """
                 WHERE s.subject_id=? AND s.authorized_user_id=?
                 ORDER BY t.created_at DESC,t.id DESC LIMIT 50
                """, (row, index) -> mapTask(row, principal), subjectId, principal.userId());
    }

    List<Task> history(long subjectId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        if (!access.canReadRawScores(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return jdbc.query(TASK_QUERY + """
                 WHERE s.subject_id=? AND s.authorized_user_id=?
                 ORDER BY t.created_at DESC,t.id DESC LIMIT 50
                """, (row, index) -> mapTask(row, principal), subjectId, principal.userId());
    }

    Task retry(long taskId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        Task task = find(taskId, principal);
        if (!"FAILED".equals(task.status()) && !OUTCOME_UNKNOWN.equals(task.status())) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "仅失败或结果未知的研究任务可重试");
        }
        Snapshot snapshot = snapshots.forRetry(task.snapshotId(), principal);
        // Refuse before claiming the task when the host is disabled; otherwise the retry
        // would be left RUNNING without an executor.
        client.requireConfigured();
        String executionId = UUID.randomUUID().toString();
        boolean controlled = "CONTROLLED_RESEARCH".equals(snapshot.dataScope());
        java.net.URI allowedEndpoint = controlled ? controlledCompletion.endpoint() : null;
        // Reset and claim in one transaction so scheduled lease recovery can never observe a
        // transient RUNNING row with no owner between the two statements.
        transaction.executeWithoutResult(status -> {
            if (controlled) {
                long subjectId = snapshot.binding().subjectId();
                jdbc.queryForObject("SELECT id FROM subject WHERE id=? FOR UPDATE", Long.class, subjectId);
                Long qualityId = jdbc.query("""
                        SELECT a.quality_check_id FROM controlled_assessment_request a
                        WHERE a.subject_id=? AND a.snapshot_id=? AND a.id=(
                            SELECT MAX(id) FROM controlled_assessment_request WHERE subject_id=?)
                        """, (row, index) -> row.getLong(1), subjectId, snapshot.binding().snapshotId(), subjectId)
                        .stream().findFirst().orElse(null);
                if (qualityId == null || allowedEndpoint == null) {
                    throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "原评估申请已失效，请重新核验资料");
                }
                requireControlledDispatch(qualityId, snapshot, principal);
            }
            lease.claimRetry(taskId, executionId);
        });
        audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_RETRY",
                "taskId=" + taskId + " executionId=" + executionId);
        execution.execute(taskId, snapshot, executionId, allowedEndpoint);
        audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_RESULT",
                "taskId=" + taskId + " status=" + find(taskId, principal).status());
        return find(taskId, principal);
    }

    private void requireTaskRead(ResultSet row, AppUserPrincipal principal) throws SQLException {
        long subjectId = row.getLong("subject_id");
        long ownerId = row.getLong("authorized_user_id");
        boolean owner = principal.userId() == ownerId;
        boolean treatingDoctor = principal.roleCodes().contains("DOCTOR");
        // Every read requires a *current* archive permission; ownership alone no longer
        // grants access after it is revoked.
        if (!access.canReadRawScores(principal, subjectId) || (!owner && !treatingDoctor)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private Task mapTask(ResultSet row, AppUserPrincipal principal) throws SQLException {
        requireTaskRead(row, principal);
        long subjectId = row.getLong("subject_id");
        String result = row.getString("result_json");
        try {
            Timestamp reviewedAt = row.getTimestamp("reviewed_at");
            long reviewedBy = row.getLong("reviewed_by");
            Long reviewer = row.wasNull() ? null : reviewedBy;
            return new Task(row.getLong("id"), row.getLong("snapshot_id"), subjectId,
                    row.getString("subject_code"), row.getString("subject_alias"),
                    row.getString("run_id"),
                    row.getString("status"), row.getString("error_code"), row.getString("data_scope"),
                    result == null ? null : protocol.parse(result.getBytes(StandardCharsets.UTF_8)),
                    row.getTimestamp("created_at").toInstant(), row.getTimestamp("updated_at").toInstant(),
                    row.getString("review_status"), reviewer,
                    reviewedAt == null ? null : reviewedAt.toInstant(), row.getString("review_comment"));
        } catch (IOException invalid) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "研究任务结果不可读取");
        }
    }

    /** Clinical review is narrower than research read: an explicit VIEW/MANAGE grant is required. */
    private boolean hasExplicitReviewGrant(long userId, long subjectId) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM subject_permission
                WHERE subject_id=? AND user_id=? AND permission_type IN ('VIEW','MANAGE')
                """, Long.class, subjectId, userId);
        return count != null && count > 0;
    }

    private static void requireMetricsRole(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT")
                || (!principal.roleCodes().contains("ADMIN")
                && !principal.roleCodes().contains("DOCTOR")
                && !principal.roleCodes().contains("RESEARCHER"))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private static void requireReportRole(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT")
                || (!principal.roleCodes().contains("DOCTOR") && !principal.roleCodes().contains("RESEARCHER"))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private static void requireReviewRole(AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("DOCTOR") || principal.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private static void requireArchiveRole(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        if (!principal.roleCodes().contains("ADMIN")
                && !principal.roleCodes().contains("RESEARCHER")
                && !principal.roleCodes().contains("DOCTOR")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private static String snapshotKey(long id) {
        return sha256((OPERATION + "/" + id).getBytes(StandardCharsets.UTF_8));
    }
}
