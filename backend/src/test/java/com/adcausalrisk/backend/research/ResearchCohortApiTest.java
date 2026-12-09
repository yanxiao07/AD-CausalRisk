package com.adcausalrisk.backend.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

import java.nio.charset.StandardCharsets;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResearchCohortApiTest {
    private static final String PASSWORD = "DemoPass!2026";
    private static final String PROJECT = "COHORT-API";
    private static final String SUBJECT = "CARE-COHORT-001";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ValidationPredictionIndex predictionIndex;

    private long adminId;
    private long doctorId;
    private long researcherId;
    private long subjectId;
    private long snapshotId;
    private long taskId;
    private long auditFloor;

    @BeforeEach
    void setUp() {
        auditFloor = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM audit_log", Long.class);
        adminId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='admin'", Long.class);
        doctorId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='doctor'", Long.class);
        researcherId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='researcher'", Long.class);
        jdbc.update("""
                INSERT INTO subject (subject_code,alias,status,data_version,created_at)
                VALUES (?,?, 'ACTIVE','care-cohort-api',CURRENT_TIMESTAMP)
                """, SUBJECT, "队列测试档案");
        subjectId = jdbc.queryForObject("SELECT id FROM subject WHERE subject_code=?", Long.class, SUBJECT);
        jdbc.update("""
                INSERT INTO research_project
                    (project_code,name,status,ethics_ref,approval_expires_at,created_by,created_at,updated_at)
                VALUES (?,?,'ACTIVE','ETHICS-COHORT',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, PROJECT, "队列构建测试项目", LocalDate.now().plusYears(1), adminId);
        jdbc.update("""
                INSERT INTO research_project_member
                    (project_code,user_id,member_role,active,added_by,added_at)
                VALUES (?,?,'RESEARCHER',TRUE,?,CURRENT_TIMESTAMP)
                """, PROJECT, researcherId, adminId);
        String digest = "a".repeat(64);
        String request = """
                {"indexDate":"2024-01-01","features":{
                  "age_years":{"value":72},"education_years":{"value":12},
                  "mmse":{"value":26},"cdr_sb":{"value":0.5},
                  "cdr_global":{"value":1},"adas__total13":{"value":20},"faq__faqtotal":{"value":8}}}
                """;
        String model = """
                {"family":"logistic","specification":"seven","artifactSha256":"%s"}
                """.formatted(digest);
        jdbc.update("""
                INSERT INTO research_table_snapshot
                    (subject_id,authorized_user_id,request_json,wire_sha256,request_sha256,model_json,
                     data_scope,input_sha256,context_sha256,doctor_handoff)
                VALUES (?,?,?,?,?,?, 'CONSTRUCTED_VALIDATION', ?, ?, TRUE)
                """, subjectId, doctorId, request, digest, digest, model, digest, digest);
        snapshotId = jdbc.queryForObject("SELECT MAX(id) FROM research_table_snapshot", Long.class);
        jdbc.update("""
                INSERT INTO research_table_task
                    (snapshot_id,run_id,status,result_json,created_at,updated_at)
                VALUES (?,?, 'COMPLETED', ?, CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, snapshotId, "run-cohort-" + UUID.randomUUID(),
                "{\"prediction\":{\"adCif24m\":0.19},\"clinicalUse\":false}");
        taskId = jdbc.queryForObject("SELECT MAX(id) FROM research_table_task", Long.class);
        jdbc.update("""
                INSERT INTO validation_case_prediction
                    (subject_id,artifact_sha256,snapshot_id,risk,input_sha256,clinical_use,created_at)
                VALUES (?,?,?,?,?,FALSE,CURRENT_TIMESTAMP)
                """, subjectId, digest, snapshotId, new BigDecimal("0.19"), digest);
        jdbc.update("""
                INSERT INTO patient_consent_record
                    (subject_id,user_id,research_use,follow_up_contact,recorded_at)
                VALUES (?,?,TRUE,TRUE,CURRENT_TIMESTAMP)
                """, subjectId, adminId);
        jdbc.update("""
                INSERT INTO validation_cohort_enrollment
                    (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                     review_status,reviewed_by,reviewed_at,consent_record_id)
                VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP,'APPROVED',?,CURRENT_TIMESTAMP,
                    (SELECT MAX(id) FROM patient_consent_record WHERE subject_id=?))
                """, UUID.randomUUID().toString(), PROJECT, subjectId, researcherId,
                "ETHICS-COHORT", adminId, adminId, subjectId);
        jdbc.update("""
                INSERT INTO validation_follow_up
                    (outcome,observed_date,source_ref,loss_reason,last_confirmed_date,
                     recorded_by,recorded_at,subject_id)
                VALUES ('UNKNOWN',?,'队列测试', 'LOST_TO_FOLLOW_UP', ?, ?, CURRENT_TIMESTAMP, ?)
                """, LocalDate.now().minusMonths(1), LocalDate.now().minusMonths(1), doctorId, subjectId);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM validation_case_prediction WHERE subject_id=?", subjectId);
        jdbc.update("DELETE FROM research_cohort_case WHERE subject_id=?", subjectId);
        jdbc.update("DELETE FROM research_cohort_version WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM validation_follow_up WHERE subject_id=?", subjectId);
        jdbc.update("DELETE FROM validation_cohort_enrollment WHERE subject_id=?", subjectId);
        jdbc.update("DELETE FROM patient_consent_record WHERE subject_id=?", subjectId);
        jdbc.update("DELETE FROM research_table_task WHERE snapshot_id=?", snapshotId);
        jdbc.update("DELETE FROM research_table_snapshot WHERE subject_id=?", subjectId);
        jdbc.update("DELETE FROM research_project_member WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_project WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM subject WHERE id=?", subjectId);
        jdbc.update("DELETE FROM audit_log WHERE id>?", auditFloor);
    }

    @Test
    void freezeIsImmutableAndCompletenessOnlyExposesDeidentifiedCounts() throws Exception {
        MockHttpSession researcher = login("researcher");
        MvcResult projects = mockMvc.perform(get("/api/research/projects").session(researcher))
                .andExpect(status().isOk()).andReturn();
        assertThat(body(projects).get("data").toString()).contains(PROJECT);

        String criteria = """
                {"minAdRisk":0.10,"maxAdRisk":0.30,"includeStatuses":["COMPLETED"],
                 "excludeStatuses":[],"includeOutcomes":[],"excludeOutcomes":[],"followUpDueOnly":false}
                """;
        Map<String,Object> previewRequest = new LinkedHashMap<>();
        previewRequest.put("name", "基线队列");
        previewRequest.put("criteria", json.readTree(criteria));
        MvcResult preview = performJson(post("/api/research/projects/" + PROJECT + "/cohorts/preview"),
                previewRequest, researcher).andExpect(status().isOk()).andReturn();
        assertThat(body(preview).get("data").get("caseCount").asInt()).isEqualTo(1);

        MvcResult created = performJson(post("/api/research/projects/" + PROJECT + "/cohorts"),
                previewRequest, researcher).andExpect(status().isOk()).andReturn();
        String cohortId = body(created).get("data").get("id").asText();
        MvcResult frozen = mockMvc.perform(post("/api/research/projects/" + PROJECT + "/cohorts/"
                + cohortId + "/freeze").session(researcher)).andExpect(status().isOk()).andReturn();
        assertThat(body(frozen).get("data").get("status").asText()).isEqualTo("FROZEN");
        assertThat(body(frozen).get("data").get("frozenCaseCount").asInt()).isEqualTo(1);

        org.springframework.test.web.servlet.ResultActions update = performJson(
                put("/api/research/projects/" + PROJECT + "/cohorts/" + cohortId),
                previewRequest, researcher);
        update.andExpect(status().isConflict());

        MvcResult completeness = mockMvc.perform(get("/api/research/projects/" + PROJECT + "/completeness")
                .param("cohortId", cohortId).session(researcher)).andExpect(status().isOk()).andReturn();
        JsonNode data = body(completeness).get("data");
        assertThat(data.get("eligible").asInt()).isEqualTo(1);
        assertThat(data.get("unknown").asInt()).isEqualTo(1);
        assertThat(data.get("followUpDue").asInt()).isEqualTo(1);
        assertThat(data.get("lostByReason").toString()).contains("LOST_TO_FOLLOW_UP");
        String raw = completeness.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain(SUBJECT).doesNotContain("0.19").doesNotContain("mmse")
                .doesNotContain("age_years");

        Map<String,Object> newDraft = new LinkedHashMap<>();
        newDraft.put("name", "高风险子队列");
        newDraft.put("criteria", json.readTree("""
                {"minAdRisk":0.50,"maxAdRisk":null,"includeStatuses":[],"excludeStatuses":[],
                 "includeOutcomes":[],"excludeOutcomes":[],"followUpDueOnly":false}
                """));
        MvcResult v2 = performJson(post("/api/research/projects/" + PROJECT + "/cohorts"), newDraft, researcher)
                .andExpect(status().isOk()).andReturn();
        String v2Id = body(v2).get("data").get("id").asText();
        mockMvc.perform(post("/api/research/projects/" + PROJECT + "/cohorts/" + v2Id + "/freeze")
                .session(researcher)).andExpect(status().isOk());

        MvcResult v1After = mockMvc.perform(get("/api/research/projects/" + PROJECT + "/completeness")
                .param("cohortId", cohortId).session(researcher)).andExpect(status().isOk()).andReturn();
        assertThat(body(v1After).get("data").get("eligible").asInt()).isEqualTo(1);
    }

    @Test
    void multipleArtifactPredictionsYieldOneCohortCaseAndOnePreviewCase() throws Exception {
        String digestB = "b".repeat(64);
        jdbc.update("""
                INSERT INTO validation_case_prediction
                    (subject_id,artifact_sha256,snapshot_id,risk,input_sha256,clinical_use,created_at)
                VALUES (?,?,?,?,?,FALSE,CURRENT_TIMESTAMP)
                """, subjectId, digestB, snapshotId, new BigDecimal("0.21"), digestB);

        MockHttpSession researcher = login("researcher");
        MvcResult page = mockMvc.perform(get("/api/research/validation-cohort")
                .session(researcher)).andExpect(status().isOk()).andReturn();
        JsonNode data = body(page).get("data");
        assertThat(data.get("total").asLong()).isEqualTo(1);
        assertThat(data.get("items").size()).isEqualTo(1);

        Map<String,Object> request = new LinkedHashMap<>();
        request.put("name", "双 artifact 队列");
        request.put("criteria", json.readTree("""
                {"minAdRisk":null,"maxAdRisk":null,"includeStatuses":[],
                 "excludeStatuses":[],"includeOutcomes":[],"excludeOutcomes":[],
                 "followUpDueOnly":false}
                """));
        MvcResult preview = performJson(post("/api/research/projects/" + PROJECT + "/cohorts/preview"),
                request, researcher).andExpect(status().isOk()).andReturn();
        assertThat(body(preview).get("data").get("caseCount").asInt()).isEqualTo(1);
    }

    @Test
    void backfillIndexesCompletedTasksCreatedBeforeV42() throws Exception {
        Path fixtures = Path.of("../docs/contracts/examples/research-table-agent");
        String request = Files.readString(fixtures.resolve("request-seven.json"));
        JsonNode report = json.readTree(Files.readString(fixtures.resolve("response-seven.json")));
        JsonNode binding = report.path("binding");
        jdbc.update("""
                UPDATE research_table_snapshot SET request_json=?, wire_sha256=?, request_sha256=?,
                    model_json=?, input_sha256=?, context_sha256=? WHERE id=?
                """, request, ResearchTableProtocol.sha256(request.getBytes(StandardCharsets.UTF_8)),
                report.path("requestSha256").asText(), report.path("model").toString(),
                binding.path("inputSha256").asText(), binding.path("trustedContextSha256").asText(), snapshotId);
        jdbc.update("UPDATE research_table_task SET run_id=?, result_json=? WHERE id=?",
                report.path("runId").asText(), report.toString(), taskId);
        jdbc.update("DELETE FROM validation_case_prediction WHERE snapshot_id=?", snapshotId);
        predictionIndex.recoverMissing();
        Long indexed = jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_case_prediction WHERE snapshot_id=?
                """, Long.class, snapshotId);
        assertThat(indexed).isEqualTo(1);
    }

    private org.springframework.test.web.servlet.ResultActions performJson(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
            Object body, MockHttpSession session) throws Exception {
        return mockMvc.perform(builder.contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)).session(session));
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private MockHttpSession login(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}
