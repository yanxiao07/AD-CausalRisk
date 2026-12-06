ALTER TABLE validation_cohort_report
    ADD COLUMN cohort_version_id CHAR(36) NULL;

ALTER TABLE validation_cohort_report
    ADD CONSTRAINT fk_validation_report_cohort_version
        FOREIGN KEY (cohort_version_id) REFERENCES research_cohort_version(id);

CREATE INDEX idx_validation_report_cohort
    ON validation_cohort_report(cohort_version_id, researcher_id, created_at);

ALTER TABLE validation_workflow_event
    ADD COLUMN cohort_version_id CHAR(36) NULL;
