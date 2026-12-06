package com.adcausalrisk.backend.closeout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import com.adcausalrisk.backend.audit.entity.AuditLog;
import com.adcausalrisk.backend.audit.AuditService;
import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.research.AuthorizationLifecycleService;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.FeatureCorrectionService;
import com.adcausalrisk.backend.subject.SubjectRepository;
import com.adcausalrisk.backend.subject.dto.FeatureCorrectionRequest;
import com.adcausalrisk.backend.subject.entity.Subject;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/** Focused P1-3/P1-4/P1-5 service-level acceptance checks. */
@SpringBootTest
@ActiveProfiles("test")
class P1ProductServiceTest {

    private static final AppUserPrincipal ADMIN =
            new AppUserPrincipal(1L, "admin", "", List.of("ADMIN"), true);
    private static final AppUserPrincipal DOCTOR =
            new AppUserPrincipal(3L, "doctor", "", List.of("DOCTOR"), true);

    @Autowired
    private AuditService audit;

    @Autowired
    private FeatureCorrectionService featureCorrections;

    @Autowired
    private AuthorizationLifecycleService lifecycle;

    @Autowired
    private SubjectRepository subjects;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void auditPayloadMasksSecretsAndRejectsNonAdmin() {
        AuditLog log = audit.recordWithPayload(
                1L,
                "TEST_SENSITIVE_PAYLOAD",
                "payload test",
                "{\"password\":\"top-secret\",\"token\":\"abc123\",\"name\":\"ok\"}",
                "{\"authorization\":\"Bearer xyz\",\"result\":\"created\"}");

        String request = jdbc.queryForObject(
                "SELECT request_json FROM audit_payload WHERE audit_log_id=?", String.class, log.getId());
        String response = jdbc.queryForObject(
                "SELECT response_json FROM audit_payload WHERE audit_log_id=?", String.class, log.getId());
        assertThat(request).doesNotContain("top-secret").doesNotContain("abc123").contains("***");
        assertThat(response).doesNotContain("Bearer xyz").contains("***");

        assertThat(audit.payload(ADMIN, log.getId()).requestJson()).contains("***");
        assertThatThrownBy(() -> audit.payload(DOCTOR, log.getId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("仅管理员");

        jdbc.update("DELETE FROM audit_payload WHERE audit_log_id=?", log.getId());
        jdbc.update("DELETE FROM audit_log WHERE id=?", log.getId());
    }

    @Test
    void featureCorrectionAppendsVersionAndKeepsOriginal() {
        Subject subject = subjects.save(new Subject(
                "P1-FEATURE-" + UUID.randomUUID().toString().substring(0, 8),
                "P1 更正测试档案",
                Subject.Status.ACTIVE,
                "demo-p1-feature",
                Instant.now()));
        LocalDate recordedAt = LocalDate.now().minusMonths(1);
        jdbc.update(
                "INSERT INTO subject_feature(subject_id,feature_name,feature_value,recorded_at,unit)"
                        + " VALUES (?,?,?,?,?)",
                subject.getId(), "MRI_HIPPOCAMPUS_L", new BigDecimal("0.700000"), recordedAt, "normalized");
        Long originalId = jdbc.queryForObject(
                "SELECT id FROM subject_feature WHERE subject_id=? AND feature_name='MRI_HIPPOCAMPUS_L'",
                Long.class, subject.getId());

        featureCorrections.correctFeature(
                subject.getId(), originalId,
                new FeatureCorrectionRequest(new BigDecimal("0.900000"), recordedAt.toString(),
                        "normalized", "复核影像后更正"),
                ADMIN);

        assertThat(jdbc.queryForObject(
                "SELECT is_current FROM subject_feature WHERE id=?", Boolean.class, originalId)).isFalse();
        Integer versions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM subject_feature WHERE subject_id=? AND feature_name='MRI_HIPPOCAMPUS_L'",
                Integer.class, subject.getId());
        assertThat(versions).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT version_no FROM subject_feature WHERE subject_id=? AND is_current=TRUE",
                Integer.class, subject.getId())).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                "SELECT replaces_id FROM subject_feature WHERE subject_id=? AND is_current=TRUE",
                Long.class, subject.getId())).isEqualTo(originalId);

        jdbc.update("DELETE FROM subject_feature WHERE subject_id=?", subject.getId());
        subjects.deleteById(subject.getId());
    }

    @Test
    void expiredProjectIsSuspendedAuditedAndNotifiesAdmin() {
        String code = "P1-LIFECYCLE-" + UUID.randomUUID().toString().substring(0, 8);
        LocalDate expired = LocalDate.now().minusDays(1);
        jdbc.update(
                "INSERT INTO research_project(project_code,name,status,ethics_ref,approval_expires_at,"
                        + "created_by,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?)",
                code, "P1 生命周期测试", "ACTIVE", "ETH-P1", expired, 1L,
                LocalDateTime.now().minusDays(30), LocalDateTime.now().minusDays(30));

        lifecycle.expireOverdue();

        assertThat(jdbc.queryForObject(
                "SELECT status FROM research_project WHERE project_code=?", String.class, code))
                .isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE event_type='RESEARCH_PROJECT_EXPIRED' AND summary LIKE ?",
                Integer.class, "%" + code + "%")).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE role_code='ADMIN' AND detail LIKE ?",
                Integer.class, "%" + code + "%")).isGreaterThanOrEqualTo(1);

        jdbc.update("DELETE FROM notification WHERE detail LIKE ?", "%" + code + "%");
        jdbc.update("DELETE FROM audit_log WHERE event_type='RESEARCH_PROJECT_EXPIRED' AND summary LIKE ?",
                "%" + code + "%");
        jdbc.update("DELETE FROM research_project WHERE project_code=?", code);
    }
}
