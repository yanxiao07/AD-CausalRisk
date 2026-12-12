package com.adcausalrisk.backend.followup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.adcausalrisk.backend.subject.SubjectRepository;
import com.adcausalrisk.backend.subject.entity.Subject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Follow-up state machine and its object-level authorization.
 *
 * <p>Deliberately <b>not</b> {@code @Transactional}: {@code FollowUpService} writes in its own
 * {@code REQUIRES_NEW} transaction, so a test transaction could neither see the committed rows nor
 * roll them back. Fixtures are committed up front and removed in {@link #cleanUp()}.
 *
 * <p>Roles come from real {@code POST /api/auth/login} sessions, so {@code SubjectAccessPolicy}
 * runs for real: a doctor without a {@code subject_permission} row gets 403, an administrator
 * (full visibility) gets through.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FollowUpApiTest {

    private static final String DEMO_PASSWORD = "DemoPass!2026";
    private static final String SUBJECT_CODE = "DEMO-FU-API";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SubjectRepository subjectRepository;

    @Autowired
    private JdbcTemplate jdbc;

    private Long subjectId;

    @BeforeEach
    void seedSubject() {
        Subject subject = subjectRepository.save(new Subject(
                SUBJECT_CODE + "-" + UUID.randomUUID().toString().substring(0, 8),
                "随访接口测试档案",
                Subject.Status.ACTIVE,
                "demo-followup-api",
                Instant.now()));
        subjectId = subject.getId();
    }

    @AfterEach
    void cleanUp() {
        if (subjectId != null) {
            jdbc.update("DELETE FROM follow_up_plan WHERE subject_id = ?", subjectId);
            jdbc.update("DELETE FROM subject WHERE id = ?", subjectId);
        }
    }

    /** Scenario 1: a created plan starts in PLANNED, and that is what the database holds. */
    @Test
    void createdFollowUpIsPersistedAsPlanned() throws Exception {
        MockHttpSession admin = login("admin");

        JsonNode body = bodyOf(mockMvc.perform(post("/api/follow-ups")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createJson("M12 复诊，复查量表与影像"))
                        .session(admin))
                .andExpect(status().isOk())
                .andReturn());

        assertThat(body.get("code").asInt()).isZero();
        assertThat(body.get("data").get("subjectId").asLong()).isEqualTo(subjectId);
        assertThat(body.get("data").get("status").asText()).isEqualTo("PLANNED");
        long followUpId = body.get("data").get("id").asLong();

        assertThat(dbStatus(followUpId)).isEqualTo("PLANNED");
    }

    /** Scenario 2: PLANNED -> COMPLETED is committed, not just returned. */
    @Test
    void patchingToCompletedUpdatesTheRow() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);

        JsonNode body = bodyOf(mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("COMPLETED"))
                        .session(admin))
                .andExpect(status().isOk())
                .andReturn());

        assertThat(body.get("data").get("status").asText()).isEqualTo("COMPLETED");
        assertThat(dbStatus(followUpId)).isEqualTo("COMPLETED");
    }

    /** A planned appointment can be cancelled. */
    @Test
    void patchingToCancelledUpdatesTheRow() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);

        JsonNode body = bodyOf(mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("CANCELLED"))
                        .session(admin))
                .andExpect(status().isOk())
                .andReturn());

        assertThat(body.get("data").get("status").asText()).isEqualTo("CANCELLED");
        assertThat(dbStatus(followUpId)).isEqualTo("CANCELLED");
    }

    @Test
    void completedFollowUpCannotBeCancelledEvenWithMatchingRevision() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);
        String endpoint = "/api/follow-ups/" + followUpId;
        JsonNode completed = bodyOf(mockMvc.perform(patch(endpoint)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"COMPLETED\",\"appointmentRevision\":0}")
                        .session(admin))
                .andExpect(status().isOk()).andReturn());
        assertThat(completed.at("/data/appointmentRevision").asLong()).isZero();

        for (String cancellation : List.of(
                "{\"status\":\"CANCELLED\",\"appointmentRevision\":0}", statusJson("CANCELLED"))) {
            JsonNode rejected = bodyOf(mockMvc.perform(patch(endpoint)
                            .contentType(MediaType.APPLICATION_JSON).content(cancellation).session(admin))
                    .andExpect(status().isConflict()).andReturn());
            assertThat(rejected.path("errorCode").asText()).isEqualTo("TASK_STATE_CONFLICT");
            assertThat(dbStatus(followUpId)).isEqualTo("COMPLETED");
        }
    }

    /** A cancelled plan is terminal: it cannot be revived. */
    @Test
    void cancelledFollowUpCannotBeCompleted() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);

        mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("CANCELLED"))
                        .session(admin))
                .andExpect(status().isOk());

        JsonNode body = bodyOf(mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("COMPLETED"))
                        .session(admin))
                .andExpect(status().isConflict())
                .andReturn());

        assertThat(body.get("errorCode").asText()).isEqualTo("TASK_STATE_CONFLICT");
        assertThat(dbStatus(followUpId)).as("a refused transition must not change the row")
                .isEqualTo("CANCELLED");
    }

    /** COMPLETED cannot fall back to PLANNED. */
    @Test
    void completedFollowUpCannotReturnToPlanned() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);

        mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("COMPLETED"))
                        .session(admin))
                .andExpect(status().isOk());

        JsonNode body = bodyOf(mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("PLANNED"))
                        .session(admin))
                .andExpect(status().isBadRequest())
                .andReturn());

        assertThat(body.get("errorCode").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(body.get("message").asText()).contains("不可退回未执行状态");
        assertThat(dbStatus(followUpId)).as("a refused transition must not change the row")
                .isEqualTo("COMPLETED");
    }

    /** Scenario 4: a value outside the CHECK constraint is refused before it reaches the column. */
    @Test
    void patchingWithAnUnknownStatusIsRejected() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);

        JsonNode body = bodyOf(mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("INVALID"))
                        .session(admin))
                .andExpect(status().isBadRequest())
                .andReturn());

        assertThat(body.get("errorCode").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(body.get("message").asText()).contains("PLANNED / COMPLETED / CANCELLED");
        assertThat(dbStatus(followUpId)).as("a refused patch must not change the row").isEqualTo("PLANNED");
    }

    /**
     * Scenario 5: an unknown follow-up id is a 400, not a 404.
     *
     * <p>The frozen contract declares only 200/400/401/403 for
     * {@code PATCH /api/follow-ups/{followUpId}} and has no 404 anywhere in this module, so
     * "not found" is reported as a validation failure exactly like the other modules
     * ({@code 导入任务不存在} / {@code 评估任务不存在} are both 400 for the same reason).
     */
    @Test
    void patchingAnUnknownFollowUpIsAValidationError() throws Exception {
        MockHttpSession admin = login("admin");

        JsonNode body = bodyOf(mockMvc.perform(patch("/api/follow-ups/999999999")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("COMPLETED"))
                        .session(admin))
                .andExpect(status().isBadRequest())
                .andReturn());

        assertThat(body.get("errorCode").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(body.get("message").asText()).contains("随访计划不存在");
    }

    /** Scenario 6: without a grant on the subject, every follow-up operation is refused. */
    @Test
    void doctorWithoutSubjectGrantIsRefused() throws Exception {
        MockHttpSession admin = login("admin");
        long followUpId = createFollowUp(admin);
        MockHttpSession doctor = login("doctor");

        JsonNode createRefused = bodyOf(mockMvc.perform(post("/api/follow-ups")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createJson("医生尝试创建"))
                        .session(doctor))
                .andExpect(status().isForbidden())
                .andReturn());
        assertThat(createRefused.get("errorCode").asText()).isEqualTo("ACCESS_DENIED");

        JsonNode patchRefused = bodyOf(mockMvc.perform(patch("/api/follow-ups/" + followUpId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(statusJson("COMPLETED"))
                        .session(doctor))
                .andExpect(status().isForbidden())
                .andReturn());
        assertThat(patchRefused.get("errorCode").asText()).isEqualTo("ACCESS_DENIED");

        JsonNode listRefused = bodyOf(mockMvc.perform(
                        get("/api/subjects/" + subjectId + "/follow-ups").session(doctor))
                .andExpect(status().isForbidden())
                .andReturn());
        assertThat(listRefused.get("errorCode").asText()).isEqualTo("ACCESS_DENIED");

        assertThat(dbStatus(followUpId)).as("no refused call may touch the row").isEqualTo("PLANNED");
    }

    /** Scenario 7: batch follow-up is idempotent and keeps partial success rows. */
    @Test
    void batchFollowUpIsIdempotentAndReportsPartialFailure() throws Exception {
        MockHttpSession admin = login("admin");
        String key = "batch-" + UUID.randomUUID();
        String request = batchJson();

        JsonNode first = bodyOf(mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request)
                        .session(admin))
                .andExpect(status().isOk())
                .andReturn());

        JsonNode firstResults = first.get("data").get("results");
        assertThat(first.get("data").get("replayed").asBoolean()).isFalse();
        assertThat(firstResults.size()).isEqualTo(2);
        assertThat(firstResults.get(0).get("success").asBoolean()).isTrue();
        assertThat(firstResults.get(1).get("success").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM follow_up_plan WHERE subject_id = ?", Integer.class, subjectId))
                .isEqualTo(1);

        JsonNode replay = bodyOf(mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request)
                        .session(admin))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(replay.get("data").get("replayed").asBoolean()).isTrue();
        assertThat(replay.get("data").get("results").size()).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM follow_up_plan WHERE subject_id = ?", Integer.class, subjectId))
                .isEqualTo(1);
    }

    /** Scenario 8: the key is reserved before any follow-up row is created. */
    @Test
    void batchFollowUpReservationPreventsDuplicatePlans() throws Exception {
        MockHttpSession admin = login("admin");
        String key = "batch-reserved-" + UUID.randomUUID();
        Long adminId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username='admin'", Long.class);
        jdbc.update(
                "INSERT INTO follow_up_batch_operation"
                        + " (id,idempotency_key,created_by,created_at,result_json) VALUES (?,?,?,?,NULL)",
                UUID.randomUUID().toString(), key, adminId, LocalDateTime.now());
        int before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM follow_up_plan WHERE subject_id = ?", Integer.class, subjectId);

        JsonNode refused = bodyOf(mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(batchJson())
                        .session(admin))
                .andExpect(status().isConflict())
                .andReturn());
        assertThat(refused.get("errorCode").asText()).isEqualTo("TASK_STATE_CONFLICT");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM follow_up_plan WHERE subject_id = ?", Integer.class, subjectId))
                .isEqualTo(before);
    }

    @Test
    void batchReschedulesOnlySelectedOverdueRevisionAndPreservesPartialFailures() throws Exception {
        MockHttpSession admin = login("admin");
        long selected = overdueFollowUp(admin);
        long stale = overdueFollowUp(admin);
        jdbc.update("UPDATE follow_up_plan SET appointment_revision=1 WHERE id=?", stale);
        String key = "reschedule-" + UUID.randomUUID();
        String request = rescheduleJson(selected, stale);

        JsonNode result = bodyOf(mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(request).session(admin))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(result.at("/results/0/followUpId").asLong()).isEqualTo(selected);
        assertThat(result.at("/results/0/success").asBoolean()).isTrue();
        assertThat(result.at("/results/1/followUpId").asLong()).isEqualTo(stale);
        assertThat(result.at("/results/1/success").asBoolean()).isFalse();
        assertThat(result.at("/results/1/error").asText()).contains("已更新");
        assertThat(revision(selected)).isEqualTo(1);
        assertThat(revision(stale)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM follow_up_plan WHERE subject_id=?", Integer.class, subjectId))
                .isEqualTo(2);

        JsonNode replay = bodyOf(mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(request).session(admin))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(replay.path("replayed").asBoolean()).isTrue();
        assertThat(replay.path("results")).isEqualTo(result.path("results"));
        mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(request.replace("认知量表复查", "新目的")).session(admin))
                .andExpect(status().isConflict());
    }

    @Test
    void receiptWriteFailureRollsBackOnlyCurrentItemAndSameKeyCanResume() throws Exception {
        MockHttpSession admin = login("admin");
        long first = overdueFollowUp(admin);
        long second = overdueFollowUp(admin);
        String key = "receipt-failure-" + UUID.randomUUID();
        String request = rescheduleJson(first, second);
        jdbc.execute("ALTER TABLE follow_up_batch_operation ADD CONSTRAINT test_intact_receipt "
                + "CHECK (idempotency_key <> '" + key + "' OR result_json IS NULL "
                + "OR result_json NOT LIKE '%\"index\":1%')");
        try {
            mockMvc.perform(post("/api/follow-ups/batch")
                            .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                            .content(request).session(admin))
                    .andExpect(status().isInternalServerError());
            assertThat(revision(first)).isEqualTo(1);
            assertThat(revision(second)).isZero();
            String prefix = jdbc.queryForObject("SELECT result_json FROM follow_up_batch_operation WHERE idempotency_key=?",
                    String.class, key);
            assertThat(objectMapper.readTree(prefix).size()).isEqualTo(1);
        } finally {
            jdbc.execute("ALTER TABLE follow_up_batch_operation DROP CONSTRAINT test_intact_receipt");
        }
        JsonNode resumed = bodyOf(mockMvc.perform(post("/api/follow-ups/batch")
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                        .content(request).session(admin))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(resumed.path("replayed").asBoolean()).isTrue();
        assertThat(resumed.at("/results/0/success").asBoolean()).isTrue();
        assertThat(resumed.at("/results/1/success").asBoolean()).isTrue();
        assertThat(revision(first)).isEqualTo(1);
        assertThat(revision(second)).isEqualTo(1);
    }

    private String rescheduleJson(long... ids) throws Exception {
        String newTime = Instant.now().plus(7, ChronoUnit.DAYS).toString();
        var items = java.util.Arrays.stream(ids).mapToObj(id -> Map.of(
                "subjectId", subjectId, "followUpId", id, "appointmentRevision", 0,
                "scheduledAt", newTime, "purpose", "认知量表复查")).toList();
        return objectMapper.writeValueAsString(Map.of("items", items));
    }

    private long overdueFollowUp(MockHttpSession session) throws Exception {
        long id = createFollowUp(session);
        jdbc.update("UPDATE follow_up_plan SET scheduled_at=? WHERE id=?",
                java.sql.Timestamp.from(Instant.now().minus(2, ChronoUnit.DAYS)), id);
        return id;
    }

    private long revision(long id) {
        return jdbc.queryForObject("SELECT appointment_revision FROM follow_up_plan WHERE id=?", Long.class, id);
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private String batchJson() throws Exception {
        Map<String, Object> valid = new LinkedHashMap<>();
        valid.put("subjectId", subjectId);
        valid.put("scheduledAt", Instant.now().plus(30, ChronoUnit.DAYS).toString());
        valid.put("purpose", "批量随访");
        Map<String, Object> invalid = new LinkedHashMap<>(valid);
        invalid.put("subjectId", 999_999_999L);
        return objectMapper.writeValueAsString(Map.of("items", List.of(valid, invalid)));
    }

    private long createFollowUp(MockHttpSession session) throws Exception {
        JsonNode body = bodyOf(mockMvc.perform(post("/api/follow-ups")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createJson("M12 复诊"))
                        .session(session))
                .andExpect(status().isOk())
                .andReturn());
        return body.get("data").get("id").asLong();
    }

    private String dbStatus(long followUpId) {
        return jdbc.queryForObject(
                "SELECT status FROM follow_up_plan WHERE id = ?", String.class, followUpId);
    }

    private String createJson(String purpose) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("subjectId", subjectId);
        body.put("scheduledAt", Instant.now().plus(30, ChronoUnit.DAYS).toString());
        body.put("purpose", purpose);
        return objectMapper.writeValueAsString(body);
    }

    private String statusJson(String status) throws Exception {
        return objectMapper.writeValueAsString(Map.of("status", status));
    }

    private MockHttpSession login(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("username", username, "password", DEMO_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).as("login %s must establish a session", username).isNotNull();
        return session;
    }

    private JsonNode bodyOf(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
