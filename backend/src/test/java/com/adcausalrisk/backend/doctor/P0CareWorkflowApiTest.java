package com.adcausalrisk.backend.doctor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class P0CareWorkflowApiTest {
    private static final String PASSWORD = "DemoPass!2026";
    private static final String OWNED = "CARE-P0-OWNED";
    private static final String UNOWNED = "CARE-P0-UNOWNED";
    private static final String COMPLETE = "CARE-P0-COMPLETE";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    private long doctorId;

    @BeforeEach
    void setUp() {
        clean();
        doctorId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='doctor'", Long.class);
    }

    @AfterEach
    void clean() {
        for (String code : new String[] {OWNED, UNOWNED, COMPLETE}) {
            jdbc.update("DELETE FROM assessment_task WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", code);
            jdbc.update("DELETE FROM follow_up_plan WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", code);
            jdbc.update("DELETE FROM visit WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", code);
            jdbc.update("DELETE FROM subject_feature WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", code);
            jdbc.update("DELETE FROM subject_permission WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", code);
            jdbc.update("DELETE FROM subject WHERE subject_code=?", code);
        }
    }

    @Test
    void doctorWorkbenchCountsOnlyManageableSubjectsAndLinksToFilteredPages() throws Exception {
        long owned = subject(OWNED, "工作台负责档案");
        subject(UNOWNED, "工作台未授权档案");
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                owned, doctorId);
        overdueFollowUp(owned, "负责档案逾期随访");
        overdueFollowUp(subjectId(UNOWNED), "只读档案逾期随访");
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'VIEW')",
                subjectId(UNOWNED), doctorId);
        var shanghai = java.time.ZoneId.of("Asia/Shanghai");
        var today = LocalDate.now(shanghai).atStartOfDay(shanghai).toInstant();
        jdbc.update("""
                INSERT INTO follow_up_plan(subject_id,scheduled_at,purpose,status,owner_id)
                VALUES(?,?,?,'PLANNED',?)
                """, owned, Timestamp.from(today), "今日随访", doctorId);

        JsonNode data = bodyOf(mockMvc.perform(get("/api/doctor/workbench").param("limit", "5")
                        .session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        JsonNode overdue = queue(data, "followUpOverdue");
        assertThat(overdue.get("count").asLong()).isEqualTo(1);
        assertThat(overdue.get("items")).hasSize(1);
        assertThat(overdue.get("items").get(0).get("subjectCode").asText()).isEqualTo(OWNED);
        assertThat(overdue.get("target").asText()).isEqualTo("/followups?view=ALL&due=overdue&managedOnly=true");
        JsonNode list = bodyOf(mockMvc.perform(get("/api/follow-ups").param("due", "overdue")
                        .param("managedOnly", "true").session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(list.get("total").asLong()).isEqualTo(overdue.get("count").asLong());
    }

    @Test
    void failureQueueAggregatesOnlyManageableLegacyFailuresAndMatchesWorkbenchCount() throws Exception {
        long owned = subject(OWNED, "失败任务负责档案");
        long unowned = subject(UNOWNED, "失败任务未授权档案");
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                owned, doctorId);
        failedAssessment(owned, "模型服务超时");
        failedAssessment(unowned, "未授权档案失败");

        JsonNode failures = bodyOf(mockMvc.perform(get("/api/workbench/failures")
                        .param("type", "LEGACY").param("status", "FAILED")
                        .session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(failures.get("total").asLong()).isEqualTo(1);
        assertThat(failures.get("items")).hasSize(1);
        assertThat(failures.get("items").get(0).get("subjectCode").asText()).isEqualTo(OWNED);
        assertThat(failures.get("items").get(0).get("errorMessage").asText()).isEqualTo("模型服务超时");

        JsonNode workbench = bodyOf(mockMvc.perform(get("/api/doctor/workbench").param("limit", "5")
                        .session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        JsonNode failed = queue(workbench, "failedAssessments");
        assertThat(failed.get("count").asLong()).isEqualTo(1);
        assertThat(failed.get("target").asText()).isEqualTo("/workbench/failures");

        mockMvc.perform(get("/api/workbench/failures").session(login("patient")))
                .andExpect(status().isForbidden());
    }

    private void failedAssessment(long subjectId, String message) {
        jdbc.update("""
                INSERT INTO assessment_task(subject_id,status,run_id,request_digest,created_at,updated_at,error_code,error_message)
                VALUES(?, 'FAILED', NULL, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 'AGENT_TIMEOUT', ?)
                """, subjectId, "digest-" + subjectId, message);
    }

    @Test
    void careGapsDetectMissingSideAccountAndAssessment() throws Exception {
        long missing = subject(OWNED, "缺口档案");
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                missing, doctorId);

        JsonNode report = bodyOf(mockMvc.perform(get("/api/subjects/{id}/care-gaps", missing)
                        .session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(report.get("manageable").asBoolean()).isTrue();
        assertThat(report.get("gaps").toString()).contains("MISSING_APOE", "MISSING_HIPPOCAMPUS_MRI", "NO_VISIT");

        long patientId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username='patient'", Long.class);
        jdbc.update("""
                INSERT INTO subject_permission(subject_id,user_id,permission_type)
                VALUES(?,?,'SUMMARY_READ')
                """, missing, patientId);
        mockMvc.perform(get("/api/subjects/{id}/care-gaps", missing).session(login("patient")))
                .andExpect(status().isForbidden());

        long complete = subject(COMPLETE, "完整档案");
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                complete, doctorId);
        jdbc.update("""
                INSERT INTO visit(subject_id,visit_code,visit_date,mmse,moca,cdr_sb,is_current,version_no)
                VALUES(?,? ,? ,26,24,0.5,TRUE,1)
                """, complete, "BL", LocalDate.now().minusMonths(1));
        for (String[] feature : new String[][] {
                {"APOE_E4_COUNT", "1", "count"},
                {"MRI_HIPPOCAMPUS_L", "0.62", "normalized"},
                {"MRI_HIPPOCAMPUS_R", "0.64", "normalized"}}) {
            jdbc.update("""
                    INSERT INTO subject_feature(subject_id,feature_name,feature_value,recorded_at,unit)
                    VALUES(?,?,?,?,?)
                    """, complete, feature[0], new java.math.BigDecimal(feature[1]), LocalDate.now(), feature[2]);
        }
        jdbc.update("""
                INSERT INTO follow_up_plan(subject_id,scheduled_at,purpose,status,owner_id)
                VALUES(?,?,?,'PLANNED',?)
                """, complete, Timestamp.from(Instant.now().plusSeconds(86400L * 30)), "未来随访", doctorId);

        JsonNode empty = bodyOf(mockMvc.perform(get("/api/subjects/{id}/care-gaps", complete)
                        .session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(empty.get("gaps").toString()).contains("MISSING_PATIENT_ACCOUNT", "NO_ASSESSMENT_RESULT")
                .doesNotContain("MISSING_HIPPOCAMPUS_MRI", "NO_VISIT", "MISSING_FOLLOW_UP");
        jdbc.update("UPDATE subject_feature SET is_current=FALSE WHERE subject_id=? AND feature_name='MRI_HIPPOCAMPUS_R'", complete);
        JsonNode singleSide = bodyOf(mockMvc.perform(get("/api/subjects/{id}/care-gaps", complete)
                        .session(login("doctor")))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(singleSide.get("gaps").toString()).contains("MISSING_HIPPOCAMPUS_MRI", "ADD_FEATURE_MRI_R");
    }

    private long subject(String code, String alias) {
        jdbc.update("""
                INSERT INTO subject(subject_code,alias,status,data_version,created_at)
                VALUES(?,?, 'ACTIVE','care-p0',CURRENT_TIMESTAMP)
                """, code, alias);
        return subjectId(code);
    }

    private long subjectId(String code) {
        return jdbc.queryForObject("SELECT id FROM subject WHERE subject_code=?", Long.class, code);
    }

    private void overdueFollowUp(long subjectId, String purpose) {
        jdbc.update("""
                INSERT INTO follow_up_plan(subject_id,scheduled_at,purpose,status,owner_id)
                VALUES(?,?,?,'PLANNED',?)
                """, subjectId, Timestamp.from(Instant.now().minusSeconds(86400L * 10)), purpose, doctorId);
    }

    private JsonNode queue(JsonNode data, String key) {
        return data.get(key);
    }

    private MockHttpSession login(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk()).andReturn();
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).isNotNull();
        return session;
    }

    private JsonNode bodyOf(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
