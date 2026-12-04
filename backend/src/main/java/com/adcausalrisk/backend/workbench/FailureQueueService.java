package com.adcausalrisk.backend.workbench;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Cross-table failure queue for the doctor workbench.
 *
 * <p>The old rule channel and the research channel use separate task tables. Keeping a
 * single read model here makes the workbench count and the drill-down page use the same
 * visibility and ordering rules.
 */
@Service
public class FailureQueueService {

    private static final int MAX_PAGE_SIZE = 100;

    private final JdbcTemplate jdbc;

    public FailureQueueService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Item(
            String type,
            long taskId,
            long subjectId,
            String subjectCode,
            String alias,
            String status,
            String errorCode,
            String errorMessage,
            Instant occurredAt,
            String target) {}

    public record FailureQueue(long total, int page, int pageSize, List<Item> items) {}

    public FailureQueue load(AppUserPrincipal user, String type, String status, int requestedPage, int requestedPageSize) {
        requireDoctor(user);
        String normalizedType = normalizeType(type);
        String normalizedStatus = normalizeStatus(status);
        int page = Math.max(1, requestedPage);
        int pageSize = Math.max(1, Math.min(MAX_PAGE_SIZE, requestedPageSize <= 0 ? 20 : requestedPageSize));

        String base = """
                SELECT 'LEGACY' AS task_type, t.id AS task_id, t.subject_id, s.subject_code, s.alias,
                       t.status, t.error_code, t.error_message, t.updated_at AS occurred_at
                FROM assessment_task t
                JOIN subject s ON s.id=t.subject_id
                WHERE t.status='FAILED'
                  AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.id
                              AND p.user_id=? AND p.permission_type='MANAGE')
                UNION ALL
                SELECT 'RESEARCH' AS task_type, t.id AS task_id, rs.subject_id, s.subject_code, s.alias,
                       t.status, t.error_code, CAST(NULL AS VARCHAR(500)) AS error_message,
                       t.updated_at AS occurred_at
                FROM research_table_task t
                JOIN research_table_snapshot rs ON rs.id=t.snapshot_id
                JOIN subject s ON s.id=rs.subject_id
                WHERE t.status IN ('FAILED','OUTCOME_UNKNOWN')
                  AND EXISTS (SELECT 1 FROM subject_permission p WHERE p.subject_id=s.id
                              AND p.user_id=? AND p.permission_type='MANAGE')
                """;
        StringBuilder filter = new StringBuilder(" WHERE 1=1");
        List<Object> filterParams = new ArrayList<>();
        if (!"ALL".equals(normalizedType)) {
            filter.append(" AND task_type=?");
            filterParams.add(normalizedType);
        }
        if (!"ALL".equals(normalizedStatus)) {
            filter.append(" AND status=?");
            filterParams.add(normalizedStatus);
        }
        String countSql = "SELECT COUNT(*) FROM (" + base + ") q" + filter;
        String pageSql = "SELECT * FROM (" + base + ") q" + filter
                + " ORDER BY q.occurred_at DESC, q.task_type, q.task_id DESC LIMIT ? OFFSET ?";

        List<Object> countParams = new ArrayList<>();
        countParams.add(user.userId());
        countParams.add(user.userId());
        countParams.addAll(filterParams);
        Long total = jdbc.queryForObject(countSql, Long.class, countParams.toArray());

        List<Object> pageParams = new ArrayList<>(countParams);
        pageParams.add(pageSize);
        pageParams.add((long) (page - 1) * pageSize);
        List<Item> items = jdbc.query(pageSql, (rs, rowNum) -> toItem(rs), pageParams.toArray());
        return new FailureQueue(total == null ? 0 : total, page, pageSize, items);
    }

    private static Item toItem(java.sql.ResultSet rs) throws java.sql.SQLException {
        String type = rs.getString("task_type");
        long taskId = rs.getLong("task_id");
        String target = "RESEARCH".equals(type) ? "/research" : "/reports/" + taskId;
        return new Item(
                type,
                taskId,
                rs.getLong("subject_id"),
                rs.getString("subject_code"),
                rs.getString("alias"),
                rs.getString("status"),
                rs.getString("error_code"),
                rs.getString("error_message"),
                instant(rs.getTimestamp("occurred_at")),
                target);
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    private static String normalizeType(String value) {
        String normalized = value == null ? "ALL" : value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equals("ALL") && !normalized.equals("LEGACY") && !normalized.equals("RESEARCH")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "失败任务类型必须是 ALL、LEGACY 或 RESEARCH");
        }
        return normalized;
    }

    private static String normalizeStatus(String value) {
        String normalized = value == null || value.isBlank() ? "ALL" : value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equals("ALL") && !normalized.equals("FAILED") && !normalized.equals("OUTCOME_UNKNOWN")) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "失败任务状态必须是 ALL、FAILED 或 OUTCOME_UNKNOWN");
        }
        return normalized;
    }

    private static void requireDoctor(AppUserPrincipal user) {
        if (!user.roleCodes().contains("DOCTOR") || user.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅医生可查看失败任务");
        }
    }
}
