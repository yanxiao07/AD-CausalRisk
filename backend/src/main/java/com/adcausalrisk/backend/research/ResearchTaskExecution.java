package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.research.ResearchTableSnapshots.Snapshot;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;

/** Runs an already claimed attempt and writes only the result that still owns the task. */
@Component
final class ResearchTaskExecution {
    static final String OUTCOME_UNKNOWN = "OUTCOME_UNKNOWN";

    private record Receipt(String status, String errorCode, String resultJson) {}

    private final JdbcTemplate jdbc;
    private final ResearchTableClient client;
    private final ResearchTableProtocol protocol;
    private final ControlledResearchCompletion controlledCompletion;
    private final ValidationPredictionIndex predictionIndex;
    private final Clock clock;

    ResearchTaskExecution(JdbcTemplate jdbc, ResearchTableClient client, ResearchTableProtocol protocol,
            ControlledResearchCompletion controlledCompletion, ValidationPredictionIndex predictionIndex, Clock clock) {
        this.jdbc = jdbc;
        this.client = client;
        this.protocol = protocol;
        this.controlledCompletion = controlledCompletion;
        this.predictionIndex = predictionIndex;
        this.clock = clock;
    }

    /** Called after the reservation or retry transaction has committed. */
    void execute(long taskId, Snapshot snapshot, String executionId, URI requiredEndpoint) {
        Receipt receipt;
        try {
            ResearchTableClient.Reply reply = requiredEndpoint == null ? client.assess(snapshot.requestBytes())
                    : client.assess(snapshot.requestBytes(), requiredEndpoint);
            receipt = verifiedReceipt(snapshot, reply);
        } catch (IllegalArgumentException invalid) {
            receipt = new Receipt(OUTCOME_UNKNOWN, "RESEARCH_PROTOCOL_INVALID", null);
        } catch (BusinessException unavailable) {
            if (unavailable.errorCode() == ErrorCode.RESEARCH_UNAVAILABLE) {
                markUnavailable(taskId, executionId);
            }
            throw unavailable;
        }

        // A delayed attempt may finish after recovery or retry has changed its execution id.
        int updated = jdbc.update("""
                UPDATE research_table_task
                SET status=?,error_code=?,result_json=?,executor_id=NULL,lease_expires_at=NULL,updated_at=?
                WHERE id=? AND status='RUNNING' AND execution_id=?
                """, receipt.status(), receipt.errorCode(), receipt.resultJson(),
                Timestamp.from(clock.instant()), taskId, executionId);
        if (updated == 1 && "COMPLETED".equals(receipt.status()) && receipt.resultJson() != null) {
            predictionIndex.index(taskId);
        }
    }

    private Receipt verifiedReceipt(Snapshot snapshot, ResearchTableClient.Reply reply) {
        if (reply == null) return new Receipt(OUTCOME_UNKNOWN, "RESEARCH_OUTCOME_UNKNOWN", null);
        if (reply.httpStatus() != 200) {
            String code = protocol.validateError(reply.httpStatus(), reply.body(),
                    snapshot.request().get("runId").textValue());
            return new Receipt("FAILED", code, null);
        }

        var binding = snapshot.binding();
        String status = protocol.validateResponse(reply.body(), snapshot.request(), snapshot.model(),
                snapshot.dataScope(), binding.requestSha256(), binding.inputSha256(), binding.contextSha256());
        if ("CONTROLLED_RESEARCH".equals(snapshot.dataScope()) && "COMPLETED".equals(status)) {
            validateControlledCompletion(snapshot, reply);
        }
        return new Receipt(status, null, reply.body().toString());
    }

    private void markUnavailable(long taskId, String executionId) {
        jdbc.update("""
                UPDATE research_table_task
                SET status='OUTCOME_UNKNOWN',error_code='RESEARCH_UNAVAILABLE',
                    result_json=NULL,execution_id=NULL,executor_id=NULL,lease_expires_at=NULL,
                    updated_at=?
                WHERE id=? AND status='RUNNING' AND execution_id=?
                """, Timestamp.from(clock.instant()), taskId, executionId);
    }

    private void validateControlledCompletion(Snapshot snapshot, ResearchTableClient.Reply reply) {
        var binding = snapshot.binding();
        JsonNode request = snapshot.request();
        if (!controlledCompletion.permits(reply.endpoint(), binding)
                || !"RETROSPECTIVE_SNAPSHOT".equals(request.path("availabilityPolicy").asText())
                || !binding.requestSha256().equals(protocol.digest(request))
                || !binding.inputSha256().equals(protocol.digest(protocol.admissionCore(request, snapshot.model())))) {
            throw new IllegalArgumentException("Controlled completion authorization does not match the snapshot");
        }
        String subjectCode = jdbc.queryForObject("SELECT subject_code FROM subject WHERE id=?",
                String.class, binding.subjectId());
        if (!request.path("subjectCode").textValue().equals(subjectCode)) {
            throw new IllegalArgumentException("Controlled completion subject does not match the snapshot");
        }
    }
}
