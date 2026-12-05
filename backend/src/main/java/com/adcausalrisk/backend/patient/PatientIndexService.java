package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Patient master index and reversible multi-archive merges. */
@Service
public class PatientIndexService {

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final Clock clock;

    public PatientIndexService(JdbcTemplate jdbc, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    public record SubjectRow(
            long subjectId,
            String subjectCode,
            String alias,
            String status,
            Long patientId,
            String patientCode) {}

    public record PatientRow(
            long patientId,
            String patientCode,
            String displayName,
            String status,
            long subjectCount,
            Instant createdAt) {}

    public record MergeRequest(List<Long> subjectIds, String displayName, String reason) {}

    public record MergeResult(
            long patientId,
            String patientCode,
            String displayName,
            long mergeId,
            List<Long> subjectIds) {}

    public record MergeMember(long subjectId, String subjectCode, Long previousPatientId) {}

    public record MergeOperation(
            long mergeId,
            long patientId,
            String patientCode,
            String reason,
            String operator,
            Instant createdAt,
            Instant rolledBackAt,
            String rollbackReason,
            List<MergeMember> members) {}

    public List<SubjectRow> subjects(AppUserPrincipal user) {
        requireAdmin(user);
        return jdbc.query(
                "SELECT s.id,s.subject_code,s.alias,s.status,s.patient_id,p.patient_code"
                        + " FROM subject s LEFT JOIN patient p ON p.id=s.patient_id"
                        + " ORDER BY s.created_at DESC,s.id DESC",
                (rs, n) -> new SubjectRow(
                        rs.getLong("id"),
                        rs.getString("subject_code"),
                        rs.getString("alias"),
                        rs.getString("status"),
                        rs.getObject("patient_id", Long.class),
                        rs.getString("patient_code")));
    }

    public List<PatientRow> patients(AppUserPrincipal user) {
        requireAdmin(user);
        return jdbc.query(
                "SELECT p.id,p.patient_code,p.display_name,p.status,p.created_at,"
                        + " COUNT(s.id) subject_count"
                        + " FROM patient p LEFT JOIN subject s ON s.patient_id=p.id"
                        + " GROUP BY p.id,p.patient_code,p.display_name,p.status,p.created_at"
                        + " ORDER BY p.created_at DESC,p.id DESC",
                (rs, n) -> new PatientRow(
                        rs.getLong("id"),
                        rs.getString("patient_code"),
                        rs.getString("display_name"),
                        rs.getString("status"),
                        rs.getLong("subject_count"),
                        instant(rs.getTimestamp("created_at"))));
    }

    @Transactional
    public MergeResult merge(AppUserPrincipal user, MergeRequest request) {
        requireAdmin(user);
        List<Long> subjectIds = request == null ? null : request.subjectIds();
        if (subjectIds == null || subjectIds.size() < 2) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "至少选择两个档案进行合并");
        }
        List<Long> distinct = subjectIds.stream().distinct().toList();
        if (distinct.size() < 2) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "合并档案不能重复");
        }
        String displayName = trim(request.displayName());
        if (displayName.isEmpty()) displayName = "合并患者";
        if (displayName.length() > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "患者显示名不能超过 100 字");
        }
        final String resolvedDisplayName = displayName;
        String reason = trim(request.reason());
        if (reason.length() < 2 || reason.length() > 500) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请填写 2–500 字合并原因");
        }
        List<Long[]> rows = jdbc.query(
                "SELECT id,patient_id FROM subject WHERE id IN (" + placeholders(distinct.size()) + ")",
                (rs, n) -> new Long[] {rs.getLong("id"), rs.getObject("patient_id", Long.class)},
                distinct.toArray());
        if (rows.size() != distinct.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "存在不存在的档案");
        }

        String patientCode = "PAT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Instant now = Instant.now(clock);
        KeyHolder patientKey = new GeneratedKeyHolder();
        jdbc.update(
                con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO patient(patient_code,display_name,status,created_by,created_at,updated_at)"
                                    + " VALUES(?,?,'ACTIVE',?,?,?)",
                            Statement.RETURN_GENERATED_KEYS);
                    ps.setString(1, patientCode);
                    ps.setString(2, resolvedDisplayName);
                    ps.setLong(3, user.userId());
                    ps.setTimestamp(4, Timestamp.from(now));
                    ps.setTimestamp(5, Timestamp.from(now));
                    return ps;
                },
                patientKey);
        long patientId = patientKey.getKey().longValue();

        KeyHolder mergeKey = new GeneratedKeyHolder();
        jdbc.update(
                con -> {
                    PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO patient_merge_operation(patient_id,reason,operator_id,created_at)"
                                    + " VALUES(?,?,?,?)",
                            Statement.RETURN_GENERATED_KEYS);
                    ps.setLong(1, patientId);
                    ps.setString(2, reason);
                    ps.setLong(3, user.userId());
                    ps.setTimestamp(4, Timestamp.from(now));
                    return ps;
                },
                mergeKey);
        long mergeId = mergeKey.getKey().longValue();

        for (Long[] row : rows) {
            jdbc.update(
                    "INSERT INTO patient_merge_member(merge_id,subject_id,previous_patient_id) VALUES(?,?,?)",
                    mergeId,
                    row[0],
                    row[1]);
            jdbc.update("UPDATE subject SET patient_id=? WHERE id=?", patientId, row[0]);
        }
        audit.recordQuietly(
                user.userId(),
                "PATIENT_ARCHIVES_MERGED",
                "mergeId=" + mergeId + " patientId=" + patientId + " subjects=" + distinct.size());
        return new MergeResult(patientId, patientCode, displayName, mergeId, distinct);
    }

    @Transactional
    public void rollback(AppUserPrincipal user, long patientId, String reason) {
        requireAdmin(user);
        String rollbackReason = trim(reason);
        if (rollbackReason.length() < 2 || rollbackReason.length() > 500) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请填写 2–500 字回滚原因");
        }
        List<Long> mergeIds = jdbc.queryForList(
                "SELECT id FROM patient_merge_operation"
                        + " WHERE patient_id=? AND rolled_back_at IS NULL"
                        + " ORDER BY created_at DESC,id DESC LIMIT 1",
                Long.class,
                patientId);
        if (mergeIds.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "没有可回滚的合并记录");
        }
        long mergeId = mergeIds.get(0);
        Instant now = Instant.now(clock);
        jdbc.update(
                "UPDATE patient_merge_operation SET rolled_back_at=?,rolled_back_by=?,rollback_reason=?"
                        + " WHERE id=? AND rolled_back_at IS NULL",
                Timestamp.from(now),
                user.userId(),
                rollbackReason,
                mergeId);
        List<MergeMember> members = jdbc.query(
                "SELECT m.subject_id,s.subject_code,m.previous_patient_id"
                        + " FROM patient_merge_member m JOIN subject s ON s.id=m.subject_id"
                        + " WHERE m.merge_id=?",
                (rs, n) -> new MergeMember(
                        rs.getLong("subject_id"),
                        rs.getString("subject_code"),
                        rs.getObject("previous_patient_id", Long.class)),
                mergeId);
        for (MergeMember member : members) {
            jdbc.update(
                    "UPDATE subject SET patient_id=? WHERE id=?",
                    member.previousPatientId(),
                    member.subjectId());
        }
        jdbc.update("UPDATE patient SET status='MERGED',updated_at=? WHERE id=?", Timestamp.from(now), patientId);
        audit.recordQuietly(
                user.userId(),
                "PATIENT_ARCHIVES_MERGE_ROLLED_BACK",
                "mergeId=" + mergeId + " patientId=" + patientId);
    }

    public List<MergeOperation> operations(AppUserPrincipal user) {
        requireAdmin(user);
        return jdbc.query(
                "SELECT m.id,m.patient_id,p.patient_code,m.reason,u.username,m.created_at,"
                        + " m.rolled_back_at,m.rollback_reason"
                        + " FROM patient_merge_operation m"
                        + " JOIN patient p ON p.id=m.patient_id"
                        + " JOIN sys_user u ON u.id=m.operator_id"
                        + " ORDER BY m.created_at DESC,m.id DESC",
                (rs, n) -> new MergeOperation(
                        rs.getLong("id"),
                        rs.getLong("patient_id"),
                        rs.getString("patient_code"),
                        rs.getString("reason"),
                        rs.getString("username"),
                        instant(rs.getTimestamp("created_at")),
                        rs.getTimestamp("rolled_back_at") == null
                                ? null
                                : instant(rs.getTimestamp("rolled_back_at")),
                        rs.getString("rollback_reason"),
                        jdbc.query(
                                "SELECT m.subject_id,s.subject_code,m.previous_patient_id"
                                        + " FROM patient_merge_member m JOIN subject s ON s.id=m.subject_id"
                                        + " WHERE m.merge_id=? ORDER BY m.subject_id",
                                (r2, n2) -> new MergeMember(
                                        r2.getLong("subject_id"),
                                        r2.getString("subject_code"),
                                        r2.getObject("previous_patient_id", Long.class)),
                                rs.getLong("id"))));
    }

    private void requireAdmin(AppUserPrincipal user) {
        if (user == null || !user.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅管理员可维护患者主索引");
        }
    }

    private static String placeholders(int size) {
        return String.join(",", java.util.Collections.nCopies(size, "?"));
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
