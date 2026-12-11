package com.adcausalrisk.backend.research;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** Persists the public artificial response with the same bindings as a completed task. */
public final class ValidationPredictionFixture {
    private static final Path EXAMPLES = Path.of("../docs/contracts/examples/research-table-agent");

    private ValidationPredictionFixture() {}

    public record Saved(long snapshotId, long taskId, String artifact, BigDecimal risk) {}

    public static Saved save(JdbcTemplate jdbc, ObjectMapper json, long subject, long owner,
                             String artifact) throws IOException {
        var request = (ObjectNode) json.readTree(Files.readString(EXAMPLES.resolve("request-seven.json")));
        var report = (ObjectNode) json.readTree(Files.readString(EXAMPLES.resolve("response-seven.json")));
        String runId = "run-validation-" + UUID.randomUUID();
        request.put("runId", runId);
        report.put("runId", runId);
        report.findParents("artifactSha256").forEach(model -> ((ObjectNode) model).put("artifactSha256", artifact));
        var binding = report.path("binding");
        String input = binding.path("inputSha256").asText();
        String wire = request.toString();
        jdbc.update("""
                INSERT INTO research_table_snapshot
                    (subject_id,authorized_user_id,request_json,wire_sha256,request_sha256,model_json,
                     data_scope,input_sha256,context_sha256,doctor_handoff)
                VALUES (?,?,?,?,?,?, 'CONSTRUCTED_VALIDATION', ?, ?, TRUE)
                """, subject, owner, wire, ResearchTableProtocol.sha256(wire.getBytes(StandardCharsets.UTF_8)),
                report.path("requestSha256").asText(), report.path("model").toString(),
                input, binding.path("trustedContextSha256").asText());
        long snapshotId = jdbc.queryForObject("SELECT MAX(id) FROM research_table_snapshot WHERE subject_id=?",
                Long.class, subject);
        jdbc.update("""
                INSERT INTO research_table_task
                    (snapshot_id,run_id,status,result_json,created_at,updated_at)
                VALUES (?,?, 'COMPLETED', ?, CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, snapshotId, runId, report.toString());
        long taskId = jdbc.queryForObject("SELECT id FROM research_table_task WHERE snapshot_id=?",
                Long.class, snapshotId);
        return new Saved(snapshotId, taskId, artifact, report.path("prediction").path("adCif24m")
                .decimalValue().setScale(5, RoundingMode.HALF_UP));
    }

    public static void index(JdbcTemplate jdbc, Saved saved) {
        jdbc.update("""
                INSERT INTO validation_case_prediction
                    (subject_id,artifact_sha256,snapshot_id,risk,input_sha256,clinical_use,created_at)
                SELECT s.subject_id,?,s.id,?,s.input_sha256,FALSE,t.updated_at
                FROM research_table_snapshot s JOIN research_table_task t ON t.snapshot_id=s.id
                WHERE s.id=?
                """, saved.artifact(), saved.risk(), saved.snapshotId());
    }
}
