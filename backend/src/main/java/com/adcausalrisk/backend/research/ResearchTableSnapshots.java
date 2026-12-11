package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.common.PageResult;
import com.adcausalrisk.backend.importjob.csv.CsvParser;
import com.adcausalrisk.backend.importjob.csv.CsvRecord;
import com.adcausalrisk.backend.qualitycheck.CurrentArchiveQuality;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectAccessPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.adcausalrisk.backend.research.ResearchModelIdentity.MODEL_KEY;
import static com.adcausalrisk.backend.research.ResearchTableProtocol.sha256;

/** Registers frozen inputs and verifies their bindings before the caller may use them. */
@Service
class ResearchTableSnapshots {
    static final List<String> MANUAL_FEATURES = List.of(
            "age_years", "education_years", "mmse", "cdr_sb", "cdr_global", "adas__total13", "faq__faqtotal");

    record SnapshotOption(long snapshotId, Long taskId, String hostSyncStatus,
                          boolean compatible, String compatibilityMessage, String modelKey, String dataScope) {}
    record Registration(long snapshotId, String hostSyncStatus) {}
    record MigrationResult(int migrated, int failed, int skipped, List<Long> failedSnapshotIds,
                           List<Long> skippedSnapshotIds) {}

    record Snapshot(byte[] requestBytes, JsonNode request, JsonNode model, String dataScope,
                            ControlledResearchCompletion.Binding binding) {}

    private record SyncSnapshot(long subjectId, long ownerId, String request, String model,
                                String context, String dataScope, String wireSha256,
                                String requestSha256, String inputSha256, String contextSha256) {}

    private final JdbcTemplate jdbc;
    private final SubjectAccessPolicy access;
    private final ResearchTableClient client;
    private final SyntheticCareIdentity syntheticCare;
    private final ResearchTableProtocol protocol;
    private final ResearchModelIdentity modelIdentity;
    private final CurrentArchiveQuality archiveQuality;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate transaction;
    @Value("${research.table.test-fixtures-enabled:false}")
    private boolean testFixturesEnabled;
    @Value("${research.table.controlled-admission-enabled:false}")
    private boolean controlledAdmissionEnabled;

    ResearchTableSnapshots(JdbcTemplate jdbc, SubjectAccessPolicy access, ResearchTableClient client,
            SyntheticCareIdentity syntheticCare, ResearchTableProtocol protocol, ResearchModelIdentity modelIdentity,
            CurrentArchiveQuality archiveQuality, AuditService audit, Clock clock, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.access = access;
        this.client = client;
        this.syntheticCare = syntheticCare;
        this.protocol = protocol;
        this.modelIdentity = modelIdentity;
        this.archiveQuality = archiveQuality;
        this.audit = audit;
        this.clock = clock;
        this.transaction = new TransactionTemplate(manager);
    }

    String intakeState(long subjectId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        if (!access.canReadRawScores(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return jdbc.query("""
                SELECT CASE WHEN NOT EXISTS (SELECT 1 FROM research_table_snapshot s
                                             WHERE s.subject_id=sub.id AND s.doctor_handoff=TRUE)
                                 THEN 'NO_INTAKE'
                            WHEN EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=sub.id
                                         AND p.user_id=? AND p.permission_type IN ('VIEW','MANAGE'))
                                 THEN 'READY'
                            ELSE 'WAITING_RESEARCH_GRANT' END
                FROM subject sub
                WHERE sub.id=?
                """, (row, index) -> row.getString(1), principal.userId(), subjectId).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    private long register(long subjectId, JsonNode request, AppUserPrincipal principal) {
        requireResearchRole(principal);
        return register(subjectId, request, principal, false);
    }

    private long register(long subjectId, JsonNode request, AppUserPrincipal principal, boolean handoff) {
        if (!access.canReadRawScores(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        var wire = fixtureIdentity(subjectId, handoff);
        if (wire == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究档案须使用独立来源冻结的快照");
        }
        ObjectNode model = modelIdentity.identity(request.path("modelKey").asText(), protocol);
        if (model == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究模型未配置");
        }
        ObjectNode normalized = validateFixtureRequest(normalizedRequest(request, wire.subjectCode()), model,
                "研究请求或模型身份不符合契约");
        byte[] requestBytes = protocol.canonicalBytes(normalized);
        String requestDigest = protocol.digest(normalized);
        String inputDigest = protocol.digest(protocol.admissionCore(normalized, model));
        JsonNode context = protocol.registrationContext(normalized, model);
        String contextDigest = protocol.digest(context);
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO research_table_snapshot(subject_id,authorized_user_id,request_json,wire_sha256,
                        request_sha256,model_json,data_scope,input_sha256,context_sha256,context_json,doctor_handoff)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, subjectId);
            statement.setLong(2, principal.userId());
            statement.setString(3, new String(requestBytes, StandardCharsets.UTF_8));
            statement.setString(4, sha256(requestBytes));
            statement.setString(5, requestDigest);
            statement.setString(6, model.toString());
            statement.setString(7, "CONSTRUCTED_VALIDATION");
            statement.setString(8, inputDigest);
            statement.setString(9, contextDigest);
            statement.setString(10, context.toString());
            statement.setBoolean(11, handoff);
            return statement;
        }, keys);
        long id = keys.getKey().longValue();
        audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_REGISTERED",
                "snapshotId=" + id + " subjectId=" + subjectId);
        return id;
    }

    long registerCareFixture(long subjectId, CurrentArchiveQuality.Visit visit, AppUserPrincipal actor) {
        var wire = fixtureIdentity(subjectId, true);
        if (!syntheticCare.enabled() || wire == null || !wire.subjectCode().startsWith("DEMO-CARE-")
                || !access.hasExplicitManageGrant(actor.userId(), subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        var extra = visit.modelInputs();
        var features = JsonNodeFactory.instance.objectNode();
        // Use the same JSON number representation as the research CSV path. SQL decimal scale
        // is a storage detail and must not change the digest verified by the Python host.
        features.put("mmse", visit.mmse().doubleValue());
        features.put("cdr_sb", visit.cdrSb().doubleValue());
        features.put("age_years", extra.ageYears().doubleValue());
        features.put("education_years", extra.educationYears().doubleValue());
        features.put("cdr_global", extra.cdrGlobal().doubleValue());
        features.put("adas__total13", extra.adasCog13().doubleValue());
        features.put("faq__faqtotal", extra.faqTotal().doubleValue());
        var request = manualRequest(wire.subjectCode(), features, visit.date(), wire.dataVersion(),
                "run-care-" + UUID.randomUUID());
        return register(subjectId, request, actor, true);
    }

    String syncCareFixture(long snapshotId, AppUserPrincipal actor) {
        return syncToHost(snapshotId, actor, true);
    }

    private SyntheticCareIdentity.Wire fixtureIdentity(long subjectId, boolean handoff) {
        return jdbc.query("SELECT subject_code,data_version FROM subject WHERE id=?",
                (row, index) -> syntheticCare.resolve(subjectId, row.getString(1), row.getString(2), handoff), subjectId)
                .stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    Registration recordDoctorIntake(long subjectId, JsonNode features, String date, AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("DOCTOR") || !access.canManage(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        var subject = jdbc.queryForMap("SELECT subject_code,data_version FROM subject WHERE id=?", subjectId);
        String code = (String) subject.get("subject_code");
        if (!code.startsWith("DEMO-") || !features.isObject()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "本入口用于模拟档案录入");
        }
        try {
            LocalDate.parse(date);
        } catch (java.time.DateTimeException invalid) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请输入有效的评估日期");
        }
        for (String feature : MANUAL_FEATURES) {
            if (!features.path(feature).isNumber()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请填写七项模型输入");
            }
        }
        var request = manualRequest(code, features, date, (String) subject.get("data_version"),
                "run-intake-" + UUID.randomUUID());
        long id = register(subjectId, request, principal, true);
        return new Registration(id, syncToHost(id, principal, true));
    }

    record DoctorIntakeView(long snapshotId, String indexDate, String hostSyncStatus, JsonNode features) {}

    PageResult<DoctorIntakeView> doctorIntakeHistory(long subjectId, int page, int pageSize,
                                                     AppUserPrincipal principal) {
        if (subjectId <= 0 || page < 1 || pageSize < 1 || pageSize > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "档案编号或分页参数无效");
        }
        if (!principal.roleCodes().contains("DOCTOR") || principal.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        long permitted = jdbc.queryForObject("""
                SELECT COUNT(*) FROM subject sub JOIN subject_permission p ON p.subject_id=sub.id
                WHERE sub.id=? AND sub.subject_code LIKE 'DEMO-%' AND p.user_id=? AND p.permission_type='MANAGE'
                """, Long.class, subjectId, principal.userId());
        if (permitted == 0) throw new BusinessException(ErrorCode.ACCESS_DENIED);
        String scope = " FROM research_table_snapshot WHERE subject_id=? AND doctor_handoff=TRUE"
                + " AND data_scope='CONSTRUCTED_VALIDATION'";
        long total = jdbc.queryForObject("SELECT COUNT(*)" + scope, Long.class, subjectId);
        var items = jdbc.query("SELECT id,request_json,wire_sha256,host_sync_status" + scope
                        + " ORDER BY id DESC LIMIT ? OFFSET ?", (row, index) -> {
                    byte[] bytes = row.getString("request_json").getBytes(StandardCharsets.UTF_8);
                    try {
                        if (!sha256(bytes).equals(row.getString("wire_sha256"))) {
                            throw new IOException("Stored snapshot bytes changed");
                        }
                        JsonNode request = protocol.parse(bytes);
                        var values = JsonNodeFactory.instance.objectNode();
                        for (String feature : MANUAL_FEATURES) {
                            JsonNode value = request.path("features").path(feature).path("value");
                            values.set(feature, value.isNumber() ? value : JsonNodeFactory.instance.nullNode());
                        }
                        return new DoctorIntakeView(row.getLong("id"), request.path("indexDate").asText(),
                                row.getString("host_sync_status"), values);
                    } catch (IOException invalid) {
                        throw new BusinessException(ErrorCode.INTERNAL_ERROR, "已保存的测试快照无法读取");
                    }
                }, subjectId, pageSize, (long) (page - 1) * pageSize);
        return new PageResult<>(items, page, pageSize, total);
    }

    Registration registerAndSync(long subjectId, JsonNode request, AppUserPrincipal principal) {
        long id = register(subjectId, request, principal);
        return new Registration(id, syncToHost(id, principal));
    }

    /**
     * Creates a new, current-model snapshot from an old snapshot's frozen request. The old row is
     * never rewritten: its clinical values, model identity and digest stay auditable. The only
     * mutation is a fresh {@code runId} so the host can register the new image independently.
     */
    Registration reRegister(long snapshotId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        var source = jdbc.query("""
                SELECT subject_id,request_json,model_json
                FROM research_table_snapshot
                WHERE id=? AND data_scope='CONSTRUCTED_VALIDATION'
                  AND (authorized_user_id=? OR ?=TRUE)
                """, (row, index) -> new Object[] {
                        row.getLong("subject_id"), row.getString("request_json"), row.getString("model_json")},
                snapshotId, principal.userId(), principal.roleCodes().contains("ADMIN")).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
        long subjectId = (Long) source[0];
        if (!access.canReadRawScores(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        ObjectNode request;
        JsonNode storedModel;
        try {
            request = (ObjectNode) protocol.parse(
                    ((String) source[1]).getBytes(StandardCharsets.UTF_8));
            storedModel = protocol.parse(((String) source[2]).getBytes(StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException invalid) {
            throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "旧快照配置不可解析");
        }
        if (storedModel.equals(modelIdentity.identity(request.path("modelKey").asText(), protocol))) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT,
                    "该快照的模型身份仍与研究宿主兼容，无需重新登记");
        }
        request.put("runId", "run-rereg-" + snapshotId + "-"
                + UUID.randomUUID().toString().substring(0, 12));
        Registration registration = registerAndSync(subjectId, request, principal);
        audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_REREGISTERED",
                "oldSnapshotId=" + snapshotId + " newSnapshotId=" + registration.snapshotId());
        return registration;
    }

    Registration registerManualAndSync(long subjectId, JsonNode features, String indexDate, String dataVersion,
            String runId, AppUserPrincipal principal) {
        long id = registerManual(subjectId, features, indexDate, dataVersion, runId, principal);
        return new Registration(id, syncToHost(id, principal));
    }

    private static final List<String> MODEL_CSV_FEATURES = List.of(
            "age_years", "education_years", "cdr_global", "adas__total13", "faq__faqtotal");
    private static final List<String> MODEL_CSV_HEADER = List.of("subjectCode", "visitDate",
            "age_years", "education_years", "cdr_global", "adas__total13", "faq__faqtotal");
    record ModelCsvRow(int row, String subjectCode, String status, Long snapshotId, String hostSyncStatus, String message) {}

    List<ModelCsvRow> modelCsv(byte[] bytes, boolean preview, AppUserPrincipal actor) {
        requireResearchRole(actor);
        List<CsvRecord> records;
        try {
            records = CsvParser.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        } catch (CharacterCodingException invalid) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "CSV 必须使用 UTF-8 编码");
        }
        if (records.size() < 2 || records.size() > 51 || !MODEL_CSV_HEADER.equals(records.getFirst().fields())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请使用七变量模型 CSV 模板，每次上传 1 至 50 条测试档案");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<ModelCsvRow> result = new ArrayList<>();
        for (CsvRecord row : records.subList(1, records.size())) {
            String code = row.field(0);
            try {
                if (row.fields().size() != MODEL_CSV_HEADER.size() || !code.matches("DEMO-[A-Za-z0-9-]{1,45}")) {
                    throw new BusinessException(ErrorCode.VALIDATION_ERROR, "需要完整字段和 DEMO 档案编号");
                }
                if (!seen.add(code)) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "每个档案只能出现一次");
                Long subjectId = jdbc.query("""
                        SELECT s.id FROM subject s WHERE s.subject_code=? AND NOT EXISTS (
                            SELECT 1 FROM research_table_snapshot r WHERE r.subject_id=s.id AND r.data_scope='CONTROLLED_RESEARCH')
                        """,
                        (rs, index) -> rs.getLong(1), code).stream().findFirst().orElse(null);
                if (subjectId == null || !access.canReadRawScores(actor, subjectId)) {
                    throw new BusinessException(ErrorCode.ACCESS_DENIED, "档案不存在或没有资料访问权限");
                }
                var registration = transaction.execute(status -> {
                    jdbc.queryForObject("SELECT id FROM subject WHERE id=? FOR UPDATE", Long.class, subjectId);
                    var request = modelCsvRequest(row, subjectId, actor);
                    if (preview) return null;
                    return jdbc.query("""
                            SELECT id,host_sync_status FROM research_table_snapshot WHERE subject_id=? AND authorized_user_id=?
                                AND request_sha256=? AND data_scope='CONSTRUCTED_VALIDATION'
                            ORDER BY id LIMIT 1
                            """, (rs, index) -> new Registration(rs.getLong(1), rs.getString(2)),
                            subjectId, actor.userId(), protocol.digest(request)).stream().findFirst()
                            .orElseGet(() -> new Registration(register(subjectId, request, actor), "PENDING"));
                });
                Long id = registration == null ? null : registration.snapshotId();
                String sync = registration == null ? null : "SYNCED".equals(registration.hostSyncStatus())
                        ? registration.hostSyncStatus() : syncToHost(registration.snapshotId(), actor);
                result.add(new ModelCsvRow(row.lineNumber(), code, preview ? "READY" : "SAVED", id, sync, null));
            } catch (BusinessException problem) {
                result.add(new ModelCsvRow(row.lineNumber(), code, "INVALID", null, null, problem.getMessage()));
            }
        }
        return result;
    }

    private ObjectNode modelCsvRequest(CsvRecord row, long subjectId, AppUserPrincipal actor) {
        Integer controlled = jdbc.queryForObject("""
                SELECT COUNT(*) FROM research_table_snapshot WHERE subject_id=? AND data_scope='CONTROLLED_RESEARCH'
                """, Integer.class, subjectId);
        if (controlled != null && controlled > 0) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "请从受控研究入口办理此档案");
        }
        var gate = archiveQuality.forSubject(subjectId);
        if (!gate.ready() || gate.visit() == null || !gate.visit().date().equals(row.field(1))) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "访视日期须与当前通过质控的最近访视一致");
        }
        String version = jdbc.queryForObject("SELECT data_version FROM subject WHERE id=?", String.class, subjectId);
        ObjectNode features = JsonNodeFactory.instance.objectNode();
        features.put("mmse", gate.visit().mmse().doubleValue());
        features.put("cdr_sb", gate.visit().cdrSb().doubleValue());
        for (int index = 0; index < MODEL_CSV_FEATURES.size(); index++) {
            var text = row.field(index + 2);
            if (!text.matches("[0-9]{1,4}(\\.[0-9]{1,6})?")) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, MODEL_CSV_FEATURES.get(index) + " 必须填写非负数值");
            }
            features.put(MODEL_CSV_FEATURES.get(index), new BigDecimal(text).doubleValue());
        }
        var request = manualRequest(row.field(0), features, gate.visit().date(), version, "run-csv-preview");
        request.put("runId", "run-csv-" + protocol.digest(request.deepCopy().put("owner", actor.userId())).substring(0, 32));
        return validateFixtureRequest(normalizedRequest(request, row.field(0)), modelIdentity.identity(),
                "七变量数值不符合模型输入要求，请核对单位和范围");
    }

    String syncToHost(long snapshotId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        return syncToHost(snapshotId, principal, false);
    }

    private String syncToHost(long snapshotId, AppUserPrincipal principal, boolean doctorIntake) {
        SyncSnapshot snapshot = jdbc.query("""
                SELECT subject_id,authorized_user_id,request_json,model_json,context_json,data_scope,
                       wire_sha256,request_sha256,input_sha256,context_sha256
                FROM research_table_snapshot WHERE id=?
                """, (result, index) -> new SyncSnapshot(result.getLong(1), result.getLong(2),
                result.getString(3), result.getString(4), result.getString(5), result.getString(6),
                result.getString(7), result.getString(8), result.getString(9), result.getString(10)),
                snapshotId).stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
        long subjectId = snapshot.subjectId();
        if ((!doctorIntake && snapshot.ownerId() != principal.userId() && !canReceiveDoctorIntake(snapshotId, principal))
                || !access.canReadRawScores(principal, subjectId)
                || snapshot.context() == null || !"CONSTRUCTED_VALIDATION".equals(snapshot.dataScope())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        try {
            byte[] requestBytes = snapshot.request().getBytes(StandardCharsets.UTF_8);
            JsonNode request = protocol.parse(requestBytes);
            JsonNode model = protocol.parse(snapshot.model().getBytes(StandardCharsets.UTF_8));
            JsonNode context = protocol.parse(snapshot.context().getBytes(StandardCharsets.UTF_8));
            if (!sha256(requestBytes).equals(snapshot.wireSha256())
                    || !protocol.digest(request).equals(snapshot.requestSha256())
                    || !protocol.digest(protocol.admissionCore(request, model)).equals(snapshot.inputSha256())
                    || !protocol.digest(context).equals(snapshot.contextSha256())) {
                throw new IllegalArgumentException("Frozen snapshot digest mismatch");
            }
            String runId = request.path("runId").asText();
            ObjectNode bundle = JsonNodeFactory.instance.objectNode();
            bundle.put("schemaVersion", "research-dynamic-snapshot-v1");
            bundle.put("runId", runId);
            bundle.set("request", request);
            bundle.set("model", model);
            bundle.set("context", context);
            bundle.put("requestSha256", snapshot.requestSha256());
            bundle.put("inputSha256", snapshot.inputSha256());
            bundle.put("contextSha256", snapshot.contextSha256());
            bundle.put("dataScope", "CONSTRUCTED_VALIDATION");
            bundle.put("snapshotId", snapshotId);
            bundle.put("subjectId", subjectId);
            byte[] bundleBytes = protocol.canonicalBytes(bundle);
            jdbc.update("UPDATE research_table_snapshot SET bundle_json=? WHERE id=?",
                    new String(bundleBytes, StandardCharsets.UTF_8), snapshotId);
            ResearchTableClient.Reply reply;
            try {
                reply = client.registerSnapshot(bundleBytes);
            } catch (BusinessException unavailable) {
                if (unavailable.errorCode() == ErrorCode.RESEARCH_UNAVAILABLE) {
                    updateSync(snapshotId, "PENDING");
                    return "PENDING";
                }
                throw unavailable;
            } catch (RuntimeException invalid) {
                updateSync(snapshotId, "FAILED");
                audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_SYNC_FAILED",
                        "snapshotId=" + snapshotId + " error=host-protocol");
                return "FAILED";
            }
            if (reply != null && reply.httpStatus() == 503) {
                updateSync(snapshotId, "PENDING");
                return "PENDING";
            }
            if (!matchesSyncReply(reply, snapshotId, runId)) {
                String hostError = reply == null ? "" : reply.body().path("errorCode").asText("");
                updateSync(snapshotId, "FAILED");
                audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_SYNC_FAILED",
                        "snapshotId=" + snapshotId + " status="
                                + (reply == null ? "unavailable" : reply.httpStatus())
                                + (hostError.isBlank() ? "" : " hostError=" + hostError));
                return "FAILED";
            }
            updateSync(snapshotId, "SYNCED");
            audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_SYNCED",
                    "snapshotId=" + snapshotId + " subjectId=" + subjectId);
            return "SYNCED";
        } catch (IOException | IllegalArgumentException invalid) {
            updateSync(snapshotId, "FAILED");
            audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_SYNC_FAILED",
                    "snapshotId=" + snapshotId + " error=frozen-snapshot");
            return "FAILED";
        }
    }

    private static boolean matchesSyncReply(ResearchTableClient.Reply reply, long snapshotId, String runId) {
        if (reply == null || reply.httpStatus() != 200) {
            return false;
        }
        JsonNode body = reply.body();
        JsonNode returnedId = body.path("snapshotId");
        return "SYNCED".equals(body.path("status").asText())
                && runId.equals(body.path("runId").asText())
                && returnedId.isIntegralNumber() && returnedId.canConvertToLong()
                && returnedId.longValue() == snapshotId;
    }

    private boolean canReceiveDoctorIntake(long snapshotId, AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("RESEARCHER")) return false;
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM research_table_snapshot s
                WHERE s.id=? AND s.doctor_handoff=TRUE
                AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.subject_id
                            AND p.user_id=? AND p.permission_type IN ('VIEW','MANAGE'))
                AND NOT EXISTS (SELECT 1 FROM research_table_task t WHERE t.snapshot_id=s.id)
                """, Integer.class, snapshotId, principal.userId());
        return count != null && count != 0;
    }

    private void updateSync(long snapshotId, String status) {
        jdbc.update("UPDATE research_table_snapshot SET host_sync_status=?,host_synced_at=? WHERE id=?",
                status, "SYNCED".equals(status) ? Timestamp.from(clock.instant()) : null, snapshotId);
    }

    private ObjectNode validateFixtureRequest(ObjectNode normalized, JsonNode model, String errorMessage) {
        try {
            protocol.validateRequest(normalized, model);
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, errorMessage);
        }
        return normalized;
    }

    /**
     * Normalize caller-supplied observations into the trusted seven-variable
     * admission form. Provenance, QC and completion are server-owned: a client may
     * supply values and dates, never a model identity or a pass/fail decision.
     */
    private ObjectNode normalizedRequest(JsonNode source, String subjectCode) {
        if (source == null || !source.isObject()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "研究请求必须为 JSON 对象");
        }
        if (!subjectCode.equals(source.path("subjectCode").asText())) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请求 subjectCode 必须与所选受试者一致");
        }
        ObjectNode request = source.deepCopy();
        JsonNode node = request.get("features");
        if (node == null || !node.isObject()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "features 必须为模型观测对象");
        }
        ObjectNode features = (ObjectNode) node;
        for (var names = features.fieldNames(); names.hasNext();) {
            String feature = names.next();
            JsonNode raw = features.get(feature);
            if (raw == null || !raw.isObject()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "缺少特征 " + feature);
            }
            ObjectNode observation = (ObjectNode) raw;
            boolean missing = !observation.has("value") || observation.get("value").isNull();
            boolean demographic = feature.equals("age_years") || feature.equals("education_years");
            boolean mri = feature.startsWith("mri_");
            boolean apoe = feature.equals("apoe4_count");
            observation.put("unit", demographic ? "years" : apoe ? "count" : mri ? "mm3" : "score");
            observation.put("sourceRef", "CONSTRUCTED-SRC-" + feature);
            observation.put("evidenceRef", "EV-" + feature);
            if (missing) {
                observation.putNull("value");
                observation.putNull("measuredDate");
                observation.putNull("availableDate");
                observation.put("dateBasis", "UNKNOWN");
                observation.putNull("scanId");
                observation.put("qc", "UNKNOWN");
                observation.put("completion", "INCOMPLETE");
                observation.put("missingReason", "NOT_COLLECTED");
            } else {
                observation.put("qc", demographic ? "NOT_APPLICABLE" : "PASS");
                observation.put("completion", demographic || apoe || mri ? "NOT_APPLICABLE" : "COMPLETE");
                observation.putNull("missingReason");
                if (!observation.hasNonNull("dateBasis")) {
                    observation.put("dateBasis", "MEASUREMENT_DATE");
                }
            }
        }
        return request;
    }

    private long registerManual(long subjectId, JsonNode features, String indexDate, String dataVersion,
            String runId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        if (!access.canReadRawScores(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        String subjectCode = jdbc.query("SELECT subject_code FROM subject WHERE id=?", (row, index) -> row.getString(1),
                subjectId).stream().findFirst().orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
        String date = indexDate == null || indexDate.isBlank() ? LocalDate.now(clock).toString() : indexDate;
        try {
            LocalDate.parse(date);
        } catch (DateTimeParseException invalid) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "indexDate 须为 YYYY-MM-DD");
        }
        String version = dataVersion == null || dataVersion.isBlank()
                ? "manual-snapshot-" + date
                : dataVersion;
        String run = runId == null || runId.isBlank()
                ? "run-manual-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                : runId;
        if (!run.matches("^run-[A-Za-z0-9][A-Za-z0-9-]{0,63}$")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "runId 须匹配 run-* 格式");
        }
        ObjectNode request = manualRequest(subjectCode, features, date, version, run);
        return register(subjectId, request, principal);
    }

    private ObjectNode manualRequest(String subjectCode, JsonNode features, String date,
            String dataVersion, String runId) {
        ObjectNode request = JsonNodeFactory.instance.objectNode();
        request.put("contractVersion", "research-table-agent-v1");
        request.put("runId", runId);
        request.put("modelKey", MODEL_KEY);
        request.put("subjectCode", subjectCode);
        request.put("dataVersion", dataVersion);
        request.put("indexDate", date);
        request.put("availabilityPolicy", "RETROSPECTIVE_SNAPSHOT");
        request.put("predictionWindowMonths", 24);
        ObjectNode observations = JsonNodeFactory.instance.objectNode();
        for (String feature : MANUAL_FEATURES) {
            JsonNode value = features.path(feature);
            if (!value.isNull() && !value.isNumber()) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, feature + " 须为数字或 null");
            }
            observations.set(feature, manualObservation(feature, value, date));
        }
        request.set("features", observations);
        return request;
    }

    private ObjectNode manualObservation(String feature, JsonNode value, String date) {
        ObjectNode observation = JsonNodeFactory.instance.objectNode();
        boolean missing = value.isNull() || value.isMissingNode();
        boolean demographic = feature.equals("age_years") || feature.equals("education_years");
        if (missing) {
            observation.putNull("value");
            observation.put("qc", "UNKNOWN");
            observation.put("completion", "INCOMPLETE");
            observation.put("missingReason", "NOT_COLLECTED");
            observation.putNull("measuredDate");
            observation.putNull("availableDate");
            observation.put("dateBasis", "UNKNOWN");
        } else {
            observation.set("value", value);
            observation.put("qc", demographic ? "NOT_APPLICABLE" : "PASS");
            observation.put("completion", demographic ? "NOT_APPLICABLE" : "COMPLETE");
            observation.putNull("missingReason");
            observation.put("measuredDate", date);
            observation.put("availableDate", date);
            observation.put("dateBasis", "MEASUREMENT_DATE");
        }
        observation.put("unit", demographic ? "years" : "score");
        observation.put("sourceRef", "CONSTRUCTED-SRC-" + feature);
        observation.putNull("scanId");
        observation.put("evidenceRef", "EV-" + feature);
        return observation;
    }

    List<SnapshotOption> snapshots(long subjectId, AppUserPrincipal principal) {
        requireResearchRole(principal);
        if (!access.canView(principal, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return jdbc.query("""
                SELECT s.id,s.request_json,s.model_json,s.host_sync_status,s.data_scope,t.id AS task_id
                FROM research_table_snapshot s LEFT JOIN research_table_task t ON t.snapshot_id=s.id
                WHERE s.subject_id=? AND (
                  s.authorized_user_id=?
                  OR (? AND s.doctor_handoff=TRUE AND t.id IS NULL AND EXISTS (
                    SELECT 1 FROM subject_permission p WHERE p.subject_id=s.subject_id
                    AND p.user_id=? AND p.permission_type IN ('VIEW','MANAGE')))
                  OR (? AND EXISTS (
                    SELECT 1 FROM validation_cohort_enrollment vge
                    JOIN research_project vp ON vp.project_code=vge.project_code
                    JOIN research_project_member vm ON vm.project_code=vge.project_code
                      AND vm.user_id=vge.researcher_id AND vm.active=TRUE
                    JOIN patient_consent_record vc ON vc.subject_id=vge.subject_id AND vc.research_use=TRUE
                      AND vc.id=(SELECT latest.id FROM patient_consent_record latest
                                WHERE latest.subject_id=vge.subject_id
                                ORDER BY latest.recorded_at DESC, latest.id DESC LIMIT 1)
                    WHERE vge.subject_id=s.subject_id AND vge.researcher_id=?
                      AND vge.review_status='APPROVED' AND vp.status='ACTIVE'
                      AND vp.approval_expires_at IS NOT NULL
                      AND vp.approval_expires_at >= CURRENT_DATE))
                )
                AND (s.data_scope='CONSTRUCTED_VALIDATION' OR (? AND s.data_scope='CONTROLLED_RESEARCH'))
                ORDER BY s.id
                """, (row, index) -> {
                    try {
                        JsonNode request = protocol.parse(row.getString("request_json").getBytes(StandardCharsets.UTF_8));
                        String modelKey = request.path("modelKey").asText();
                        boolean compatible;
                        try {
                            JsonNode storedModel = protocol.parse(
                                    row.getString("model_json").getBytes(StandardCharsets.UTF_8));
                            compatible = "CONTROLLED_RESEARCH".equals(row.getString("data_scope"))
                                    ? "SYNCED".equals(row.getString("host_sync_status"))
                                    : storedModel.equals(modelIdentity.identity(modelKey, protocol));
                        } catch (IOException | IllegalArgumentException invalid) {
                            compatible = false;
                        }
                        return new SnapshotOption(row.getLong("id"), row.getObject("task_id", Long.class),
                                row.getString("host_sync_status"), compatible,
                                compatible ? null : "当前宿主未配置该模型版本或软件锁，请重新登记",
                                modelKey, row.getString("data_scope"));
                    } catch (IOException | IllegalArgumentException invalid) {
                        throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "冻结研究快照配置无效");
                    }
                }, subjectId, principal.userId(), principal.roleCodes().contains("RESEARCHER"), principal.userId(),
                principal.roleCodes().contains("RESEARCHER"), principal.userId(),
                controlledAdmissionEnabled).stream().filter(java.util.Objects::nonNull).toList();
    }

    Snapshot forGraph(long snapshotId, long subjectId, AppUserPrincipal principal) {
        return jdbc.query("SELECT * FROM research_table_snapshot WHERE id=? AND subject_id=?",
                        (row, index) -> readSnapshot(row, principal), snapshotId, subjectId).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    // The task reservation transaction acquires the actor and optional archive locks first.
    Snapshot lockForSubmission(long snapshotId, Long subjectId, AppUserPrincipal principal, boolean doctorFixture) {
        return jdbc.query("SELECT * FROM research_table_snapshot WHERE id=? FOR UPDATE",
                (row, index) -> {
                    if (doctorFixture && (!row.getBoolean("doctor_handoff")
                            || !"CONSTRUCTED_VALIDATION".equals(row.getString("data_scope")))) {
                        throw new BusinessException(ErrorCode.ACCESS_DENIED);
                    }
                    Snapshot frozen = readSnapshot(row, principal);
                    if (subjectId != null && subjectId != row.getLong("subject_id")) {
                        throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "该快照不属于当前选中的受试者");
                    }
                    if (doctorFixture && (!access.hasExplicitManageGrant(principal.userId(), subjectId)
                            || !isCurrentDoctorFixture(subjectId, frozen))) {
                        throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "请用当前访视重新质控并保存匹配资料");
                    }
                    return frozen;
                }, snapshotId).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    Snapshot forRetry(long snapshotId, AppUserPrincipal principal) {
        return jdbc.query("SELECT * FROM research_table_snapshot WHERE id=?",
                (row, index) -> readSnapshot(row, principal), snapshotId).stream().findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    private boolean isCurrentDoctorFixture(long subjectId, Snapshot snapshot) {
        var wire = fixtureIdentity(subjectId, true);
        return wire != null && wire.subjectCode().equals(snapshot.request().path("subjectCode").textValue())
                && wire.dataVersion().equals(snapshot.request().path("dataVersion").textValue())
                && archiveQuality.forSubject(subjectId).matchesVisit(snapshot.request())
                && jdbc.queryForObject("SELECT COUNT(*) FROM research_table_snapshot"
                        + " WHERE subject_id=? AND data_scope='CONTROLLED_RESEARCH'", Long.class, subjectId) == 0;
    }

    boolean isCareFixture(JsonNode request) {
        return syntheticCare.enabled() && request.path("runId").asText().startsWith("run-care-");
    }

    private Snapshot readSnapshot(ResultSet row, AppUserPrincipal principal) throws SQLException {
        long subject = row.getLong("subject_id");
        long owner = row.getLong("authorized_user_id");
        boolean careHandoff = syntheticCare.enabled() && row.getBoolean("doctor_handoff")
                && principal.roleCodes().contains("DOCTOR") && access.hasExplicitManageGrant(principal.userId(), subject)
                && jdbc.queryForObject("SELECT COUNT(*) FROM subject WHERE id=? AND data_version LIKE 'care-%'", Long.class, subject) == 1;
        if (!access.canReadRawScores(principal, subject)
                || (owner != principal.userId() && !careHandoff && !canReceiveDoctorIntake(row.getLong("id"), principal))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        String dataScope = row.getString("data_scope");
        if (!"CONSTRUCTED_VALIDATION".equals(dataScope)
                && !(controlledAdmissionEnabled && "CONTROLLED_RESEARCH".equals(dataScope))) {
            throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "当前宿主未启用此快照数据范围");
        }
        try {
            byte[] bytes = row.getString("request_json").getBytes(StandardCharsets.UTF_8);
            if (!sha256(bytes).equals(digestColumn(row, "wire_sha256"))) {
                throw new IllegalArgumentException("Frozen snapshot bytes changed");
            }
            JsonNode request = protocol.parse(bytes);
            JsonNode model = protocol.parse(row.getString("model_json").getBytes(StandardCharsets.UTF_8));
            protocol.validateRequest(request, model);
            if (!testFixturesEnabled && !MODEL_KEY.equals(request.path("modelKey").asText())
                    && !model.equals(modelIdentity.identity(request.path("modelKey").asText(), protocol))) {
                throw new IllegalArgumentException("Expected the registered trained model");
            }
            var binding = new ControlledResearchCompletion.Binding(row.getLong("id"), subject,
                    request.path("runId").textValue(),
                    digestColumn(row, "request_sha256"), digestColumn(row, "input_sha256"),
                    digestColumn(row, "context_sha256"));
            return new Snapshot(bytes, request, model, dataScope, binding);
        } catch (IOException | RuntimeException invalid) {
            throw new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "冻结研究快照配置无效");
        }
    }

    MigrationResult migrateLegacySnapshots(AppUserPrincipal principal) {
        requireAdmin(principal);
        List<Long> ids = jdbc.queryForList("""
                SELECT s.id FROM research_table_snapshot s
                WHERE (s.context_json IS NULL OR s.context_sha256 IS NULL)
                  AND s.data_scope='CONSTRUCTED_VALIDATION'
                  AND NOT EXISTS (SELECT 1 FROM research_table_task t WHERE t.snapshot_id=s.id)
                ORDER BY s.id
                """, Long.class);
        List<Long> referenced = jdbc.queryForList("""
                SELECT DISTINCT s.id FROM research_table_snapshot s
                JOIN research_table_task t ON t.snapshot_id=s.id
                WHERE (s.context_json IS NULL OR s.context_sha256 IS NULL)
                  AND s.data_scope='CONSTRUCTED_VALIDATION'
                ORDER BY s.id
                """, Long.class);
        int migrated = 0;
        List<Long> failed = new ArrayList<>();
        List<Long> skipped = new ArrayList<>();
        for (Long id : referenced) {
            // Referenced snapshots must stay byte-identical: their task results are bound to
            // the stored request/input/context digests. Rebuild a new snapshot instead.
            jdbc.update("UPDATE research_table_snapshot SET host_sync_status='MIGRATION_SKIPPED' WHERE id=?", id);
            audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_MIGRATION_SKIPPED",
                    "snapshotId=" + id);
            skipped.add(id);
        }
        for (Long id : ids) {
            try {
                String requestText = jdbc.queryForObject(
                        "SELECT request_json FROM research_table_snapshot WHERE id=?", String.class, id);
                String subjectCode = jdbc.queryForObject("""
                        SELECT sub.subject_code
                        FROM research_table_snapshot s
                        JOIN subject sub ON sub.id=s.subject_id
                        WHERE s.id=?
                        """, String.class, id);
                JsonNode raw = protocol.parse(requestText.getBytes(StandardCharsets.UTF_8));
                JsonNode request = normalizedRequest(raw, subjectCode);
                ObjectNode model = modelIdentity.identity();
                protocol.validateRequest(request, model);
                byte[] requestBytes = protocol.canonicalBytes(request);
                JsonNode context = protocol.registrationContext(request, model);
                jdbc.update("""
                        UPDATE research_table_snapshot
                        SET request_json=?,wire_sha256=?,request_sha256=?,model_json=?,context_json=?,
                            context_sha256=?,input_sha256=?,host_sync_status='PENDING',
                            bundle_json=NULL,host_synced_at=NULL
                        WHERE id=?
                        """, new String(requestBytes, StandardCharsets.UTF_8), protocol.digest(request),
                        protocol.digest(request), model.toString(),
                        context.toString(), protocol.digest(context),
                        protocol.digest(protocol.admissionCore(request, model)), id);
                audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_MIGRATED",
                        "snapshotId=" + id);
                migrated++;
            } catch (Exception error) {
                jdbc.update("UPDATE research_table_snapshot SET host_sync_status='MIGRATION_FAILED' WHERE id=?",
                        id);
                audit.recordQuietly(principal.userId(), "RESEARCH_TABLE_SNAPSHOT_MIGRATION_FAILED",
                        "snapshotId=" + id);
                failed.add(id);
            }
        }
        return new MigrationResult(migrated, failed.size(), skipped.size(), failed, skipped);
    }

    private static void requireAdmin(AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    static void requireResearchRole(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT") || (!principal.roleCodes().contains("ADMIN")
                && !principal.roleCodes().contains("RESEARCHER"))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private static String digestColumn(ResultSet row, String column) throws SQLException {
        String digest = row.getString(column);
        if (!digest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid snapshot digest");
        }
        return digest;
    }

}
