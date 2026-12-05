package com.adcausalrisk.backend.patient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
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
class PatientIndexApiTest {

    private static final String PASSWORD = "DemoPass!2026";
    private static final String ALPHA = "CARE-INDEX-ALPHA";
    private static final String BETA = "CARE-INDEX-BETA";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        clean();
        subject(ALPHA, "主索引档案甲");
        subject(BETA, "主索引档案乙");
    }

    @AfterEach
    void clean() {
        jdbc.update(
                "DELETE FROM patient_merge_member WHERE subject_id IN"
                        + " (SELECT id FROM subject WHERE subject_code IN (?,?))",
                ALPHA,
                BETA);
        jdbc.update(
                "DELETE FROM patient_merge_operation WHERE reason IN ('测试重复建档合并','非法合并')");
        jdbc.update("DELETE FROM subject WHERE subject_code IN (?,?)", ALPHA, BETA);
        jdbc.update("DELETE FROM patient WHERE display_name IN ('API 合并患者','单人')");
    }

    @Test
    void adminMergesArchivesAndRollsBack() throws Exception {
        MockHttpSession admin = login("admin");
        long alpha = subjectId(ALPHA);
        long beta = subjectId(BETA);

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("subjectIds", List.of(alpha, beta));
        request.put("displayName", "API 合并患者");
        request.put("reason", "测试重复建档合并");
        MvcResult merged = mockMvc.perform(post("/api/admin/patients/merge")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subjectIds").isArray())
                .andReturn();
        JsonNode data = json.readTree(merged.getResponse().getContentAsString()).get("data");
        long patientId = data.get("patientId").asLong();

        JsonNode indexed = bodyOf(mockMvc.perform(get("/api/admin/patients/subjects").session(admin))
                .andExpect(status().isOk())
                .andReturn());
        boolean found = false;
        for (JsonNode row : indexed.get("data")) {
            if (ALPHA.equals(row.get("subjectCode").asText())) {
                assertThat(row.get("patientId").asLong()).isEqualTo(patientId);
                found = true;
            }
        }
        assertThat(found).isTrue();

        mockMvc.perform(post("/api/admin/patients/{id}/rollback", patientId)
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("reason", "测试回滚"))))
                .andExpect(status().isOk());

        JsonNode after = bodyOf(mockMvc.perform(get("/api/admin/patients/subjects").session(admin))
                .andExpect(status().isOk())
                .andReturn());
        for (JsonNode row : after.get("data")) {
            if (ALPHA.equals(row.get("subjectCode").asText())
                    || BETA.equals(row.get("subjectCode").asText())) {
                assertThat(row.get("patientId").isNull()).isTrue();
            }
        }
    }

    @Test
    void mergeRequiresTwoDistinctArchivesAndClinicalRole() throws Exception {
        MockHttpSession admin = login("admin");
        long alpha = subjectId(ALPHA);
        mockMvc.perform(post("/api/admin/patients/merge")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "subjectIds", List.of(alpha),
                                "displayName", "单人",
                                "reason", "非法合并"))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/admin/patients").session(login("doctor")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/patients").session(login("patient")))
                .andExpect(status().isForbidden());
    }

    private long subject(String code, String alias) {
        jdbc.update(
                "INSERT INTO subject(subject_code,alias,status,data_version,created_at)"
                        + " VALUES(?,?,'ACTIVE','care-index',CURRENT_TIMESTAMP)",
                code,
                alias);
        return subjectId(code);
    }

    private long subjectId(String code) {
        return jdbc.queryForObject("SELECT id FROM subject WHERE subject_code=?", Long.class, code);
    }

    private JsonNode bodyOf(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString());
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
