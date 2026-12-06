package com.adcausalrisk.backend.research;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * V42 introduced validation_case_prediction. Completed tasks written before that
 * migration still need their predictions indexed so historical validation cohorts
 * do not silently lose cases after an upgrade.
 */
@Component
class ValidationPredictionBackfill {

    private final ResearchTableAssessmentService assessments;

    ValidationPredictionBackfill(ResearchTableAssessmentService assessments) {
        this.assessments = assessments;
    }

    @EventListener(ApplicationReadyEvent.class)
    void indexHistoricalPredictions() {
        assessments.backfillValidationPredictions();
    }
}
