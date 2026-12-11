package com.adcausalrisk.backend.subject;

import com.adcausalrisk.backend.security.AppUserPrincipal;
import com.adcausalrisk.backend.subject.entity.Subject;
import com.adcausalrisk.backend.subject.entity.SubjectPermission.PermissionType;

import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Subject-level access control. Role-driven visible-range decisions that sit between the Controller
 * (which already ensures the caller is authenticated) and the Repository.
 *
 * <p>The four roles resolve to two visibility tiers:
 *
 * <ul>
 *   <li>{@code ADMIN}, {@code RESEARCHER} - every subject in the table is visible.
 *   <li>{@code DOCTOR}, {@code PATIENT} - only subjects that appear in {@code subject_permission}
 *       for the caller's userId (any permission_type at all, VIEW / MANAGE / SUMMARY_READ, counts
 *       as a grant).
 * </ul>
 *
 * <p>If a user carries multiple roles, the most permissive tier wins. So a {@code RESEARCHER} who
 * also has {@code DOCTOR} still sees every subject.
 */
@Component
public class SubjectAccessPolicy {

    /** Roles that bypass {@code subject_permission} entirely. */
    private static final Set<String> FULL_VIEW_ROLES = Set.of("ADMIN", "RESEARCHER");

    /** Roles allowed to create new subjects. */
    private static final Set<String> CREATOR_ROLES = Set.of("ADMIN", "RESEARCHER");

    /**
     * Roles allowed to receive raw visit scores with no per-subject check.
     *
     * <p>{@code DOCTOR} is deliberately <b>not</b> here: a doctor needs {@code VIEW} or {@code
     * MANAGE} on the specific subject, because {@code SUMMARY_READ} must not be upgraded into a
     * full read.
     */
    private static final Set<String> RAW_SCORE_ROLES = Set.of("ADMIN", "RESEARCHER");

    /** Permission types on a subject that entitle a DOCTOR to raw scale scores. */
    private static final Set<PermissionType> RAW_SCORE_PERMISSION_TYPES =
            Set.of(PermissionType.VIEW, PermissionType.MANAGE);

    private final SubjectPermissionRepository permissionRepository;

    public SubjectAccessPolicy(SubjectPermissionRepository permissionRepository) {
        this.permissionRepository = permissionRepository;
    }

    /**
     * Whether the given principal may call {@code POST /api/subjects}. Only {@code ADMIN} and
     * {@code RESEARCHER} may create subjects.
     */
    public boolean canCreate(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT")) return false;
        return principal.roleCodes().stream().anyMatch(CREATOR_ROLES::contains);
    }

    public boolean canCreateArchive(AppUserPrincipal principal) {
        return !principal.roleCodes().contains("PATIENT")
                && (canCreate(principal) || principal.roleCodes().contains("DOCTOR"));
    }

    /**
     * Whether the given principal may start an assessment for <i>this</i> subject ({@code POST
     * /api/assessment-tasks}).
     *
     * <p>ADMIN / RESEARCHER may start one for any subject. A DOCTOR may start one only for a
     * subject they hold a grant on - the same {@code VIEW}/{@code MANAGE} rule that already lets
     * them open the drawer and read raw scores. PATIENT is refused outright.
     *
     * <p>This is deliberately narrower than {@link #canCreate}: creating <i>subjects</i> stays
     * restricted to ADMIN / RESEARCHER, while creating an <i>assessment</i> is a clinical action a
     * treating doctor is allowed to take inside the subjects they are authorised for.
     */
    public boolean canRequestAssessment(AppUserPrincipal principal, Long subjectId) {
        if (principal.roleCodes().contains("PATIENT")) return false;
        return canReadRawScores(principal, subjectId);
    }

    /**
     * Whether the given principal bypasses {@code subject_permission} and may see every subject in
     * the table.
     *
     * <p>This is not the complete CARE boundary. CARE archives still require the doctor permission
     * or validation grant checks in {@link #canView}; SQL callers apply that boundary separately
     * through {@code BusinessQueries.scope}.
     */
    public boolean hasFullVisibility(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT")) return false;
        return principal.roleCodes().contains("ADMIN")
                || principal.roleCodes().contains("RESEARCHER")
                        && "ALL".equals(permissionRepository.findDataScope(principal.userId()));
    }

    /**
     * Whether the given principal may view (list-item or detail) the single subject.
     *
     * <p>For {@code ADMIN} / {@code RESEARCHER} this is always true. For {@code DOCTOR} / {@code
     * PATIENT} the method returns true only when {@code subject_permission} contains at least one
     * row pairing the subject with the principal's userId.
     *
     * <p>A CARE archive is deliberately narrower: {@code ADMIN}, a doctor holding {@code VIEW} or
     * {@code MANAGE}, or a researcher with an administrator-approved validation grant for this
     * exact subject may view it. The grant is object-level and never a role-wide CARE shortcut.
     *
     * <p>Returns {@code false} (not an exception) when denied - the caller is responsible for
     * translating that into an {@code ACCESS_DENIED} (403) response.
     */
    public boolean canView(AppUserPrincipal principal, Long subjectId) {
        if (isCareArchive(subjectId) && !principal.roleCodes().contains("PATIENT")) {
            return principal.roleCodes().contains("ADMIN")
                    || canReadCareArchive(principal, subjectId)
                    || hasApprovedResearchGrant(principal, subjectId);
        }
        if (hasFullVisibility(principal)) {
            return true;
        }
        List<Long> granted = permissionRepository.findDistinctSubjectIdByUserId(principal.userId());
        return granted.contains(subjectId);
    }

    /** Explicit object grant, independent of any role-wide archive rights. */
    public boolean hasExplicitManageGrant(long userId, Long subjectId) {
        return permissionRepository.findPermissionTypes(subjectId, userId).contains(PermissionType.MANAGE);
    }

    /**
     * Whether the principal may <b>modify</b> this subject ({@code PATCH
     * /api/subjects/{subjectId}}).
     *
     * <p>ADMIN / RESEARCHER may edit any subject. A DOCTOR needs an explicit {@code MANAGE} grant
     * on that subject - a plain {@code VIEW} grant is not enough, and {@code PATIENT} is refused
     * outright even when another role is present.
     */
    public boolean canManage(AppUserPrincipal principal, Long subjectId) {
        if (principal.roleCodes().contains("PATIENT")) {
            return false;
        }
        if (isCareArchive(subjectId)) {
            return principal.roleCodes().contains("ADMIN") || (principal.roleCodes().contains("DOCTOR")
                    && hasExplicitManageGrant(principal.userId(), subjectId));
        }
        if (hasFullVisibility(principal)) {
            return true;
        }
        if (!principal.roleCodes().contains("DOCTOR")
                && !principal.roleCodes().contains("RESEARCHER")) {
            return false;
        }
        return hasExplicitManageGrant(principal.userId(), subjectId);
    }

    /**
     * Whether the principal may receive raw visit scores for <i>this</i> subject - the {@code
     * visits} array of {@code SubjectDetail}, which carries {@code mmse}, {@code moca} and {@code
     * cdrSb}.
     *
     * <p>This is a different question from {@link #canView}, which only answers "may this caller
     * see the subject at all". A {@code SUMMARY_READ} grant is for the patient-facing summary and
     * must not be upgraded into a full read, so the decision is per role and, for doctors, per
     * subject:
     *
     * <ul>
     *   <li>{@code ADMIN} / {@code RESEARCHER}: always allowed for non-CARE records.
     *   <li>{@code DOCTOR}: allowed only when the doctor holds {@code VIEW} or {@code MANAGE} on
     *       this subject. A doctor holding only {@code SUMMARY_READ} is refused, which is the
     *       privilege-escalation this method exists to prevent.
     *   <li>{@code PATIENT}: refused, always.
     * </ul>
     *
     * <p>A CARE archive is read only by {@code ADMIN} or a doctor with {@code VIEW}/{@code MANAGE}.
     * A researcher's validation grant opens the archive identity and its frozen snapshots, not the
     * raw clinical scores; see {@link #canView} for that separate, object-level permission.
     *
     * <p>{@code PATIENT} is checked <b>first</b> and wins over every other role: an account that
     * carries PATIENT alongside RESEARCHER or ADMIN still receives no raw scale scores. Every other
     * multi-role combination takes the most permissive applicable branch, so DOCTOR combined with
     * PATIENT still needs VIEW or MANAGE on the subject.
     */
    public boolean canReadRawScores(AppUserPrincipal principal, Long subjectId) {
        // Checked before anything else on purpose: a patient-facing response must never carry
        // raw scale scores, even when the same account also holds a clinician or research role.
        if (principal.roleCodes().contains("PATIENT")) {
            return false;
        }
        if (isCareArchive(subjectId)) {
            return canReadCareArchive(principal, subjectId);
        }
        if (hasFullRawScoreVisibility(principal)) {
            return true;
        }
        if (!principal.roleCodes().contains("DOCTOR")
                && !principal.roleCodes().contains("RESEARCHER")) {
            return false;
        }
        return permissionRepository.findPermissionTypes(subjectId, principal.userId()).stream()
                .anyMatch(RAW_SCORE_PERMISSION_TYPES::contains);
    }

    private boolean isCareArchive(Long subjectId) {
        String version = permissionRepository.findSubjectVersion(subjectId);
        return version != null && version.startsWith(InputVersions.CARE_PREFIX);
    }

    private boolean canReadCareArchive(AppUserPrincipal principal, Long subjectId) {
        return principal.roleCodes().contains("DOCTOR")
                && permissionRepository.findPermissionTypes(subjectId, principal.userId()).stream()
                    .anyMatch(RAW_SCORE_PERMISSION_TYPES::contains);
    }

    /**
     * A validation grant is object-level access, not role-wide access. It is deliberately limited to
     * the one CARE archive the doctor handed off and the administrator approved; it must not become
     * a shortcut to every care record. Project approval expiry and the patient's current research
     * consent are checked in the same query, so withdrawing either closes the door immediately.
     */
    private boolean hasApprovedResearchGrant(AppUserPrincipal principal, Long subjectId) {
        return principal.roleCodes().contains("RESEARCHER")
                && permissionRepository.countApprovedResearchGrants(
                                subjectId, principal.userId())
                        > 0;
    }

    /**
     * Filters a raw list of subjects down to those the principal may see.
     *
     * <p>{@code ADMIN} / {@code RESEARCHER} receive the input list unchanged. Other roles receive
     * only subjects whose {@code id} appears in {@code subject_permission} for their userId.
     *
     * <p><b>Important:</b> callers must filter <i>before</i> paging. Paging on the raw table then
     * filtering would produce wrong {@code total} values and pages that return fewer than {@code
     * pageSize} items.
     */
    public List<Subject> filterVisible(AppUserPrincipal principal, List<Subject> subjects) {
        if (hasFullVisibility(principal)) {
            return subjects;
        }
        Set<Long> granted =
                new HashSet<>(
                        permissionRepository.findDistinctSubjectIdByUserId(principal.userId()));
        return subjects.stream().filter(s -> granted.contains(s.getId())).toList();
    }

    /**
     * Returns the set of subject IDs the principal is allowed to see - <b>only meaningful when
     * {@link #hasFullVisibility} returns {@code false}</b>.
     *
     * <p>When {@code hasFullVisibility} is {@code true}, callers must ignore this result and query
     * the whole table instead. When {@code false}, the returned set (which may itself be empty if
     * the caller has zero grants) is the exact pagination window that must be used.
     *
     * <p>This deliberately avoids the ambiguity of the older design where an empty set meant two
     * opposite things ("see everything" vs. "see nothing").
     */
    public Set<Long> grantedSubjectIds(AppUserPrincipal principal) {
        return new HashSet<>(
                permissionRepository.findDistinctSubjectIdByUserId(principal.userId()));
    }

    /** Clinical writes are distinct from merely viewing a patient summary. */
    public boolean canWriteClinical(AppUserPrincipal principal, Long subjectId) {
        if (principal.roleCodes().contains("PATIENT")) return false;
        if (principal.roleCodes().contains("ADMIN")) return true;
        // Research-wide visibility must not become doctor-wide clinical write authority.
        return principal.roleCodes().contains("DOCTOR")
                && permissionRepository.findPermissionTypes(subjectId, principal.userId()).stream()
                        .anyMatch(RAW_SCORE_PERMISSION_TYPES::contains);
    }

    /**
     * Whether the principal may page the <b>whole</b> raw-score surface ({@code GET
     * /api/assessments}, {@code GET /api/assessment-tasks}).
     *
     * <p>This is {@link #hasFullVisibility} with the PATIENT veto applied first: an account that
     * also carries ADMIN or RESEARCHER must not regain the full table, because the same lists carry
     * riskScore and runId - exactly what {@link #canReadRawScores} already refuses for a PATIENT,
     * and what {@code GET /api/assessments/{id}} answers with 403 for the same account.
     */
    public boolean hasFullRawScoreVisibility(AppUserPrincipal principal) {
        if (principal.roleCodes().contains("PATIENT")) {
            return false;
        }
        return hasFullVisibility(principal);
    }

    /**
     * The subjects whose <b>raw assessment output</b> (riskScore, riskLevel, graph, runId) the
     * principal may read - the pagination window for {@code GET /api/assessments} and {@code GET
     * /api/assessment-tasks}.
     *
     * <p>Same rule as {@link #canReadRawScores}, applied as a set so the filter happens
     * <i>before</i> paging: filtering a page afterwards would leak the {@code total} and return
     * short pages. A PATIENT therefore gets an empty set (the patient-facing summary is a separate
     * endpoint), and a doctor holding only {@code SUMMARY_READ} is excluded just like {@code GET
     * /api/assessments/{id}} excludes them.
     */
    public Set<Long> rawScoreVisibleSubjectIds(AppUserPrincipal principal) {
        // PATIENT wins over every other role, exactly as canReadRawScores does.
        if (principal.roleCodes().contains("PATIENT")) {
            return Set.of();
        }
        if (!principal.roleCodes().contains("DOCTOR")
                && !principal.roleCodes().contains("RESEARCHER")) {
            return Set.of();
        }
        return new HashSet<>(
                permissionRepository.findDistinctSubjectIdByUserIdAndPermissionTypes(
                        principal.userId(), RAW_SCORE_PERMISSION_TYPES));
    }
}
