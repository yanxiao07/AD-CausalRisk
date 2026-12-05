package com.adcausalrisk.backend.subject;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.dto.FeatureCorrectionRequest;
import com.adcausalrisk.backend.subject.dto.FeatureResultView;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Types;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Append-only correction versions for structured features / observations. */
@Service
public class FeatureCorrectionService {
    private static final Set<String> NAMES =
            Set.of("APOE_E4_COUNT", "MRI_HIPPOCAMPUS_L", "MRI_HIPPOCAMPUS_R");

    private final JdbcTemplate jdbc;
    private final SubjectAccessPolicy access;
    private final SubjectRepository subjects;
    private final AuditService audit;

    public FeatureCorrectionService(
            JdbcTemplate jdbc,
            SubjectAccessPolicy access,
            SubjectRepository subjects,
            AuditService audit) {
        this.jdbc = jdbc;
        this.access = access;
        this.subjects = subjects;
        this.audit = audit;
    }

    @Transactional
    public FeatureResultView correctFeature(
            long subjectId, long featureId, FeatureCorrectionRequest request, AppUserPrincipal actor) {
        if (!access.canManage(actor, subjectId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "无权更正该档案的特征");
        }
        if (!subjects.existsById(subjectId)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "档案不存在");
        }
        String reason = request.reason() == null ? "" : request.reason().trim();
        if (reason.isEmpty() || reason.length() > 500) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "更正原因必填且不超过 500 字");
        }
        List<Map<String, Object>> rows =
                jdbc.queryForList(
                        "SELECT id,feature_name,feature_value,recorded_at,unit,version_no "
                                + "FROM subject_feature WHERE id=? AND subject_id=? AND is_current=TRUE "
                                + "FOR UPDATE",
                        featureId,
                        subjectId);
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "当前特征记录不存在或已被更正");
        }
        Map<String, Object> old = rows.get(0);
        String name = String.valueOf(old.get("feature_name"));
        BigDecimal value =
                request.featureValue() == null
                        ? (BigDecimal) old.get("feature_value")
                        : request.featureValue();
        String unit = request.unit() == null || request.unit().isBlank()
                ? String.valueOf(old.get("unit"))
                : request.unit().trim();
        LocalDate recordedAt =
                request.recordedAt() == null || request.recordedAt().isBlank()
                        ? ((Date) old.get("recorded_at")).toLocalDate()
                        : parseDate(request.recordedAt());
        validate(name, unit, value);
        int version = ((Number) old.get("version_no")).intValue() + 1;

        jdbc.update("UPDATE subject_feature SET is_current=FALSE WHERE id=?", featureId);
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(
                connection -> {
                    PreparedStatement statement =
                            connection.prepareStatement(
                                    "INSERT INTO subject_feature"
                                            + " (subject_id,feature_name,feature_value,recorded_at,unit,"
                                            + "version_no,is_current,replaces_id,correction_reason,"
                                            + "corrected_by,corrected_at)"
                                            + " VALUES (?,?,?,?,?,?,TRUE,?,?,?,CURRENT_TIMESTAMP)",
                                    new String[] {"id"});
                    statement.setLong(1, subjectId);
                    statement.setString(2, name);
                    if (value == null) statement.setNull(3, Types.DECIMAL);
                    else statement.setBigDecimal(3, value);
                    statement.setDate(4, Date.valueOf(recordedAt));
                    statement.setString(5, unit);
                    statement.setInt(6, version);
                    statement.setLong(7, featureId);
                    statement.setString(8, reason);
                    statement.setLong(9, actor.userId());
                    return statement;
                },
                keys);
        Number id = keys.getKey();
        if (id == null) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "更正写入未返回主键");
        String dataVersion = InputVersions.advance(jdbc, subjectId);
        jdbc.update(
                "UPDATE subject_feature SET data_version=?,source='correction' WHERE id=?",
                dataVersion,
                id.longValue());
        audit.recordQuietly(
                actor.userId(),
                "DATA_FEATURE_CORRECTED",
                "subjectId=" + subjectId + " oldFeatureId=" + featureId + " newFeatureId=" + id);
        return new FeatureResultView(
                id.longValue(),
                subjectId,
                name,
                value == null ? null : value.doubleValue(),
                recordedAt,
                unit);
    }

    /** Observation ids are feature ids in the current model; the alias keeps the UI wording. */
    @Transactional
    public FeatureResultView correctObservation(
            long subjectId, long observationId, FeatureCorrectionRequest request, AppUserPrincipal actor) {
        return correctFeature(subjectId, observationId, request, actor);
    }

    private static LocalDate parseDate(String value) {
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException invalid) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "recordedAt 不是有效日期");
        }
    }

    private static void validate(String name, String unit, BigDecimal value) {
        if (!NAMES.contains(name)) throw new BusinessException(ErrorCode.VALIDATION_ERROR, "特征名称不支持");
        boolean apoe = "APOE_E4_COUNT".equals(name);
        String expected = apoe ? "count" : "normalized";
        if (!expected.equals(unit)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, name + " 的 unit 必须是 " + expected);
        }
        if (value == null) return;
        if (apoe) {
            if (value.stripTrailingZeros().scale() > 0) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "APOE_E4_COUNT 必须是整数");
            }
            if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(BigDecimal.valueOf(2)) > 0) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "APOE_E4_COUNT 必须在 0-2 之间");
            }
            return;
        }
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.compareTo(BigDecimal.ONE) > 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, name + " 必须在 0-1 之间");
        }
    }
}
