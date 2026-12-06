package com.adcausalrisk.backend.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.adcausalrisk.backend.subject.SubjectRepository;
import com.adcausalrisk.backend.subject.entity.Subject;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ValidationWorkflowApiTest {
    private static final String PASSWORD = "DemoPass!2026";
    private static final String PROJECT = "WF-API-TEST";
    private static final String SUBJECT_CODE = "WF-API-SUBJECT";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SubjectRepository subjects;

    private Long subjectId;
    private Long adminId;
    private Long researcherId;
    private Long doctorId;

    @BeforeEach
    void setUp() {
        clean();
        adminId = idOf("admin");
        researcherId = idOf("researcher");
        doctorId = idOf("doctor");
        subjectId = subjects.save(new Subject(SUBJECT_CODE, "流程验证档案", Subject.Status.ACTIVE,
                "care-wf-api", Instant.now())).getId();
        jdbc.update("""
                INSERT INTO subject_permission (subject_id,user_id,permission_type)
                VALUES (?,?,'MANAGE')
                """, subjectId, doctorId);
        jdbc.update("""
                INSERT INTO research_project
                    (project_code,name,status,ethics_ref,approval_expires_at,created_by,created_at,updated_at)
                VALUES (?,?,'ACTIVE','ETHICS-WF',?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, PROJECT, "流程测试项目", LocalDate.now().plusYears(1), adminId);
        jdbc.update("""
                INSERT INTO research_project_member
                    (project_code,user_id,member_role,active,added_by,added_at)
                VALUES (?,?,'RESEARCHER',TRUE,?,CURRENT_TIMESTAMP)
                """, PROJECT, researcherId, adminId);
        jdbc.update("""
                INSERT INTO patient_consent_record
                    (subject_id,user_id,research_use,follow_up_contact,recorded_at)
                VALUES (?,?,TRUE,TRUE,CURRENT_TIMESTAMP)
                """, subjectId, idOf("patient"));
        String digest = "a".repeat(64);
        jdbc.update("""
                INSERT INTO research_table_snapshot
                    (subject_id,authorized_user_id,request_json,wire_sha256,request_sha256,model_json,
                     data_scope,input_sha256,context_sha256,doctor_handoff)
                VALUES (?,?,'{}',?,?,'{}','CONSTRUCTED_VALIDATION',?,?,TRUE)
                """, subjectId, doctorId, digest, digest, digest, digest);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM validation_workflow_event WHERE enrollment_id IN "
                + "(SELECT id FROM validation_cohort_enrollment WHERE project_code=?)", PROJECT);
        jdbc.update("DELETE FROM validation_cohort_enrollment WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM validation_cohort_report WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_cohort_case WHERE cohort_version_id IN "
                + "(SELECT id FROM research_cohort_version WHERE project_code=?)", PROJECT);
        jdbc.update("DELETE FROM research_cohort_version WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_project_member WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_project WHERE project_code=?", PROJECT);
        jdbc.update("DELETE FROM research_table_snapshot WHERE subject_id IN "
                + "(SELECT id FROM subject WHERE subject_code=?)", SUBJECT_CODE);
        jdbc.update("DELETE FROM patient_consent_record WHERE subject_id IN "
                + "(SELECT id FROM subject WHERE subject_code=?)", SUBJECT_CODE);
        jdbc.update("DELETE FROM subject_permission WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)",
                SUBJECT_CODE);
        jdbc.update("DELETE FROM subject WHERE subject_code=?", SUBJECT_CODE);
    }

    @Test
    void adminAuthorizesPendingCaseAndCreatesResearcherTodo() throws Exception {
        String enrollmentId = enrollment("PENDING_ADMIN");
        MockHttpSession admin = login("admin");

        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("AUTHORIZE", "管理员核对批件")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.data.history[0].action").value("AUTHORIZE"))
                .andExpect(jsonPath("$.data.history[0].nextRole").value("RESEARCHER"));

        MockHttpSession researcher = login("researcher");
        MvcResult todos = mockMvc.perform(get("/api/research/validation-cohort/workflow/todos")
                        .session(researcher))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode data = json.readTree(todos.getResponse().getContentAsString()).path("data");
        assertThat(data.toString()).contains(enrollmentId).contains("START");
    }

    @Test
    void authorizeRechecksConsentAndRejectsWithdrawnResearchUse() throws Exception {
        String enrollmentId = enrollment("PENDING_ADMIN");
        jdbc.update("DELETE FROM patient_consent_record WHERE subject_id=?", subjectId);

        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("AUTHORIZE", "审核")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void doctorClosesCaseAfterReviewAndWritesAudit() throws Exception {
        String enrollmentId = enrollment("REPORTED");
        String version = frozenCohort(enrollmentId);
        String reportId = savedReport(enrollmentId, version, true);
        MockHttpSession doctor = login("doctor");

        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(doctor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("START_REVIEW", "开始复核", reportId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DOCTOR_REVIEW"));

        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(doctor)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("CLOSE", "复核完成，无异议", reportId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CLOSED"))
                .andExpect(jsonPath("$.data.history[0].actorId").value(doctorId));

        Integer audits = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE event_type='VALIDATION_WORKFLOW_CLOSE'", Integer.class);
        assertThat(audits).isPositive();
    }

    @Test
    void revokeClosesTheResearchGrantAndKeepsWorkflowHistory() throws Exception {
        String enrollmentId = enrollment("AUTHORIZED");

        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("REVOKE", "患者撤回同意")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REVOKED"));

        assertThat(jdbc.queryForObject(
                "SELECT review_status FROM validation_cohort_enrollment WHERE id=?",
                String.class, enrollmentId)).isEqualTo("REJECTED");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM validation_workflow_event WHERE enrollment_id=?",
                Integer.class, enrollmentId)).isPositive();

        mockMvc.perform(post("/api/admin/research-projects/{code}/revalidate", PROJECT)
                        .session(login("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approved").value(0))
                .andExpect(jsonPath("$.data.reviewRequired").value(0));
        assertThat(jdbc.queryForObject(
                "SELECT workflow_status FROM validation_cohort_enrollment WHERE id=?",
                String.class, enrollmentId)).isEqualTo("REVOKED");
        assertThat(jdbc.queryForObject(
                "SELECT review_status FROM validation_cohort_enrollment WHERE id=?",
                String.class, enrollmentId)).isEqualTo("REJECTED");
    }

    @Test
    void emptyReportCannotBeReviewedOrClosed() throws Exception {
        String enrollmentId = enrollment("REPORTED");
        String version = frozenCohort(enrollmentId);
        String reportId = savedReport(enrollmentId, version, false);
        transition(enrollmentId, login("doctor"), "START_REVIEW", reportId)
                .andExpect(status().isBadRequest());
    }

    @Test
    void legacyReviewAndReplacingAReportRequireReviewOfTheCurrentBoundReport() throws Exception {
        String enrollmentId = enrollment("DOCTOR_REVIEW");
        String version = frozenCohort(enrollmentId);
        String firstReport = savedReport(enrollmentId, version, true);
        MockHttpSession doctor = login("doctor");
        // The V52 state had a start event without a report/version binding.
        jdbc.update("""
                INSERT INTO validation_workflow_event
                    (enrollment_id,from_status,to_status,action,actor_id,created_at)
                VALUES (?, 'REPORTED','DOCTOR_REVIEW','START_REVIEW',?, CURRENT_TIMESTAMP)
                """, enrollmentId, doctorId);

        transition(enrollmentId, doctor, "CLOSE", firstReport).andExpect(status().isBadRequest());
        transition(enrollmentId, doctor, "START_REVIEW", firstReport).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewReport.started").value(true));

        String replacement = savedReport(enrollmentId, version, true);
        transition(enrollmentId, doctor, "CLOSE", firstReport).andExpect(status().isConflict());
        transition(enrollmentId, doctor, "CLOSE", replacement).andExpect(status().isBadRequest());
        transition(enrollmentId, doctor, "START_REVIEW", replacement).andExpect(status().isOk());
        transition(enrollmentId, doctor, "CLOSE", replacement).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("""
                SELECT report_id FROM validation_workflow_event
                WHERE enrollment_id=? AND action='CLOSE'
                """, String.class, enrollmentId)).isEqualTo(replacement);
    }

    @Test
    void reportFromADifferentFrozenVersionCannotBeReviewed() throws Exception {
        String enrollmentId = enrollment("REPORTED");
        String oldVersion = frozenCohort(enrollmentId);
        String reportId = savedReport(enrollmentId, oldVersion, true);
        frozenCohort(enrollmentId);
        transition(enrollmentId, login("doctor"), "START_REVIEW", reportId)
                .andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.ResultActions transition(
            String enrollmentId, MockHttpSession session, String action, String reportId) throws Exception {
        return mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                .session(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content(comment(action, "复核", reportId)));
    }

    private String savedReport(String enrollmentId, String version, boolean valid) throws Exception {
        String id = java.util.UUID.randomUUID().toString();
        String digest = id.replace("-", "").repeat(2);
        ValidationReportService.Bounds bounds = new ValidationReportService.Bounds(0, 1);
        var metrics = new ValidationReportService.Metrics(0.25, null, 0.5, bounds,
                new ValidationReportService.RateBounds(0, 1, false, false), bounds, 1, 0, null);
        var report = new ValidationReportService.Report(id, PROJECT, "a".repeat(64), digest,
                java.time.Instant.now(), "SAVED_CIF_24M_V1", 1, "COMPLETED", null, metrics,
                "WAITING_FOR_INDEPENDENT_COMPARISON");
        jdbc.update("""
                INSERT INTO validation_cohort_report
                    (id,researcher_id,project_code,artifact_sha256,snapshot_sha256,enrollment_ids_json,
                     report_json,created_at,cohort_version_id)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, id, researcherId, PROJECT, "a".repeat(64), digest, json.writeValueAsString(java.util.List.of(enrollmentId)),
                valid ? json.writeValueAsString(report) : "{}", java.sql.Timestamp.from(report.createdAt()), version);
        return id;
    }

    @Test
    void invalidTransitionIsRejectedWith400() throws Exception {
        String enrollmentId = enrollment("PENDING_ADMIN");
        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("CLOSE", "wrong state")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void workflowViewHidesArchiveCodeFromResearcherBeforeAuthorizationAndAfterMemberRemoval() throws Exception {
        String enrollmentId = enrollment("DRAFT");
        MvcResult doctorView = mockMvc.perform(get("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("doctor")))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json.readTree(doctorView.getResponse().getContentAsString())
                .path("data").path("subjectCode").asText()).isEqualTo(SUBJECT_CODE);

        MvcResult researcherView = mockMvc.perform(get("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("researcher")))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json.readTree(researcherView.getResponse().getContentAsString())
                .path("data").path("subjectCode").isNull()).isTrue();

        jdbc.update("UPDATE research_project_member SET active=FALSE WHERE project_code=? AND user_id=?",
                PROJECT, researcherId);
        mockMvc.perform(get("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("researcher")))
                .andExpect(status().isForbidden());
    }

    @Test
    void withdrawnConsentHidesIdentityAndBlocksFurtherWorkflow() throws Exception {
        String enrollmentId = enrollment("AUTHORIZED");
        jdbc.update("UPDATE patient_consent_record SET research_use=FALSE WHERE subject_id=?", subjectId);

        MvcResult view = mockMvc.perform(get("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("researcher")))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json.readTree(view.getResponse().getContentAsString())
                .path("data").path("subjectCode").isNull()).isTrue();

        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("researcher"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("START", "继续分析")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"));
    }

    @Test
    void nonOwnerResearcherCannotStartAnotherResearchersCase() throws Exception {
        String enrollmentId = enrollment("AUTHORIZED");
        jdbc.update("UPDATE validation_cohort_enrollment SET researcher_id=? WHERE id=?",
                idOf("research_doctor"), enrollmentId);
        mockMvc.perform(post("/api/research/validation-cohort/{id}/workflow", enrollmentId)
                        .session(login("researcher"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(comment("START", "attempt")))
                .andExpect(status().isForbidden());
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void researcherTodoLimitIgnoresOtherResearchersCases() throws Exception {
        long other = idOf("research_doctor");
        jdbc.update("""
                INSERT INTO research_project_member
                    (project_code,user_id,member_role,active,added_by,added_at)
                VALUES (?,?,'RESEARCHER',TRUE,?,CURRENT_TIMESTAMP)
                """, PROJECT, other, adminId);
        assertTodoAfterUnrelatedCases("researcher", "AUTHORIZED", other);
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void doctorTodoLimitIgnoresCasesOutsideTheirManagementScope() throws Exception {
        assertTodoAfterUnrelatedCases("doctor", "REPORTED", researcherId);
    }

    private void assertTodoAfterUnrelatedCases(String username, String state, long otherResearcher) throws Exception {
        String expected = "ffffffff-ffff-ffff-ffff-ffffffffffff";
        jdbc.update("UPDATE validation_cohort_enrollment SET id=? WHERE id=?", expected, enrollment(state));
        for (int index = 0; index < 100; index++) {
            Long unrelated = subjects.save(new Subject("WF-PAGE-" + index, "人工待办",
                    Subject.Status.ACTIVE, "care-wf-api", Instant.now())).getId();
            jdbc.update("""
                    INSERT INTO validation_cohort_enrollment
                        (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                         review_status,workflow_status)
                    VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP,'APPROVED',?)
                    """, String.format("00000000-0000-0000-0000-%012d", index),
                    PROJECT, unrelated, otherResearcher, "AUDIT-CONSTRUCTED", adminId, state);
        }
        mockMvc.perform(get("/api/research/validation-cohort/workflow/todos").session(login(username)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].enrollmentId").value(expected));
    }

    private String enrollment(String status) {
        String id = java.util.UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO validation_cohort_enrollment
                    (id,project_code,subject_id,researcher_id,authorization_ref,granted_by,granted_at,
                     review_status,workflow_status)
                VALUES (?,?,?,?,?,?,CURRENT_TIMESTAMP,'APPROVED',?)
                """, id, PROJECT, subjectId, researcherId, "ETHICS-WF", adminId, status);
        return id;
    }

    private String frozenCohort(String enrollmentId) {
        String cohortId = java.util.UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO research_cohort_version
                    (id,project_code,version_no,name,status,criteria_json,preview_case_count,
                     frozen_case_count,created_by,created_at,frozen_by,frozen_at)
                VALUES (?,?,?,?, 'FROZEN','{}',1,1,?,CURRENT_TIMESTAMP,?,CURRENT_TIMESTAMP)
                """, cohortId, PROJECT, jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no),0) + 1 FROM research_cohort_version WHERE project_code=?",
                Integer.class, PROJECT), "Workflow fixture", adminId, adminId);
        jdbc.update("""
                INSERT INTO research_cohort_case
                    (cohort_version_id,subject_id,enrollment_id,case_code)
                VALUES (?,?,?,?)
                """, cohortId, subjectId, enrollmentId, "CASE-" + cohortId.substring(0, 8));
        return cohortId;
    }

    private String comment(String action, String comment) throws Exception {
        return comment(action, comment, null);
    }

    private String comment(String action, String comment, String reportId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", action);
        body.put("comment", comment);
        if (reportId != null) body.put("reportId", reportId);
        return json.writeValueAsString(body);
    }

    private Long idOf(String username) {
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, username);
    }

    private MockHttpSession login(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}
