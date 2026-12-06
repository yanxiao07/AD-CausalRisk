package com.adcausalrisk.backend.followup;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.followup.entity.FollowUpPlan;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Doctor bulk follow-up scheduling: at most 50 items, idempotent per doctor/key. */
@Service
public class FollowUpBatchService {
    public record Item(Long subjectId, Instant scheduledAt, String purpose,
                       String visitLocation, String preparation) {}

    public record Result(int index, Long subjectId, boolean success, Long followUpId,
                         String status, String error) {}

    public record BatchResult(String batchId, boolean replayed, List<Result> results) {}

    private final FollowUpService followUpService;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public FollowUpBatchService(FollowUpService followUpService, JdbcTemplate jdbc, ObjectMapper json) {
        this.followUpService = followUpService;
        this.jdbc = jdbc;
        this.json = json;
    }

    public BatchResult submit(AppUserPrincipal actor, String key, List<Item> items) {
        if (!actor.roleCodes().contains("DOCTOR") && !actor.roleCodes().contains("ADMIN")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅医生可批量安排随访");
        }
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 必填且不超过 100 字");
        }
        if (items == null || items.isEmpty() || items.size() > 50) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "批量随访需 1–50 条");
        }
        String id = UUID.randomUUID().toString();
        try {
            // Reserve the key before creating any follow-up. A concurrent request with the same
            // key loses this insert and therefore never reaches followUpService.create().
            jdbc.update(
                    "INSERT INTO follow_up_batch_operation"
                            + " (id,idempotency_key,created_by,created_at,result_json) VALUES (?,?,?,?,?)",
                    id, key, actor.userId(), LocalDateTime.now(), null);
        } catch (DuplicateKeyException race) {
            List<java.util.Map<String, Object>> winner = jdbc.queryForList(
                    "SELECT id,result_json FROM follow_up_batch_operation WHERE created_by=? AND idempotency_key=?",
                    actor.userId(), key);
            if (!winner.isEmpty()) return replay(winner.get(0));
            throw race;
        }

        try {
            List<Result> results = new ArrayList<>(items.size());
            for (int i = 0; i < items.size(); i++) {
                Item item = items.get(i);
                try {
                    FollowUpPlan plan = followUpService.create(
                            item.subjectId(), item.scheduledAt(), item.purpose(),
                            item.visitLocation(), item.preparation(), actor);
                    results.add(new Result(i, item.subjectId(), true, plan.getId(), "PLANNED", null));
                } catch (RuntimeException failure) {
                    results.add(new Result(i, item.subjectId(), false, null, null,
                            failure.getMessage() == null ? "安排失败" : failure.getMessage()));
                }
            }
            String resultJson;
            try {
                resultJson = json.writeValueAsString(results);
            } catch (Exception serialization) {
                throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批量结果序列化失败");
            }
            jdbc.update("UPDATE follow_up_batch_operation SET result_json=? WHERE id=?", resultJson, id);
            return new BatchResult(id, false, results);
        } catch (RuntimeException failure) {
            // Do not strand a reservation that never completed; allow the doctor to retry.
            jdbc.update("DELETE FROM follow_up_batch_operation WHERE id=? AND result_json IS NULL", id);
            throw failure;
        }
    }

    private BatchResult replay(java.util.Map<String, Object> row) {
        if (row.get("result_json") == null) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT,
                    "同一批次正在处理，请稍后重试");
        }
        try {
            List<Result> results = json.readValue(
                    String.valueOf(row.get("result_json")),
                    json.getTypeFactory().constructCollectionType(List.class, Result.class));
            return new BatchResult(String.valueOf(row.get("id")), true, results);
        } catch (Exception invalid) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批量结果无法回读");
        }
    }
}
