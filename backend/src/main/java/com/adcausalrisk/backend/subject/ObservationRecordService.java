package com.adcausalrisk.backend.subject;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;

/** Independent, append-only clinical observation versions (V50). */
@Service
public class ObservationRecordService {
    public record CreateRequest(
            String name, String value, String unit, String observedAt, String source, String missingReason) {}

    public record CorrectRequest(
            String value, String unit, String observedAt, String missingReason, String reason) {}

    public record View(
            long id, long subjectId, String name, String value, String unit, LocalDate observedAt,
            String source, String missingReason, int version, boolean current) {}

    private final JdbcTemplate jdbc;
    private final SubjectAccessPolicy access;
    private final SubjectRepository subjects;
    private final AuditService audit;

    public ObservationRecordService(
            JdbcTemplate jdbc, SubjectAccessPolicy access, SubjectRepository subjects, AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.subjects = subjects;
        this.audit = audit;
    }

    public List<View> current(long subjectId, AppUserPrincipal actor) {
        if (!access.canReadRawScores(actor, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "无权读取该档案的观察项");
        }
        return jdbc.query(
                "SELECT id,subject_id,observation_name,observation_value,unit,observed_at,source,"
                        + "missing_reason,version_no,is_current FROM subject_observation "
                        + "WHERE subject_id=? AND is_current=TRUE ORDER BY observed_at DESC,id DESC",
                (row, index) -> map(row), subjectId);
    }

    @Transactional
    public View create(long subjectId, CreateRequest request, AppUserPrincipal actor) {
        requireManage(subjectId, actor);
        String name = requiredName(request.name());
        LocalDate observedAt = parseDate(request.observedAt());
        String dataVersion = InputVersions.advance(jdbc, subjectId);
        long id = insert(subjectId, name, request.value(), request.unit(), observedAt, request.source(),
                request.missingReason(), 1, null, null, null, dataVersion);
        audit.recordQuietly(actor.userId(), "DATA_OBSERVATION_CREATED",
                "subjectId=" + subjectId + " observationId=" + id);
        return find(subjectId, id);
    }

    @Transactional
    public View correct(long subjectId, long observationId, CorrectRequest request, AppUserPrincipal actor) {
        requireManage(subjectId, actor);
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.isEmpty() || reason.length() > 500) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "更正原因必填且不超过 500 字");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id,observation_name,observation_value,unit,observed_at,source,missing_reason,version_no "
                        + "FROM subject_observation WHERE id=? AND subject_id=? AND is_current=TRUE FOR UPDATE",
                observationId, subjectId);
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "当前观察项不存在或已被更正");
        }
        Map<String, Object> old = rows.get(0);
        String name = String.valueOf(old.get("observation_name"));
        String value = request.value() == null ? string(old.get("observation_value")) : request.value();
        String unit = request.unit() == null || request.unit().isBlank() ? string(old.get("unit")) : request.unit();
        LocalDate observedAt = request.observedAt() == null || request.observedAt().isBlank()
                ? ((Date) old.get("observed_at")).toLocalDate() : parseDate(request.observedAt());
        String missingReason = request.missingReason() == null
                ? string(old.get("missing_reason")) : request.missingReason();
        int nextVersion = ((Number) old.get("version_no")).intValue() + 1;
        String dataVersion = InputVersions.advance(jdbc, subjectId);
        jdbc.update("UPDATE subject_observation SET is_current=FALSE WHERE id=?", observationId);
        long newId = insert(subjectId, name, value, unit, observedAt, string(old.get("source")),
                missingReason, nextVersion, observationId, reason, actor.userId(), dataVersion);
        audit.recordQuietly(actor.userId(), "DATA_OBSERVATION_CORRECTED",
                "subjectId=" + subjectId + " oldObservationId=" + observationId + " newObservationId=" + newId);
        return find(subjectId, newId);
    }

    private long insert(long subjectId, String name, String value, String unit, LocalDate observedAt,
            String source, String missingReason, int version, Long replacesId, String reason, Long actor,
            String dataVersion) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO subject_observation(subject_id,observation_name,observation_value,unit,"
                            + "observed_at,source,missing_reason,data_version,version_no,is_current,"
                            + "replaces_id,correction_reason,corrected_by,corrected_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,TRUE,?,?,?,"
                            + (reason == null ? "NULL" : "CURRENT_TIMESTAMP") + ")",
                    new String[] {"id"});
            statement.setLong(1, subjectId);
            statement.setString(2, name);
            setString(statement, 3, value);
            setString(statement, 4, unit);
            statement.setDate(5, Date.valueOf(observedAt));
            setString(statement, 6, source);
            setString(statement, 7, missingReason);
            setString(statement, 8, dataVersion);
            statement.setInt(9, version);
            if (replacesId == null) statement.setNull(10, Types.BIGINT);
            else statement.setLong(10, replacesId);
            setString(statement, 11, reason);
            if (actor == null) statement.setNull(12, Types.BIGINT);
            else statement.setLong(12, actor);
            return statement;
        }, keys);
        Number id = keys.getKey();
        if (id == null) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "观察项写入未返回主键");
        return id.longValue();
    }

    private View find(long subjectId, long id) {
        return jdbc.queryForObject(
                "SELECT id,subject_id,observation_name,observation_value,unit,observed_at,source,"
                        + "missing_reason,version_no,is_current FROM subject_observation WHERE id=? AND subject_id=?",
                (row, index) -> map(row), id, subjectId);
    }

    private static View map(java.sql.ResultSet row) throws java.sql.SQLException {
        Date observed = row.getDate("observed_at");
        return new View(row.getLong("id"), row.getLong("subject_id"),
                row.getString("observation_name"), row.getString("observation_value"),
                row.getString("unit"), observed == null ? null : observed.toLocalDate(),
                row.getString("source"), row.getString("missing_reason"),
                row.getInt("version_no"), row.getBoolean("is_current"));
    }

    private void requireManage(long subjectId, AppUserPrincipal actor) {
        if (!access.canManage(actor, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "无权修改该档案的观察项");
        }
        if (!subjects.existsById(subjectId)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "档案不存在");
        }
    }

    private static String requiredName(String value) {
        String name = value == null ? "" : value.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "观察项名称必填且不超过 100 字");
        }
        return name;
    }

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value == null ? "" : value.trim());
        } catch (DateTimeParseException error) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "观察日期格式应为 yyyy-MM-dd");
        }
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static void setString(PreparedStatement statement, int index, String value)
            throws java.sql.SQLException {
        if (value == null) statement.setNull(index, Types.VARCHAR);
        else statement.setString(index, value);
    }
}
