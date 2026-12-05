package com.adcausalrisk.backend.subject;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ObservationRecordApiTest {
    private static final String PASSWORD = "DemoPass!2026";
    private static final String CODE = "OBS-V50-TEST";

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
        jdbc.update("DELETE FROM subject_observation WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", CODE);
        jdbc.update("DELETE FROM subject_permission WHERE subject_id IN (SELECT id FROM subject WHERE subject_code=?)", CODE);
        jdbc.update("DELETE FROM subject WHERE subject_code=?", CODE);
    }

    @Test
    void createAndCorrectObservationKeepsVersionChain() throws Exception {
        long subjectId = subject();
        jdbc.update("INSERT INTO subject_permission(subject_id,user_id,permission_type) VALUES(?,?,'MANAGE')",
                subjectId, doctorId);
        MockHttpSession session = login("doctor");

        JsonNode created = bodyOf(mockMvc.perform(post("/api/subjects/{id}/observation-records", subjectId)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"APOE_E4_COUNT\",\"value\":\"3\",\"unit\":\"count\","
                                + "\"observedAt\":\"" + LocalDate.now() + "\",\"source\":\"manual\"}"))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(created.get("version").asInt()).isEqualTo(1);
        assertThat(created.get("current").asBoolean()).isTrue();

        long observationId = created.get("id").asLong();
        JsonNode corrected = bodyOf(mockMvc.perform(put("/api/subjects/{id}/observation-records/{observationId}",
                        subjectId, observationId)
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":\"4\",\"unit\":\"count\",\"observedAt\":\"" + LocalDate.now()
                                + "\",\"reason\":\"核对原始报告后更正\"}"))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(corrected.get("version").asInt()).isEqualTo(2);
        assertThat(corrected.get("value").asText()).isEqualTo("4");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM subject_observation WHERE subject_id=? AND is_current=FALSE",
                Long.class, subjectId)).isEqualTo(1L);

        JsonNode list = bodyOf(mockMvc.perform(get("/api/subjects/{id}/observation-records", subjectId)
                        .session(session))
                .andExpect(status().isOk()).andReturn()).get("data");
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("version").asInt()).isEqualTo(2);
    }

    @Test
    void patientCannotReadObservationRecords() throws Exception {
        long subjectId = subject();
        MockHttpSession patient = login("patient");
        mockMvc.perform(get("/api/subjects/{id}/observation-records", subjectId).session(patient))
                .andExpect(status().isForbidden());
    }

    private long subject() {
        jdbc.update("INSERT INTO subject(subject_code,alias,status,data_version,created_at) VALUES(?,?,?,?,CURRENT_TIMESTAMP)",
                CODE, "观察项测试", "ACTIVE", "demo-v1");
        return jdbc.queryForObject("SELECT id FROM subject WHERE subject_code=?", Long.class, CODE);
    }

    private MockHttpSession login(String username) throws Exception {
        MockHttpSession session = new MockHttpSession();
        mockMvc.perform(post("/api/auth/login")
                        .session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        return session;
    }

    private JsonNode bodyOf(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }
}
