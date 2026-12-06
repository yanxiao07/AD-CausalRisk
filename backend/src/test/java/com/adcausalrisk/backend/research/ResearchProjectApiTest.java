package com.adcausalrisk.backend.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Phase 0：研究项目主数据、成员和旧授权重新核验的管理员接口。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResearchProjectApiTest {

    private static final String PASSWORD = "DemoPass!2026";
    private static final String PROJECT = "PROJECT-API-TEST";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        clean();
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM research_project_member WHERE project_code = ?", PROJECT);
        jdbc.update("DELETE FROM research_project WHERE project_code = ?", PROJECT);
    }

    @Test
    void adminCreatesProjectAddsMemberAndRevalidates() throws Exception {
        MockHttpSession admin = login("admin");

        mockMvc.perform(post("/api/admin/research-projects")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("ACTIVE", "ETHICS-2026-API", LocalDate.now().plusYears(1)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.projectCode").value(PROJECT))
                .andExpect(jsonPath("$.data.approvalValid").value(true))
                .andExpect(jsonPath("$.data.reviewRequiredGrants").value(0));

        Map<String, Object> member = new LinkedHashMap<>();
        member.put("username", "researcher");
        member.put("memberRole", "RESEARCHER");
        member.put("active", true);
        mockMvc.perform(put("/api/admin/research-projects/{code}/members", PROJECT)
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.members[0].username").value("researcher"))
                .andExpect(jsonPath("$.data.members[0].active").value(true));

        mockMvc.perform(get("/api/admin/research-projects").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].projectCode").value(PROJECT));

        mockMvc.perform(put("/api/admin/research-projects/{code}", PROJECT)
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("SUSPENDED", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"));

        mockMvc.perform(post("/api/admin/research-projects/{code}/revalidate", PROJECT).session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approved").value(0))
                .andExpect(jsonPath("$.data.reviewRequired").value(0));
    }

    @Test
    void activeProjectRequiresUnexpiredEthicsApproval() throws Exception {
        MockHttpSession admin = login("admin");

        mockMvc.perform(post("/api/admin/research-projects")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("ACTIVE", null, null))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/admin/research-projects")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("ACTIVE", "ETHICS-2026-API", LocalDate.now().minusDays(1)))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicateProjectIsConflictAndNonAdminIsForbidden() throws Exception {
        MockHttpSession admin = login("admin");
        mockMvc.perform(post("/api/admin/research-projects")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("ACTIVE", "ETHICS-2026-API", LocalDate.now().plusYears(1)))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/admin/research-projects")
                        .session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("ACTIVE", "ETHICS-2026-API", LocalDate.now().plusYears(1)))))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/admin/research-projects")
                        .session(login("researcher"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(projectRequest("ACTIVE", "ETHICS-2026-API", LocalDate.now().plusYears(1)))))
                .andExpect(status().isForbidden());
    }

    private Map<String, Object> projectRequest(String status, String ethicsRef, LocalDate expiresAt) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("projectCode", PROJECT);
        request.put("name", "Phase 0 API test project");
        request.put("status", status);
        request.put("ethicsRef", ethicsRef);
        request.put("approvalExpiresAt", expiresAt == null ? null : expiresAt.toString());
        return request;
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
