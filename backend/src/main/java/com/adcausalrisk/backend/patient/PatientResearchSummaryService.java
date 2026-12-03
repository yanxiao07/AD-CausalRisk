package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectPermissionRepository;
import com.adcausalrisk.backend.subject.SubjectRepository;
import com.adcausalrisk.backend.subject.entity.Subject;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * Patient-facing research validation summary.
 *
 * <p>The research model output contains uncalibrated CIFs, model identity, explanation weights and
 * a graph. The patient sees progress, the research-use limitation and any separately published doctor message.
 *
 * <p>Review updates progress. Publication controls whether a doctor's message is visible.
 */
@Service
public class PatientResearchSummaryService {

    private static final String LATEST_TASK_SQL =
            """
            SELECT t.id,t.status,t.review_status,t.created_at,p.message AS published_message,
                   p.recorded_at AS published_at,
                   s.subject_id,s.data_scope,sub.subject_code,sub.alias
              FROM research_table_task t
              JOIN research_table_snapshot s ON s.id=t.snapshot_id
              JOIN subject sub ON sub.id=s.subject_id
              LEFT JOIN patient_research_publication p ON p.task_id=t.id AND p.action='PUBLISHED'
                AND p.id=(SELECT MAX(p2.id) FROM patient_research_publication p2 WHERE p2.task_id=t.id)
             WHERE s.subject_id=?
               AND (s.data_scope='CONTROLLED_RESEARCH'
                    OR (s.data_scope='CONSTRUCTED_VALIDATION'
                        AND (sub.subject_code LIKE 'DEMO-%'
                            OR (?=TRUE AND sub.data_version LIKE 'care-%' AND s.doctor_handoff=TRUE))
                        AND NOT EXISTS (SELECT 1 FROM research_table_snapshot controlled
                                        WHERE controlled.subject_id=s.subject_id
                                          AND controlled.data_scope='CONTROLLED_RESEARCH')))
             ORDER BY t.created_at DESC,t.id DESC
             LIMIT 1
            """;

    private final SubjectPermissionRepository permissionRepository;
    private final SubjectRepository subjectRepository;
    private final JdbcTemplate jdbc;
    private final boolean syntheticCare;

    public PatientResearchSummaryService(
            SubjectPermissionRepository permissionRepository,
            SubjectRepository subjectRepository,
            JdbcTemplate jdbc, Environment environment) {
        this.permissionRepository = permissionRepository;
        this.subjectRepository = subjectRepository;
        this.jdbc = jdbc;
        this.syntheticCare = environment.acceptsProfiles(Profiles.of("synthetic-care"));
    }

    /**
     * Patient-facing shape. Only the doctor-confirmed message is clinical content; there is no
     * model result, CIF, risk band, generated advice or raw trace in this response.
     */
    public record ResearchSummaryView(
            Long subjectId,
            String subjectCode,
            String alias,
            String state,
            String publishedMessage,
            Instant publishedAt) {}

    public ResearchSummaryView currentSummary(AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅患者本人可查看该摘要");
        }

        List<Long> boundSubjects =
                permissionRepository.findDistinctSubjectIdByUserId(principal.userId());
        if (boundSubjects.isEmpty()) {
            return new ResearchSummaryView(null, null, null, "UNBOUND", null, null);
        }

        ResearchCandidate selected = null;
        for (Long subjectId : boundSubjects) {
            ResearchCandidate candidate = latestTask(subjectId);
            if (candidate == null) {
                continue;
            }
            if (selected == null || candidate.isPreferredTo(selected)) {
                selected = candidate;
            }
        }

        if (selected == null) {
            Long subjectId = boundSubjects.stream().min(Long::compareTo).orElseThrow();
            Subject subject = subjectRepository.findById(subjectId).orElse(null);
            return new ResearchSummaryView(
                    subjectId,
                    subject == null ? null : subject.getSubjectCode(),
                    subject == null ? null : subject.getAlias(),
                    "NO_TASK", null, null);
        }

        return toView(selected);
    }

    private ResearchSummaryView toView(ResearchCandidate task) {
        String state;
        switch (task.status()) {
            case "RUNNING" -> state = "IN_PROGRESS";
            case "COMPLETED" -> {
                return completedView(task);
            }
            default -> state = "UNAVAILABLE";
        }
        return view(task, state);
    }

    private ResearchSummaryView completedView(ResearchCandidate task) {
        String review = task.reviewStatus() == null ? "PENDING" : task.reviewStatus();
        return switch (review) {
            case "PENDING" -> view(task, "PENDING");
            case "NEEDS_DATA" -> view(task, "NEEDS_DATA");
            case "REJECTED" -> view(task, "REJECTED");
            case "CONFIRMED" -> view(task, "CONFIRMED");
            default -> view(task, "PENDING");
        };
    }

    private ResearchSummaryView view(ResearchCandidate task, String state) {
        boolean published = "CONFIRMED".equals(state) && task.publishedMessage() != null;
        return new ResearchSummaryView(
                task.subjectId(),
                task.subjectCode(),
                task.alias(),
                state,
                published ? task.publishedMessage() : null,
                published ? task.publishedAt() : null);
    }

    private ResearchCandidate latestTask(Long subjectId) {
        List<ResearchCandidate> rows =
                jdbc.query(
                        LATEST_TASK_SQL,
                        (rs, rowNum) ->
                                new ResearchCandidate(
                                        rs.getLong("id"),
                                        rs.getLong("subject_id"),
                                        "CONTROLLED_RESEARCH".equals(rs.getString("data_scope")),
                                        rs.getString("subject_code"),
                                        rs.getString("alias"),
                                        rs.getString("status"),
                                        rs.getString("review_status"),
                                        instant(rs.getTimestamp("created_at")),
                                        rs.getString("published_message"),
                                        instant(rs.getTimestamp("published_at"))),
                        subjectId, syntheticCare);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Instant instant(Timestamp timestamp) {
        return timestamp == null ? Instant.EPOCH : timestamp.toInstant();
    }

    private record ResearchCandidate(
            long taskId,
            Long subjectId,
            boolean controlled,
            String subjectCode,
            String alias,
            String status,
            String reviewStatus,
            Instant createdAt,
            String publishedMessage,
            Instant publishedAt) {
        boolean isPreferredTo(ResearchCandidate other) {
            if (controlled != other.controlled) return controlled;
            return createdAt.isAfter(other.createdAt)
                    || (createdAt.equals(other.createdAt) && taskId > other.taskId);
        }
    }
}
