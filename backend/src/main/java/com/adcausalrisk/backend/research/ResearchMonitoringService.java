package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
final class ResearchMonitoringService {
    static final String FIXTURE_VERSION = "constructed-monitoring-v1";
    private static final String PROTOCOL = "181c218567aad7bc44d49eebe348cb8db9ee297849ff025839ba2b918197f9d7";
    private static final String REFERENCE = "synthetic-reference-v1";
    private static final List<Batch> REFERENCE_BATCHES = List.of(new Batch(REFERENCE, "固定人工参考批"));
    private static final List<Batch> CURRENT_BATCHES = List.of(
            new Batch("synthetic-current-v1", "合格待评批"),
            new Batch("synthetic-small-cell-v1", "小组门槛演练批"),
            new Batch("synthetic-mismatched-v1", "绑定异常演练批"));
    private static final Set<String> COMPLETE = Set.of("COMPLETE", "COMPLETE_WITH_LIMITATIONS");

    record Batch(String id, String label) {}
    record Summary(String id, String referenceBatchId, String currentBatchId, String status, Instant createdAt) {}
    record Catalog(boolean enabled, List<Batch> references, List<Batch> currentBatches, List<Summary> runs) {}
    record Run(String id, String referenceBatchId, String currentBatchId, String status, Instant createdAt,
               String reasonCode, JsonNode result) {}
    private record Pair(long owner, String reference, String current) {}

    private final JdbcTemplate jdbc;
    private final ResearchTableProtocol protocol;
    private final AuditService audit;
    private final Clock clock;
    private final boolean enabled;
    private final String python;
    private final Path workspace;
    private final Semaphore slots = new Semaphore(2);
    private final ConcurrentHashMap<Pair, FutureTask<Run>> inFlight = new ConcurrentHashMap<>();

    ResearchMonitoringService(JdbcTemplate jdbc, ResearchTableProtocol protocol, AuditService audit, Clock clock,
            DataSource dataSource, @Value("${research.monitoring.constructed-enabled:false}") boolean enabled,
            @Value("${research.monitoring.python:}") String python,
            @Value("${research.monitoring.workspace:}") String workspace) throws SQLException {
        this.jdbc = jdbc;
        this.protocol = protocol;
        this.audit = audit;
        this.clock = clock;
        this.enabled = enabled;
        this.python = python;
        this.workspace = workspace.isBlank() ? null : Path.of(workspace).toAbsolutePath().normalize();
        if (enabled) {
            try (var connection = dataSource.getConnection()) {
                SyntheticCareIdentity.requireFixtureDatabase(connection.getMetaData().getURL());
            }
        }
    }

    Catalog catalog(AppUserPrincipal actor) {
        authorize(actor);
        if (!enabled) return new Catalog(false, List.of(), List.of(), List.of());
        var runs = jdbc.query("""
                SELECT id,reference_batch_id,current_batch_id,status,created_at
                FROM research_monitoring_run WHERE researcher_id=? AND fixture_version=?
                ORDER BY created_at DESC,id DESC LIMIT 20
                """, (row, index) -> new Summary(row.getString(1), row.getString(2), row.getString(3),
                        row.getString(4), row.getTimestamp(5).toInstant()), actor.userId(), FIXTURE_VERSION);
        return new Catalog(true, REFERENCE_BATCHES, CURRENT_BATCHES, runs);
    }

    Run run(AppUserPrincipal actor, byte[] request) {
        authorize(actor);
        requireEnabled();
        var selection = parseSelection(request);
        String reference = selection.path("referenceBatchId").textValue();
        String current = selection.path("currentBatchId").textValue();
        if (!REFERENCE.equals(reference) || CURRENT_BATCHES.stream().noneMatch(batch -> batch.id().equals(current))) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, "请选择已登记的参考批和待评批");
        }
        var pair = new Pair(actor.userId(), reference, current);
        var candidate = new FutureTask<>(() -> runPair(actor, reference, current));
        var existing = inFlight.putIfAbsent(pair, candidate);
        if (existing != null) return await(existing);
        try {
            candidate.run();
            return await(candidate);
        } finally {
            inFlight.remove(pair, candidate);
        }
    }

    private Run runPair(AppUserPrincipal actor, String reference, String current) {
        var existing = findPair(actor.userId(), reference, current);
        if (existing.isPresent()) return existing.get();
        var reply = calculate(reference, current);
        String id = UUID.randomUUID().toString();
        Instant completedAt = clock.instant();
        try {
            jdbc.update("""
                    INSERT INTO research_monitoring_run
                    (id,researcher_id,fixture_version,reference_batch_id,current_batch_id,status,report_json,created_at)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, id, actor.userId(), FIXTURE_VERSION, reference, current, reply.path("status").textValue(),
                    reply.toString(), Timestamp.from(completedAt));
        } catch (DuplicateKeyException race) {
            return findPair(actor.userId(), reference, current).orElseThrow(() -> race);
        }
        audit.recordQuietly(actor.userId(), "RESEARCH_MONITORING_RUN",
                "runId=" + id + " status=" + reply.path("status").textValue());
        return get(actor, id);
    }

    private static Run await(FutureTask<Run> task) {
        try {
            return task.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            if (failure.getCause() instanceof Error cause) throw cause;
            throw unavailable();
        }
    }

    Run get(AppUserPrincipal actor, String id) {
        authorize(actor);
        requireEnabled();
        return find(actor.userId(), "id=?", id)
                .orElseThrow(() -> new BusinessException(ErrorCode.ACCESS_DENIED));
    }

    private Optional<Run> findPair(long owner, String reference, String current) {
        return find(owner, "reference_batch_id=? AND current_batch_id=?", reference, current);
    }

    private Optional<Run> find(long owner, String condition, Object... keys) {
        var parameters = new java.util.ArrayList<Object>();
        parameters.add(owner);
        parameters.add(FIXTURE_VERSION);
        parameters.addAll(List.of(keys));
        return jdbc.query("""
                SELECT id,reference_batch_id,current_batch_id,status,created_at,report_json
                FROM research_monitoring_run WHERE researcher_id=? AND fixture_version=? AND
                """ + condition, (row, index) -> {
            try {
                var reply = protocol.parse(row.getString("report_json").getBytes(StandardCharsets.UTF_8));
                return new Run(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                        row.getTimestamp(5).toInstant(), reply.path("reasonCode").textValue(), reply.get("result"));
            } catch (IOException failure) {
                throw new SQLException("Unreadable monitoring receipt", failure);
            }
        }, parameters.toArray()).stream().findFirst();
    }

    private JsonNode parseSelection(byte[] request) {
        try {
            if (request.length <= 1024) {
                var body = protocol.parse(request);
                if (body != null && body.isObject() && body.size() == 2
                        && body.path("referenceBatchId").isTextual() && body.path("currentBatchId").isTextual()) {
                    return body;
                }
            }
        } catch (IOException | IllegalArgumentException invalid) {
            throw new BusinessException(ErrorCode.MALFORMED_JSON);
        }
        throw new BusinessException(ErrorCode.MALFORMED_JSON);
    }

    private JsonNode calculate(String reference, String current) {
        if (python.isBlank() || workspace == null || !slots.tryAcquire()) throw unavailable();
        Process process = null;
        try {
            process = new ProcessBuilder(python, "-E", "-B", "-m", "research_runtime.examples.monitoring_workbench",
                    reference, current).directory(workspace.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            Process child = process;
            var receive = new FutureTask<>(() -> {
                try (var output = child.getInputStream()) {
                    var bytes = output.readNBytes(ResearchTableProtocol.MAX_BYTES + 1);
                    if (bytes.length > ResearchTableProtocol.MAX_BYTES || child.waitFor() != 0) throw unavailable();
                    return bytes;
                }
            });
            Thread.startVirtualThread(receive);
            var reply = protocol.parse(receive.get(25, TimeUnit.SECONDS));
            if (!valid(reply, reference, current)) throw unavailable();
            return reply;
        } catch (IOException | ExecutionException | TimeoutException | IllegalArgumentException failure) {
            throw unavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
            slots.release();
        }
    }

    private static boolean valid(JsonNode reply, String reference, String current) {
        if (reply == null || !reply.isObject() || reply.size() != 6
                || !FIXTURE_VERSION.equals(reply.path("fixtureVersion").textValue())
                || !reference.equals(reply.path("referenceBatchId").textValue())
                || !current.equals(reply.path("currentBatchId").textValue())) return false;
        String status = reply.path("status").asText();
        var result = reply.path("result");
        var reason = reply.path("reasonCode");
        if ("BLOCKED".equals(status)) {
            return result.isNull() && "BATCH_BINDING_MISMATCH".equals(reason.textValue());
        }
        if (!result.isObject() || !"same-snapshot-lifecycle-v1".equals(result.path("schemaVersion").textValue())
                || !PROTOCOL.equals(result.path("protocolSha256").textValue())
                || !status.equals(result.path("status").textValue())
                || !reference.equals(result.at("/context/referenceDataVersion").textValue())
                || !current.equals(result.at("/context/currentDataVersion").textValue())
                || !com.fasterxml.jackson.databind.node.BooleanNode.FALSE.equals(result.get("clinicalUse"))) return false;
        if ("SUPPRESSED".equals(status)) {
            return "JOINT_SMALL_CELL".equals(reason.textValue())
                    && result.path("featureReport").isNull() && result.path("performanceReport").isNull();
        }
        return COMPLETE.contains(status) && reason.isNull()
                && result.path("featureReport").isObject() && result.path("performanceReport").isObject();
    }

    private static void authorize(AppUserPrincipal actor) {
        if (actor.roleCodes().contains("PATIENT") || !actor.roleCodes().contains("RESEARCHER")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    private void requireEnabled() {
        if (!enabled) throw unavailable();
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCode.RESEARCH_UNAVAILABLE, "人工监测服务未启用或暂不可用");
    }
}
