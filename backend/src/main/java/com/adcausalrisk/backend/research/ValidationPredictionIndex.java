package com.adcausalrisk.backend.research;

import com.fasterxml.jackson.databind.JsonNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Materializes the validation index from a verified, already saved report. */
@Component
final class ValidationPredictionIndex {
    enum Status { INDEXED, PENDING, REVIEW_REQUIRED, NOT_APPLICABLE }

    private static final Logger log = LoggerFactory.getLogger(ValidationPredictionIndex.class);
    private static final int PAGE_SIZE = 50;

    // Shared projection for doctor status and for candidates consumed by validation.
    static final String SAVED_REPORT_COLUMNS = """
            s.subject_id AS saved_subject_id,s.id AS saved_snapshot_id,t.run_id,s.data_scope,
            s.request_json,s.wire_sha256,s.request_sha256,s.input_sha256 AS saved_input_sha256,
            s.context_sha256,s.model_json,t.result_json,t.updated_at
            """;

    private record Saved(long subjectId, long snapshotId, String runId, String scope, String request,
                         String wireDigest, String requestDigest, String inputDigest, String contextDigest,
                         String model, String result, Timestamp completedAt) {}

    private record Prediction(long subjectId, long snapshotId, String artifact, String inputDigest,
                              BigDecimal risk, boolean clinicalUse, Timestamp completedAt) {}

    private final JdbcTemplate jdbc;
    private final ResearchTableProtocol protocol;
    private long cursor;

    ValidationPredictionIndex(JdbcTemplate jdbc, ResearchTableProtocol protocol) {
        this.jdbc = jdbc;
        this.protocol = protocol;
    }

    Status status(long taskId, String taskStatus) {
        if (!"COMPLETED".equals(taskStatus)) return Status.NOT_APPLICABLE;
        return prediction(taskId).map(this::check).orElse(Status.REVIEW_REQUIRED);
    }

    void index(long taskId) {
        try {
            prediction(taskId).ifPresent(this::insertIfMissing);
        } catch (DuplicateKeyException alreadyInserted) {
            // The unique snapshot identity makes concurrent recovery idempotent.
        } catch (DataAccessException failure) {
            log.warn("Validation prediction index write failed for report {} ({})",
                    taskId, failure.getClass().getSimpleName());
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void onReady() {
        recoverMissing();
    }

    @Scheduled(initialDelayString = "${research.validation.index-recovery-interval-ms:60000}",
            fixedDelayString = "${research.validation.index-recovery-interval-ms:60000}")
    synchronized void recoverMissing() {
        try {
            List<Long> tasks = jdbc.queryForList("""
                    SELECT t.id FROM research_table_task t
                    WHERE t.id>? AND t.status='COMPLETED' AND t.result_json IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM validation_case_prediction p WHERE p.snapshot_id=t.snapshot_id)
                    ORDER BY t.id LIMIT ?
                    """, Long.class, cursor, PAGE_SIZE);
            for (long id : tasks) index(id);
            // Walk past recurring failures and wrap after the last page.
            cursor = tasks.size() < PAGE_SIZE ? 0 : tasks.getLast();
        } catch (DataAccessException failure) {
            log.warn("Validation prediction recovery scan failed ({})", failure.getClass().getSimpleName());
        }
    }

    private Optional<Prediction> prediction(long taskId) {
        return jdbc.query("SELECT " + SAVED_REPORT_COLUMNS + """
                FROM research_table_task t JOIN research_table_snapshot s ON s.id=t.snapshot_id
                WHERE t.id=? AND t.status='COMPLETED' AND t.result_json IS NOT NULL
                """, (row, index) -> savedReport(row), taskId).stream().findFirst().flatMap(this::verify);
    }

    private static Saved savedReport(ResultSet row) throws SQLException {
        return new Saved(row.getLong("saved_subject_id"), row.getLong("saved_snapshot_id"),
                row.getString("run_id"), row.getString("data_scope"), row.getString("request_json"),
                row.getString("wire_sha256"), row.getString("request_sha256"), row.getString("saved_input_sha256"),
                row.getString("context_sha256"), row.getString("model_json"), row.getString("result_json"),
                row.getTimestamp("updated_at"));
    }

    boolean matchesSavedReport(ResultSet row) throws SQLException {
        var prediction = verify(savedReport(row));
        return prediction.isPresent() && matchesIndex(row, prediction.get());
    }

    private Optional<Prediction> verify(Saved saved) {
        try {
            byte[] wire = saved.request().getBytes(StandardCharsets.UTF_8);
            if (!ResearchTableProtocol.sha256(wire).equals(saved.wireDigest())) return Optional.empty();
            JsonNode request = protocol.parse(wire);
            JsonNode model = protocol.parse(saved.model().getBytes(StandardCharsets.UTF_8));
            JsonNode result = protocol.parse(saved.result().getBytes(StandardCharsets.UTF_8));
            if (!saved.runId().equals(request.path("runId").asText())
                    || !isDigest(saved.requestDigest()) || !isDigest(saved.inputDigest())
                    || !isDigest(saved.contextDigest())
                    || !"COMPLETED".equals(protocol.validateResponse(result, request, model, saved.scope(),
                    saved.requestDigest(), saved.inputDigest(), saved.contextDigest()))) return Optional.empty();
            String artifact = model.path("artifactSha256").asText();
            JsonNode probability = result.path("prediction").path("adCif24m");
            JsonNode clinicalUse = result.path("clinicalUse");
            if (!isDigest(artifact) || !probability.isNumber() || !clinicalUse.isBoolean()) return Optional.empty();
            BigDecimal risk = probability.decimalValue();
            if (risk.signum() < 0 || risk.compareTo(BigDecimal.ONE) > 0) return Optional.empty();
            return Optional.of(new Prediction(saved.subjectId(), saved.snapshotId(), artifact, saved.inputDigest(),
                    risk, clinicalUse.booleanValue(), saved.completedAt()));
        } catch (IOException | RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static boolean isDigest(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private Status check(Prediction prediction) {
        List<Boolean> matches = jdbc.query("""
                SELECT subject_id,artifact_sha256,input_sha256,risk,clinical_use
                FROM validation_case_prediction WHERE snapshot_id=?
                """, (row, index) -> matchesIndex(row, prediction), prediction.snapshotId());
        if (matches.isEmpty()) return Status.PENDING;
        return matches.size() == 1 && matches.getFirst() ? Status.INDEXED : Status.REVIEW_REQUIRED;
    }

    private static boolean matchesIndex(ResultSet row, Prediction prediction) throws SQLException {
        BigDecimal risk = row.getBigDecimal("risk");
        Boolean clinicalUse = row.getObject("clinical_use", Boolean.class);
        return row.getLong("subject_id") == prediction.subjectId()
                && prediction.artifact().equals(row.getString("artifact_sha256"))
                && prediction.inputDigest().equals(row.getString("input_sha256"))
                && risk != null && risk.compareTo(prediction.risk().setScale(5, RoundingMode.HALF_UP)) == 0
                && Objects.equals(clinicalUse, prediction.clinicalUse());
    }

    private void insertIfMissing(Prediction prediction) {
        jdbc.update("""
                INSERT INTO validation_case_prediction
                    (subject_id,artifact_sha256,snapshot_id,risk,input_sha256,clinical_use,created_at)
                SELECT ?,?,?,?,?,?,? WHERE NOT EXISTS (
                    SELECT 1 FROM validation_case_prediction WHERE snapshot_id=?)
                """, prediction.subjectId(), prediction.artifact(), prediction.snapshotId(), prediction.risk(),
                prediction.inputDigest(), prediction.clinicalUse(), prediction.completedAt(), prediction.snapshotId());
    }
}
