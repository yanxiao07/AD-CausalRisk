package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.SubjectPermissionRepository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/**
 * Single source of truth for the active patient subject when an account is bound to more than one.
 *
 * <p>Patient-facing pages must not silently choose different subjects. The active subject is the
 * one with the most recent clinical/research activity; ties are resolved by the smallest id so the
 * result is deterministic. Activity is the newest of a research task, a current visit, or the
 * subject creation time.
 */
@Service
public class PatientActiveSubjectService {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final SubjectPermissionRepository permissionRepository;
    private final JdbcTemplate jdbc;

    public PatientActiveSubjectService(
            SubjectPermissionRepository permissionRepository, JdbcTemplate jdbc) {
        this.permissionRepository = permissionRepository;
        this.jdbc = jdbc;
    }

    /** Returns {@code null} when the account has no bound subject. */
    public Long activeSubjectId(AppUserPrincipal principal) {
        if (!principal.roleCodes().contains("PATIENT")) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED, "仅患者本人可查看该摘要");
        }
        return activeSubjectId(principal.userId());
    }

    Long activeSubjectId(long userId) {
        List<Long> subjectIds = permissionRepository.findDistinctSubjectIdByUserId(userId);
        Long selected = null;
        Instant selectedAt = Instant.EPOCH;
        for (Long subjectId : subjectIds) {
            Instant at = lastActivity(subjectId);
            if (selected == null
                    || at.isAfter(selectedAt)
                    || (at.equals(selectedAt) && subjectId < selected)) {
                selected = subjectId;
                selectedAt = at;
            }
        }
        return selected;
    }

    private Instant lastActivity(Long subjectId) {
        Activity activity =
                jdbc.query(
                        """
                        SELECT s.created_at,
                               (SELECT MAX(t.created_at)
                                  FROM research_table_task t
                                  JOIN research_table_snapshot rs ON rs.id = t.snapshot_id
                                 WHERE rs.subject_id = s.id) AS last_task,
                               (SELECT MAX(v.visit_date)
                                  FROM visit v
                                 WHERE v.subject_id = s.id) AS last_visit
                          FROM subject s
                         WHERE s.id = ?
                        """,
                        rs -> {
                            if (!rs.next()) {
                                return new Activity(null, null, null);
                            }
                            return new Activity(
                                    rs.getTimestamp("created_at"),
                                    rs.getTimestamp("last_task"),
                                    rs.getDate("last_visit"));
                        },
                        subjectId);

        Instant latest = activity.createdAt() == null
                ? Instant.EPOCH
                : activity.createdAt().toInstant();
        if (activity.lastTask() != null && activity.lastTask().toInstant().isAfter(latest)) {
            latest = activity.lastTask().toInstant();
        }
        if (activity.lastVisit() != null) {
            Instant visitAt = activity.lastVisit().toLocalDate().atStartOfDay(ZONE).toInstant();
            if (visitAt.isAfter(latest)) {
                latest = visitAt;
            }
        }
        return latest;
    }

    private record Activity(Timestamp createdAt, Timestamp lastTask, Date lastVisit) {}
}
