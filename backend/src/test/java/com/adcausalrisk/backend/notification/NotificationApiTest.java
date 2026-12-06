package com.adcausalrisk.backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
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
class NotificationApiTest {

    private static final String PASSWORD = "DemoPass!2026";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private NotificationService notifications;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM notification");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM notification");
    }

    @Test
    void doctorReceivesRoleNotificationAndCanMarkItRead() throws Exception {
        notifications.createForRole("DOCTOR", "验证病例待处理", "PHASE2-UI · START", "/reviews?tab=research", Instant.now());
        MockHttpSession doctor = login("doctor");

        mockMvc.perform(get("/api/notifications/unread-count").session(doctor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1));

        JsonNode page = bodyOf(mockMvc.perform(get("/api/notifications").session(doctor))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(page.get("data").get("unread").asLong()).isEqualTo(1);
        JsonNode item = page.get("data").get("items").get(0);
        assertThat(item.get("title").asText()).isEqualTo("验证病例待处理");
        assertThat(item.get("readAt").isNull()).isTrue();
        long id = item.get("id").asLong();

        mockMvc.perform(post("/api/notifications/{id}/read", id).session(doctor))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/notifications/unread-count").session(doctor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(0));
    }

    @Test
    void notificationsAreScopedToTheRecipientRole() throws Exception {
        notifications.createForRole("ADMIN", "验证病例待受理", "CARE-1 · SUBMIT", "/admin/validation", Instant.now());
        MockHttpSession admin = login("admin");
        MockHttpSession doctor = login("doctor");

        JsonNode adminPage = bodyOf(mockMvc.perform(get("/api/notifications").session(admin))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(adminPage.get("data").get("unread").asLong()).isEqualTo(1);

        JsonNode doctorPage = bodyOf(mockMvc.perform(get("/api/notifications").session(doctor))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(doctorPage.get("data").get("unread").asLong()).isZero();
        assertThat(doctorPage.get("data").get("items").size()).isZero();
    }

    @Test
    void readAllClearsUnreadWithoutRemovingMessages() throws Exception {
        notifications.createForRole("ADMIN", "提醒一", "a", "/admin/validation", Instant.now());
        notifications.createForRole("ADMIN", "提醒二", "b", "/admin/validation", Instant.now());
        MockHttpSession admin = login("admin");

        mockMvc.perform(post("/api/notifications/read-all").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.updated").value(2));

        JsonNode page = bodyOf(mockMvc.perform(get("/api/notifications").session(admin))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(page.get("data").get("unread").asLong()).isZero();
        assertThat(page.get("data").get("items").size()).isEqualTo(2);
        assertThat(page.get("data").get("items").get(0).get("readAt").isNull()).isFalse();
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
