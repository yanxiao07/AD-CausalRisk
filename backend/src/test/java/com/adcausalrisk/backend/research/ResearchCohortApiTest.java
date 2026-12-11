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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResearchCohortApiTest {
    private static final String PASSWORD = "DemoPass!2026";
    private static final String PROJECT = "COHORT-API";
    private static final String SUBJECT = "CARE-COHORT-001";
    private static final String ARTIFACT = "a".repeat(64);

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
    private long secondSubjectId;
    private long auditFloor;

    @BeforeEach
    void setUp() throws Exception {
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
        var saved = ValidationPredictionFixture.save(jdbc, json, subjectId, doctorId, ARTIFACT);
        snapshotId = saved.snapshotId();
        taskId = saved.taskId();
        predictionIndex.index(taskId);
        enroll(subjectId);
        jdbc.update("""
                INSERT INTO validation_follow_up
                    (outcome,observed_date,source_ref,loss_reason,last_confirmed_date,
                     recorded_by,recorded_at,subject_id)
                VALUES ('UNKNOWN',?,'队列测试', 'LOST_TO_FOLLOW_UP', ?, ?, CURRENT_TIMESTAMP, ?)
                """, LocalDate.now().minusMonths(1), LocalDate.now().minusMonths(1), doctorId, subjectId);
    }

    private void enroll(long subject) {
        jdbc.update("""
                INSERT INTO patient_consent_record
                    (subject_id,user_id,research_use,follow_up_contact,recorded_at)
                VALUES (?,?,TRUE,TRUE,CURRENT_TIMESTAMP)
                """, subject, adminId);
        jdbc.update("""
                INSERT INTO validation_cohort_enrollment
                    (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                     review_status,reviewed_by,reviewed_at,consent_record_id)
                VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP,'APPROVED',?,CURRENT_TIMESTAMP,
                    (SELECT MAX(id) FROM patient_consent_record WHERE subject_id=?))
                """, UUID.randomUUID().toString(), PROJECT, subject, researcherId,
                "ETHICS-COHORT", adminId, adminId, subject);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM validation_cohort_report WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_cohort_case WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM research_cohort_version WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM validation_case_prediction WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM validation_follow_up WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM validation_cohort_enrollment WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM patient_consent_record WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("""
                DELETE FROM research_table_task WHERE snapshot_id IN (
                    SELECT id FROM research_table_snapshot WHERE subject_id IN (?,?))
                """, subjectId, secondSubjectId);
        jdbc.update("DELETE FROM research_table_snapshot WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM subject_permission WHERE subject_id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM research_project_member WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_project WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM subject WHERE id IN (?,?)", subjectId, secondSubjectId);
        jdbc.update("DELETE FROM audit_log WHERE id>?", auditFloor);
    }

    @Test
    void freezeIsImmutableAndCompletenessOnlyExposesDeidentifiedCounts() throws Exception {
        MockHttpSession researcher = login("researcher");
        MvcResult projects = mockMvc.perform(get("/api/research/projects").session(researcher))
                .andExpect(status().isOk()).andReturn();
        assertThat(body(projects).get("data").toString()).contains(PROJECT);

        String criteria = """
                {"minAdRisk":0.50,"maxAdRisk":0.65,"includeStatuses":["COMPLETED"],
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
        assertThat(raw).doesNotContain(SUBJECT).doesNotContain("0.59519").doesNotContain("mmse")
                .doesNotContain("age_years");

        Map<String,Object> newDraft = new LinkedHashMap<>();
        newDraft.put("name", "高风险子队列");
        newDraft.put("criteria", json.readTree("""
                {"minAdRisk":0.70,"maxAdRisk":null,"includeStatuses":[],"excludeStatuses":[],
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
        var second = ValidationPredictionFixture.save(jdbc, json, subjectId, doctorId, "b".repeat(64));
        predictionIndex.index(second.taskId());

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
        jdbc.update("DELETE FROM validation_case_prediction WHERE snapshot_id=?", snapshotId);
        predictionIndex.recoverMissing();
        Long indexed = jdbc.queryForObject("""
                SELECT COUNT(*) FROM validation_case_prediction WHERE snapshot_id=?
                """, Long.class, snapshotId);
        assertThat(indexed).isEqualTo(1);
    }

    @Test
    void conflictingIndexIsExcludedFromQueueAndReportsWithoutRewritingHistory() throws Exception {
        jdbc.update("""
                INSERT INTO subject (subject_code,alias,status,data_version,created_at)
                VALUES ('CARE-COHORT-002','Second synthetic case','ACTIVE','care-cohort-api',CURRENT_TIMESTAMP)
                """);
        secondSubjectId = jdbc.queryForObject("SELECT id FROM subject WHERE subject_code='CARE-COHORT-002'",
                Long.class);
        var normal = ValidationPredictionFixture.save(jdbc, json, secondSubjectId, doctorId, ARTIFACT);
        predictionIndex.index(normal.taskId());
        enroll(secondSubjectId);

        jdbc.update("INSERT INTO subject_permission (subject_id,user_id,permission_type) VALUES (?,?,'VIEW')",
                subjectId, doctorId);
        var doctor = login("doctor");
        var researcher = login("researcher");
        String reports = "/api/research/validation-cohort/report";
        String originalReport = "/api/research/table-assessment-tasks/reports/" + taskId;
        var scope = Map.of("project", PROJECT, "artifactSha256", ARTIFACT);
        JsonNode original = body(mockMvc.perform(get(originalReport).session(doctor))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertIndexStatus(originalReport, doctor, "INDEXED");

        var queueBefore = body(mockMvc.perform(get("/api/research/validation-cohort").session(researcher))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(queueBefore.path("total").asInt()).isEqualTo(2);
        JsonNode historical = body(performJson(post(reports), scope, researcher)
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(historical.path("includedCases").asInt()).isEqualTo(2);
        String historicalId = historical.path("id").asText();
        var originalStoredReport = storedValidationReport(historicalId);

        String cohorts = "/api/research/projects/" + PROJECT + "/cohorts";
        var draft = Map.of("name", "Prediction binding regression", "criteria", json.readTree("""
                {"minAdRisk":null,"maxAdRisk":null,"includeStatuses":[],
                 "excludeStatuses":[],"includeOutcomes":[],"excludeOutcomes":[],"followUpDueOnly":false}
                """));
        String version = body(performJson(post(cohorts), draft, researcher)
                .andExpect(status().isOk()).andReturn()).path("data").path("id").asText();
        mockMvc.perform(post(cohorts + "/" + version + "/freeze").session(researcher)).andExpect(status().isOk());

        // Same snapshot and artifact, but the value in the index contradicts the saved result.
        BigDecimal conflictingRisk = new BigDecimal("0.91");
        jdbc.update("UPDATE validation_case_prediction SET risk=? WHERE snapshot_id=?", conflictingRisk, snapshotId);
        assertIndexStatus(originalReport, doctor, "REVIEW_REQUIRED");

        var queueAfter = body(mockMvc.perform(get("/api/research/validation-cohort").session(researcher))
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(queueAfter.path("total").asInt()).isEqualTo(1);
        assertThat(queueAfter.path("items")).hasSize(1);
        assertThat(queueAfter.path("items").get(0).path("adRisk").decimalValue()).isEqualByComparingTo(normal.risk());
        assertThat(body(performJson(post(cohorts + "/preview"), draft, researcher)
                .andExpect(status().isOk()).andReturn()).at("/data/caseCount").asInt()).isEqualTo(1);
        var current = body(performJson(post(reports), scope, researcher)
                .andExpect(status().isOk()).andReturn()).path("data");
        assertThat(current.path("id").asText()).isNotEqualTo(historicalId);
        assertThat(current.path("includedCases").asInt()).isEqualTo(1);
        assertThat(body(mockMvc.perform(get(reports).param("project", PROJECT).param("artifactSha256", ARTIFACT)
                .session(researcher)).andExpect(status().isOk()).andReturn()).path("data")).isEqualTo(current);
        String normalEnrollment = jdbc.queryForObject(
                "SELECT id FROM validation_cohort_enrollment WHERE subject_id=?", String.class, secondSubjectId);
        String included = jdbc.queryForObject("SELECT enrollment_ids_json FROM validation_cohort_report WHERE id=?",
                String.class, current.path("id").asText());
        assertThat(json.readTree(included)).isEqualTo(json.createArrayNode().add(normalEnrollment));

        // Two rows referencing one snapshot are ambiguous even if one exactly matches the saved report.
        jdbc.update("""
                INSERT INTO validation_case_prediction
                    (subject_id,artifact_sha256,snapshot_id,risk,input_sha256,clinical_use,created_at)
                SELECT subject_id,?,snapshot_id,risk,input_sha256,clinical_use,created_at
                FROM validation_case_prediction WHERE snapshot_id=?
                """, "b".repeat(64), normal.snapshotId());
        assertThat(body(mockMvc.perform(get("/api/research/validation-cohort/scopes").session(researcher))
                .andExpect(status().isOk()).andReturn()).path("data")).isEmpty();
        performJson(post(reports), scope, researcher).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM validation_cohort_report WHERE project_code=?",
                Long.class, PROJECT)).isEqualTo(2L);

        predictionIndex.recoverMissing();
        assertThat(jdbc.queryForObject("SELECT risk FROM validation_case_prediction WHERE snapshot_id=?",
                BigDecimal.class, snapshotId)).isEqualByComparingTo(conflictingRisk);
        assertThat(storedValidationReport(historicalId)).isEqualTo(originalStoredReport);
        assertThat(body(mockMvc.perform(get(originalReport).session(doctor))
                .andExpect(status().isOk()).andReturn()).path("data")).isEqualTo(original);
        assertIndexStatus(originalReport, doctor, "REVIEW_REQUIRED");
    }

    private void assertIndexStatus(String report, MockHttpSession doctor, String expected) throws Exception {
        JsonNode result = body(mockMvc.perform(get(report + "/validation-index").session(doctor))
                .andExpect(status().isOk()).andReturn());
        assertThat(result.at("/data/status").asText()).isEqualTo(expected);
    }

    private Map<String, Object> storedValidationReport(String id) {
        return jdbc.queryForMap("""
                SELECT snapshot_sha256,enrollment_ids_json,report_json,created_at
                FROM validation_cohort_report WHERE id=?
                """, id);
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
