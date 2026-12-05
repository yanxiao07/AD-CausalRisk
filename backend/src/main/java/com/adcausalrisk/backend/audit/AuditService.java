package com.adcausalrisk.backend.audit;

import com.adcausalrisk.backend.audit.entity.AuditLog;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.common.TraceId;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Writes and reads the audit trail. Writes never roll back the caller's business transaction. */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private static final int MAX_EVENT_TYPE_LENGTH = 50;
    private static final int MAX_SUMMARY_LENGTH = 500;

    private static final int MAX_PAYLOAD_LENGTH = 200_000;

    private final AuditLogRepository auditLogRepository;
    private final java.time.Clock clock;
    private final TransactionTemplate writeTransaction;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AuditService(
            AuditLogRepository auditLogRepository,
            java.time.Clock clock,
            PlatformTransactionManager transactionManager,
            JdbcTemplate jdbc,
            ObjectMapper json) {
        this.auditLogRepository = auditLogRepository;
        this.clock = clock;
        this.writeTransaction = new TransactionTemplate(transactionManager);
        this.writeTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Records one event in its own committed transaction. */
    public AuditLog record(Long actorId, String eventType, String summary) {
        String type = truncate(eventType, MAX_EVENT_TYPE_LENGTH);
        String text = truncate(summary, MAX_SUMMARY_LENGTH);
        return writeTransaction.execute(
                status ->
                        auditLogRepository.saveAndFlush(
                                new AuditLog(
                                        actorId,
                                        type,
                                        TraceId.current(),
                                        text,
                                        Instant.now(clock))));
    }

    /**
     * Records without ever failing the caller: an audit write must not turn a successful business
     * operation into a 500, but the loss is logged loudly.
     */
    public void recordQuietly(Long actorId, String eventType, String summary) {
        try {
            record(actorId, eventType, summary);
        } catch (RuntimeException failure) {
            log.error("审计日志写入失败 eventType={} actorId={}", eventType, actorId, failure);
        }
    }

    /** Records one event together with a redacted request/response payload. */
    public AuditLog recordWithPayload(
            Long actorId,
            String eventType,
            String summary,
            String requestBody,
            String responseBody) {
        String type = truncate(eventType, MAX_EVENT_TYPE_LENGTH);
        String text = truncate(summary, MAX_SUMMARY_LENGTH);
        return writeTransaction.execute(
                status -> {
                    AuditLog entry =
                            auditLogRepository.saveAndFlush(
                                    new AuditLog(
                                            actorId,
                                            type,
                                            TraceId.current(),
                                            text,
                                            Instant.now(clock)));
                    jdbc.update(
                            "INSERT INTO audit_payload (audit_log_id,request_json,response_json,created_at) VALUES (?,?,?,?)",
                            entry.getId(),
                            payload(requestBody),
                            payload(responseBody),
                            Instant.now(clock));
                    return entry;
                });
    }

    public void recordWithPayloadQuietly(
            Long actorId,
            String eventType,
            String summary,
            String requestBody,
            String responseBody) {
        try {
            recordWithPayload(actorId, eventType, summary, requestBody, responseBody);
        } catch (RuntimeException failure) {
            log.error("审计 payload 写入失败 eventType={} actorId={}", eventType, actorId, failure);
        }
    }

    /** Returns the stored payload for one audit event, or null when none was captured. */
    public PayloadView payload(AppUserPrincipal principal, long auditLogId) {
        requireAdmin(principal);
        List<Map<String, Object>> rows =
                jdbc.queryForList(
                        "SELECT request_json,response_json FROM audit_payload WHERE audit_log_id=?",
                        auditLogId);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        return new PayloadView(
                auditLogId,
                (String) row.get("request_json"),
                (String) row.get("response_json"));
    }

    public record PayloadView(long auditLogId, String requestJson, String responseJson) {}

    private String payload(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String masked;
        try {
            JsonNode tree = json.readTree(raw);
            masked = json.writeValueAsString(mask(tree));
        } catch (Exception ignored) {
            // Do not persist an unparseable body: it cannot be redacted reliably.
            return null;
        }
        return masked.length() <= MAX_PAYLOAD_LENGTH
                ? masked
                : masked.substring(0, MAX_PAYLOAD_LENGTH);
    }

    private JsonNode mask(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode copy = json.createObjectNode();
            object.fields()
                    .forEachRemaining(
                            field -> {
                                String key = field.getKey().toLowerCase(Locale.ROOT);
                                if (key.contains("password")
                                        || key.contains("token")
                                        || key.contains("authorization")
                                        || key.contains("secret")) {
                                    copy.put(field.getKey(), "***");
                                } else {
                                    copy.set(field.getKey(), mask(field.getValue()));
                                }
                            });
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = json.createArrayNode();
            array.forEach(item -> copy.add(mask(item)));
            return copy;
        }
        return node;
    }

    private static void requireAdmin(AppUserPrincipal principal) {
        if (principal == null
                || principal.roleCodes().contains("PATIENT")
                || !principal.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅管理员可查看审计日志");
        }
    }

    /** {@code GET /api/audit-logs}; administrators only. */
    public List<AuditLog> list(AppUserPrincipal principal) {
        if (principal == null
                || principal.roleCodes().contains("PATIENT")
                || !principal.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅管理员可查看审计日志");
        }
        return auditLogRepository.findAllByOrderByOccurredAtDescIdDesc();
    }

    private static String truncate(String value, int max) {
        String safe = value == null ? "" : value.trim();
        return safe.length() <= max ? safe : safe.substring(0, max);
    }
}
