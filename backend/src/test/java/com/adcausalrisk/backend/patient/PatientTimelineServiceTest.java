package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.followup.entity.FollowUpPlan;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Patient timeline must prefer the latest patient response over the plan's stored status. */
class PatientTimelineServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-04T00:00:00Z");

    @Test
    void confirmedResponseWinsOverPlannedStatus() {
        FollowUpPlan plan = plan(NOW.plusSeconds(3600), FollowUpPlan.Status.PLANNED);

        assertThat(PatientTimelineService.followUpStatusText(plan, NOW, "CONFIRMED"))
                .isEqualTo("已确认");
    }

    @Test
    void rescheduleRequestIsShownAsPendingHospitalAction() {
        FollowUpPlan plan = plan(NOW.plusSeconds(3600), FollowUpPlan.Status.PLANNED);

        assertThat(PatientTimelineService.followUpStatusText(plan, NOW, "RESCHEDULE_REQUESTED"))
                .isEqualTo("改期待医院处理");
    }

    @Test
    void cancelledResponseWinsOverPlannedStatus() {
        FollowUpPlan plan = plan(NOW.plusSeconds(3600), FollowUpPlan.Status.PLANNED);

        assertThat(PatientTimelineService.followUpStatusText(plan, NOW, "CANCELLED"))
                .isEqualTo("已取消");
    }

    @Test
    void withoutResponseFallsBackToOverduePlanStatus() {
        FollowUpPlan plan = plan(NOW.minusSeconds(3600), FollowUpPlan.Status.PLANNED);

        assertThat(PatientTimelineService.followUpStatusText(plan, NOW, null))
                .isEqualTo("已过期未完成");
    }

    private static FollowUpPlan plan(Instant scheduledAt, FollowUpPlan.Status status) {
        FollowUpPlan plan = new FollowUpPlan(1L, scheduledAt, "认知量表复查", 3L);
        if (status != FollowUpPlan.Status.PLANNED) {
            plan.changeStatus(status);
        }
        return plan;
    }
}
