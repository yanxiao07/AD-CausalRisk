package com.adcausalrisk.backend.followup;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.followup.entity.FollowUpPlan;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** A follow-up batch commits each appointment and its receipt together. */
@Service
public class FollowUpBatchService {
    public record Item(Long subjectId, Instant scheduledAt, String purpose, String visitLocation,
                       String preparation, Long followUpId, Long appointmentRevision) {
        boolean editsAppointment() {
            return followUpId != null || appointmentRevision != null;
        }
    }

    public record Result(int index, Long subjectId, boolean success, Long followUpId,
                         String status, String error) {}

    public record BatchResult(String batchId, boolean replayed, List<Result> results) {}

    private record Operation(String id, String fingerprint, String receiptJson) {}

    private final FollowUpService followUpService;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate itemTransaction;

    public FollowUpBatchService(FollowUpService followUpService, JdbcTemplate jdbc, ObjectMapper json,
                                PlatformTransactionManager transactionManager) {
        this.followUpService = followUpService;
        this.jdbc = jdbc;
        this.json = json;
        itemTransaction = new TransactionTemplate(transactionManager);
        itemTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public BatchResult submit(AppUserPrincipal actor, String key, List<Item> items) {
        if (actor.roleCodes().contains("PATIENT")
                || (!actor.roleCodes().contains("DOCTOR") && !actor.roleCodes().contains("ADMIN"))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅医护管理账号可批量安排随访");
        }
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "Idempotency-Key 必填且不超过 100 字");
        }
        if (items == null || items.isEmpty() || items.size() > 50 || items.stream().anyMatch(item -> item == null)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "批量随访需 1–50 条有效条目");
        }
        var appointmentIds = new HashSet<Long>();
        for (Item item : items) {
            if (item.followUpId() != null && !appointmentIds.add(item.followUpId())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, "同一批次不可重复选择原预约");
            }
        }

        String fingerprint = fingerprint(items);
        boolean replayed = !reserve(actor.userId(), key, fingerprint);
        BatchResult finished;
        do {
            finished = itemTransaction.execute(status -> nextItem(actor, key, items, fingerprint, replayed));
        } while (finished == null);
        return finished;
    }

    private boolean reserve(long userId, String key, String fingerprint) {
        try {
            itemTransaction.executeWithoutResult(status -> jdbc.update("""
                    INSERT INTO follow_up_batch_operation
                        (id,idempotency_key,created_by,created_at,request_sha256)
                    VALUES (?,?,?,?,?)
                    """, UUID.randomUUID().toString(), key, userId, LocalDateTime.now(), fingerprint));
            return true;
        } catch (DuplicateKeyException concurrentReservation) {
            return false;
        }
    }

    private BatchResult nextItem(AppUserPrincipal actor, String key, List<Item> items,
                                 String fingerprint, boolean replayed) {
        // Holding this lock through the appointment write makes the receipt a durable cursor.
        Operation operation = jdbc.queryForObject("""
                SELECT id,request_sha256,result_json
                FROM follow_up_batch_operation
                WHERE created_by=? AND idempotency_key=?
                FOR UPDATE
                """, (row, number) -> new Operation(row.getString(1), row.getString(2), row.getString(3)),
                actor.userId(), key);
        if (operation.fingerprint() == null) {
            if (operation.receiptJson() == null || items.stream().anyMatch(Item::editsAppointment)) {
                throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT,
                        "历史批次无法安全继续，请核对已经保存的随访安排");
            }
            return new BatchResult(operation.id(), true, readReceipts(operation.receiptJson()));
        }
        if (!operation.fingerprint().equals(fingerprint)) {
            throw new BusinessException(ErrorCode.TASK_STATE_CONFLICT, "此批次编号已绑定另一份随访安排");
        }

        List<Result> receipts = readReceipts(operation.receiptJson());
        int index = receipts.size();
        if (index > items.size()) throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批次回执异常");
        if (index == items.size()) return new BatchResult(operation.id(), replayed, receipts);

        receipts.add(applyItem(items.get(index), index, actor));
        try {
            jdbc.update("UPDATE follow_up_batch_operation SET result_json=? WHERE id=?",
                    encodeReceipts(receipts), operation.id());
        } catch (DataIntegrityViolationException unavailable) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批次回执保存失败，请回读原批次");
        }
        return receipts.size() == items.size() ? new BatchResult(operation.id(), replayed, receipts) : null;
    }

    private Result applyItem(Item item, int index, AppUserPrincipal actor) {
        try {
            FollowUpPlan plan;
            if (item.editsAppointment()) {
                if (item.followUpId() == null || item.followUpId() <= 0
                        || item.appointmentRevision() == null || item.appointmentRevision() < 0) {
                    throw new BusinessException(ErrorCode.VALIDATION_ERROR, "批量改期必须绑定原预约和修订号");
                }
                plan = followUpService.rescheduleOverdueInTransaction(item.followUpId(), item.subjectId(),
                        item.appointmentRevision(), item.scheduledAt(), item.purpose(),
                        item.visitLocation(), item.preparation(), actor);
            } else {
                plan = followUpService.createInTransaction(item.subjectId(), item.scheduledAt(), item.purpose(),
                        item.visitLocation(), item.preparation(), actor);
            }
            return new Result(index, plan.getSubjectId(), true, plan.getId(), plan.getStatus().name(), null);
        } catch (BusinessException rejected) {
            // Ordinary item validation failures are terminal. Infrastructure failures roll
            // back the entire item transaction and leave it available to resume.
            return new Result(index, item.subjectId(), false, item.followUpId(), null, rejected.getMessage());
        }
    }

    private List<Result> readReceipts(String value) {
        if (value == null) return new ArrayList<>();
        try {
            return json.readValue(value, new TypeReference<ArrayList<Result>>() {});
        } catch (JsonProcessingException invalid) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批量结果无法回读");
        }
    }

    private String encodeReceipts(List<Result> receipts) {
        try {
            return json.writeValueAsString(receipts);
        } catch (JsonProcessingException invalid) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "批量结果序列化失败");
        }
    }

    private String fingerprint(List<Item> items) {
        try {
            byte[] bytes = json.writeValueAsBytes(items);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException invalid) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "批量随访请求无法读取");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 not available", missing);
        }
    }
}
