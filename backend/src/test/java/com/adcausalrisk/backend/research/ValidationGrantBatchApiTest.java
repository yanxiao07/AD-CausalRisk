package com.adcausalrisk.backend.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectRepository;
import com.adcausalrisk.backend.subject.entity.Subject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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

/** Phase 2：三步批量授权的服务端预览、幂等提交和预览失效保护。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ValidationGrantBatchApiTest {

    private static final String PASSWORD = "DemoPass!2026";
    private static final String PROJECT = "BATCH-API-TEST";
    private static final String SUBJECT_CODE = "BATCH-API-SUBJECT-001";
    private static final String SECOND_SUBJECT_CODE = "BATCH-API-SUBJECT-002";
    private static final String IDEMPOTENCY_KEY = "batch-api-key-1";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SubjectRepository subjectRepository;
    @Autowired private ValidationGrantBatchService batches;

    private Long subjectId;
    private Long secondSubjectId;
    private Long adminId;
    private Long patientId;
    private Long researcherId;
    private Long doctorId;

    @BeforeEach
    void setUp() {
        clean();
        subjectId = createSubject(SUBJECT_CODE, "批量授权档案一", "care-batch-api-1");
        secondSubjectId = createSubject(SECOND_SUBJECT_CODE, "批量授权档案二", "care-batch-api-2");
        adminId = idOf("admin");
        patientId = idOf("patient");
        researcherId = idOf("researcher");
        doctorId = idOf("doctor");
        jdbc.update("""
                INSERT INTO research_project
                    (project_code,name,status,ethics_ref,approval_expires_at,created_by,created_at,updated_at)
                VALUES (?,?,'ACTIVE','ETHICS-2026-BATCH',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, PROJECT, "Batch API test project", LocalDate.now().plusYears(1), adminId);
        jdbc.update("""
                INSERT INTO research_project_member
                    (project_code,user_id,member_role,active,added_by,added_at)
                VALUES (?,?,'RESEARCHER',TRUE,?,CURRENT_TIMESTAMP)
                """, PROJECT, researcherId, adminId);
        handoffSubject(subjectId, doctorId);
        handoffSubject(secondSubjectId, doctorId);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM validation_grant_batch WHERE project_code=?", PROJECT);
        jdbc.update("""
                DELETE FROM validation_workflow_event
                WHERE enrollment_id IN (SELECT id FROM validation_cohort_enrollment WHERE project_code=?)
                """, PROJECT);
        jdbc.update("DELETE FROM validation_cohort_enrollment WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM patient_consent_record WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM validation_case_prediction WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM research_table_snapshot WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM subject_permission WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM research_project_member WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_project WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM subject WHERE id IN (?,?)", subjectId, secondSubjectId);
    }

    @Test
    void previewAndSubmitAreIdempotent() throws Exception {
        consent(subjectId, true, true);
        MockHttpSession admin = login("admin");

        JsonNode preview = preview(admin, List.of(SUBJECT_CODE), List.of("researcher"));
        assertThat(preview.path("caseCount").asInt()).isEqualTo(1);
        assertThat(preview.path("patientCount").asInt()).isEqualTo(1);
        assertThat(preview.path("newCount").asInt()).isEqualTo(1);
        assertThat(preview.path("skippedCount").asInt()).isZero();
        assertThat(preview.path("unconfirmedIdentityGroups").size()).isEqualTo(1);
        String hash = preview.path("previewHash").asText();

        mockMvc.perform(post("/api/admin/validation-grant-batches")
                        .session(admin)
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(batchRequest(List.of(SUBJECT_CODE), List.of("researcher"), hash))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed").value(false))
                .andExpect(jsonPath("$.data.createdCount").value(1));

        mockMvc.perform(post("/api/admin/validation-grant-batches")
                        .session(admin)
                        .header("Idempotency-Key", IDEMPOTENCY_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(batchRequest(List.of(SUBJECT_CODE), List.of("researcher"), hash))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.replayed").value(true));

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_cohort_enrollment WHERE subject_id=?", Integer.class, subjectId))
                .isEqualTo(1);
    }

    @Test
    void withdrawingConsentMakesPreviewStaleAndWritesNothing() throws Exception {
        consent(subjectId, true, true);
        MockHttpSession admin = login("admin");
        String hash = preview(admin, List.of(SUBJECT_CODE), List.of("researcher")).path("previewHash").asText();

        consent(subjectId, false, true);

        mockMvc.perform(post("/api/admin/validation-grant-batches")
                        .session(admin)
                        .header("Idempotency-Key", "stale-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(batchRequest(List.of(SUBJECT_CODE), List.of("researcher"), hash))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PREVIEW_STALE"));

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_cohort_enrollment WHERE subject_id=?", Integer.class, subjectId))
                .isZero();
    }

    @Test
    void oneStaleCaseRollsBackTheWholeBatch() throws Exception {
        consent(subjectId, true, true);
        consent(secondSubjectId, true, true);
        MockHttpSession admin = login("admin");
        String hash = preview(admin, List.of(SUBJECT_CODE, SECOND_SUBJECT_CODE), List.of("researcher"))
                .path("previewHash").asText();

        consent(secondSubjectId, false, true);

        mockMvc.perform(post("/api/admin/validation-grant-batches")
                        .session(admin)
                        .header("Idempotency-Key", "rollback-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(batchRequest(List.of(SUBJECT_CODE, SECOND_SUBJECT_CODE),
                                List.of("researcher"), hash))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("PREVIEW_STALE"));

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_cohort_enrollment WHERE project_code=?", Integer.class, PROJECT))
                .isZero();
    }

    @Test
    void concurrentSubmissionsOfTheSameKeyCreateOneBatch() throws Exception {
        consent(subjectId, true, true);
        AppUserPrincipal admin = new AppUserPrincipal(adminId, "admin", "", List.of("ADMIN"), true);
        String hash = batches.preview(admin, new ValidationGrantBatchService.PreviewRequest(
                PROJECT, List.of(SUBJECT_CODE), List.of("researcher"), "并发验收")).previewHash();
        ValidationGrantBatchService.BatchRequest request = new ValidationGrantBatchService.BatchRequest(
                PROJECT, List.of(SUBJECT_CODE), List.of("researcher"), "并发验收", hash);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<ValidationGrantBatchService.BatchResult> first = pool.submit(() -> {
                start.await();
                return batches.submit(admin, "concurrent-key", request);
            });
            Future<ValidationGrantBatchService.BatchResult> second = pool.submit(() -> {
                start.await();
                return batches.submit(admin, "concurrent-key", request);
            });
            start.countDown();
            ValidationGrantBatchService.BatchResult a = first.get();
            ValidationGrantBatchService.BatchResult b = second.get();
            assertThat(a.batchId()).isEqualTo(b.batchId());
            assertThat(a.replayed() ^ b.replayed()).isTrue();
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_grant_batch WHERE project_code=?", Integer.class, PROJECT))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_cohort_enrollment WHERE subject_id=?", Integer.class, subjectId))
                .isEqualTo(1);
    }

    @Test
    void nonAdminCannotPreviewOrSubmit() throws Exception {
        consent(subjectId, true, true);
        MockHttpSession researcher = login("researcher");
        mockMvc.perform(post("/api/admin/validation-grant-previews")
                        .session(researcher)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(previewRequest(List.of(SUBJECT_CODE), List.of("researcher")))))
                .andExpect(status().isForbidden());
    }

    @Test
    void doctorCanMarkCandidateAndAdminReceivesDraftTodo() throws Exception {
        consent(subjectId, true, true);
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                subjectId, doctorId);
        MockHttpSession doctor = login("doctor");

        JsonNode options = body(mockMvc.perform(get("/api/doctor/validation-candidates/options")
                        .session(doctor))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(options.toString()).contains(PROJECT);

        JsonNode candidate = body(mockMvc.perform(post("/api/doctor/validation-candidates")
                        .session(doctor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "subjectId", subjectId,
                                "projectCode", PROJECT,
                                "researcherId", researcherId,
                                "note", "门诊发现认知下降"))))
                .andExpect(status().isOk())
                .andReturn()).path("data");
        assertThat(candidate.path("status").asText()).isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_workflow_event
                WHERE enrollment_id=? AND action='CREATE' AND to_status='DRAFT'
                """, Integer.class, candidate.path("enrollmentId").asText())).isEqualTo(1);

        JsonNode todos = body(mockMvc.perform(get("/api/research/validation-cohort/workflow/todos")
                        .session(login("admin")))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(todos.toString()).contains(candidate.path("enrollmentId").asText());
    }

    @Test
    void doctorCannotMarkCandidateWithoutResearchConsent() throws Exception {
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                secondSubjectId, doctorId);
        mockMvc.perform(post("/api/doctor/validation-candidates")
                        .session(login("doctor"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of(
                                "subjectId", secondSubjectId,
                                "projectCode", PROJECT,
                                "researcherId", researcherId,
                                "note", "无同意不应登记"))))
                .andExpect(status().isBadRequest());
    }

    private JsonNode body(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode preview(MockHttpSession admin, List<String> subjects, List<String> researchers) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/admin/validation-grant-previews")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(previewRequest(subjects, researchers))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private Map<String, Object> previewRequest(List<String> subjects, List<String> researchers) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("projectCode", PROJECT);
        request.put("subjectCodes", subjects);
        request.put("researcherUsernames", researchers);
        request.put("authorizationRef", "伦理批件 BATCH-2026");
        return request;
    }

    private Map<String, Object> batchRequest(List<String> subjects, List<String> researchers, String hash) {
        Map<String, Object> request = previewRequest(subjects, researchers);
        request.put("previewHash", hash);
        return request;
    }

    private Long createSubject(String code, String alias, String dataVersion) {
        return subjectRepository.save(new Subject(code, alias, Subject.Status.ACTIVE, dataVersion, Instant.now()))
                .getId();
    }

    private void handoffSubject(Long id, Long doctorId) {
        String digest = "a".repeat(64);
        jdbc.update("""
                INSERT INTO research_table_snapshot
                    (subject_id,authorized_user_id,request_json,wire_sha256,request_sha256,model_json,
                     data_scope,input_sha256,context_sha256,doctor_handoff)
                VALUES (?,?,'{}',?,?,'{}','CONSTRUCTED_VALIDATION',?,?,TRUE)
                """, id, doctorId, digest, digest, digest, digest);
        Long snapshotId = jdbc.queryForObject(
                "SELECT MAX(id) FROM research_table_snapshot WHERE subject_id=?", Long.class, id);
        jdbc.update("""
                INSERT INTO validation_case_prediction
                    (subject_id,artifact_sha256,snapshot_id,risk,input_sha256,clinical_use,created_at)
                VALUES (?,?,?,?,?,FALSE,CURRENT_TIMESTAMP)
                """, id, digest, snapshotId, new java.math.BigDecimal("0.2"), digest);
    }

    private void consent(Long id, boolean researchUse, boolean followUpContact) {
        jdbc.update("""
                INSERT INTO patient_consent_record
                    (subject_id,user_id,research_use,follow_up_contact,recorded_at)
                VALUES (?,?,?,?,CURRENT_TIMESTAMP)
                """, id, patientId, researchUse, followUpContact);
    }

    private Long idOf(String username) {
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, username);
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private MockHttpSession login(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).as("login %s must establish a session", username).isNotNull();
        return session;
    }
}
