package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.contract.ContractSchemas;
import com.adcausalrisk.backend.patient.entity.PatientFlashCard;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class PatientMemoReadsTest {
    private static final String MEMOS = "/api/patients/me/memos";
    private static final String DETAIL = MEMOS + "/{memoId}";
    private static final String DUE = "/api/patients/me/flash-cards/due";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private PatientMemoService service;
    @Autowired private Clock clock;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @Test
    void detailReturnsOneOwnMemoAndHidesForeignAndMissingMemos() throws Exception {
        var owner = principal("patient", "PATIENT");
        var other = createOtherPatient();
        long memoId = insertMemo(owner.userId(), "人工明细备忘");
        insertMemo(owner.userId(), "另一份本人备忘");
        long foreign = insertMemo(other.userId(), "另一账号的备忘");

        JsonNode detail = body(read(owner, MEMOS + "/" + memoId).andExpect(status().isOk()));
        assertThat(ContractSchemas.validateResponse(detail, DETAIL, "get", 200)).isEmpty();
        assertThat(detail.at("/data/id").asLong()).isEqualTo(memoId);
        assertThat(detail.at("/data/content").asText()).isEqualTo("人工明细备忘");

        var denied = body(read(owner, MEMOS + "/" + foreign).andExpect(status().isBadRequest()));
        var missing = body(read(owner, MEMOS + "/" + Long.MAX_VALUE).andExpect(status().isBadRequest()));
        assertThat(denied.path("errorCode")).isEqualTo(missing.path("errorCode"));
        assertThat(denied.path("message")).isEqualTo(missing.path("message"));
        assertThat(denied.path("data").isNull()).isTrue();
        read(principal("doctor", "DOCTOR"), MEMOS + "/" + memoId).andExpect(status().isForbidden());
        mvc.perform(get(MEMOS + "/" + memoId)).andExpect(status().isUnauthorized());
    }

    @Test
    void queueUsesOneBoundedDatabaseReadWithOwnerDueAndPriorityOrdering() throws Exception {
        var owner = principal("patient", "PATIENT");
        var other = createOtherPatient();
        long first = insertMemo(owner.userId(), "人工队列甲");
        long second = insertMemo(owner.userId(), "人工队列乙");
        long foreign = insertMemo(other.userId(), "人工队列另一账号");
        Instant now = clock.instant();
        Instant early = now.minusSeconds(60);
        insertCard(first, "new-later", "NEW", now.minusSeconds(1));
        insertCard(second, "new-earlier", "NEW", early);
        for (int i = 0; i < 10; i++) insertCard(i % 2 == 0 ? first : second, "new-" + i, "NEW", early);
        for (int i = 0; i < 6; i++) insertCard(first, "review-" + i, "REVIEW", early.minusSeconds(60));
        for (int i = 0; i < 8; i++) insertCard(second, "mastered-" + i, "MASTERED", early.minusSeconds(120));
        insertCard(first, "future", "NEW", now.plusSeconds(3600));
        insertCard(second, "unscheduled", "NEW", null);
        insertCard(foreign, "foreign", "NEW", early.minusSeconds(3600));

        List<String> expected = Stream.of(
                Stream.of("new-earlier"),
                IntStream.range(0, 10).mapToObj(i -> "new-" + i),
                Stream.of("new-later"),
                IntStream.range(0, 6).mapToObj(i -> "review-" + i),
                Stream.of("mastered-0", "mastered-1")).flatMap(value -> value).toList();

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean previouslyEnabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        long statements = statistics.getPrepareStatementCount();
        long loadedCards = statistics.getEntityStatistics(PatientFlashCard.class.getName()).getLoadCount();
        try {
            assertThat(service.dueCardsForPatient(owner)).extracting(PatientFlashCard::getFrontText)
                    .containsExactlyElementsOf(expected);
            assertThat(statistics.getPrepareStatementCount() - statements).isEqualTo(1);
            assertThat(statistics.getEntityStatistics(PatientFlashCard.class.getName()).getLoadCount() - loadedCards)
                    .isEqualTo(20);
        } finally {
            statistics.setStatisticsEnabled(previouslyEnabled);
        }

        JsonNode ownerQueue = body(read(owner, DUE).andExpect(status().isOk()));
        assertThat(ContractSchemas.validateResponse(ownerQueue, DUE, "get", 200)).isEmpty();
        assertThat(ownerQueue.path("data")).extracting(card -> card.path("frontText").asText())
                .containsExactlyElementsOf(expected);
        JsonNode otherQueue = body(read(other, DUE).andExpect(status().isOk()));
        assertThat(otherQueue.path("data")).extracting(card -> card.path("frontText").asText())
                .containsExactly("foreign");
    }

    private AppUserPrincipal principal(String username, String role) {
        long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username=?", Long.class, username);
        return new AppUserPrincipal(id, username, "", List.of(role), true);
    }

    private AppUserPrincipal createOtherPatient() {
        jdbc.update("""
                INSERT INTO sys_user (username,password_hash,status,created_at)
                SELECT 'memo-read-other', password_hash, 'ACTIVE', CURRENT_TIMESTAMP
                FROM sys_user WHERE username='patient'
                """);
        var patient = principal("memo-read-other", "PATIENT");
        jdbc.update("INSERT INTO user_role(user_id,role_id) SELECT ?,id FROM sys_role WHERE role_code='PATIENT'",
                patient.userId());
        return patient;
    }

    private long insertMemo(long owner, String content) {
        jdbc.update("""
                INSERT INTO patient_memo(user_id,content,created_at,updated_at)
                VALUES (?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, owner, content);
        return jdbc.queryForObject("SELECT id FROM patient_memo WHERE user_id=? AND content=?",
                Long.class, owner, content);
    }

    private void insertCard(long memo, String cue, String state, Instant dueAt) {
        jdbc.update("""
                INSERT INTO patient_flash_card(memo_id,front_text,back_text,card_state,review_count,
                    next_review_at,created_at,updated_at)
                VALUES (?,?,?, ?,0,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)
                """, memo, cue, "人工答案", state, dueAt == null ? null : java.sql.Timestamp.from(dueAt));
    }

    private ResultActions read(AppUserPrincipal principal, String path) throws Exception {
        var token = new UsernamePasswordAuthenticationToken(principal, "", principal.getAuthorities());
        return mvc.perform(get(path).with(authentication(token)));
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }
}
