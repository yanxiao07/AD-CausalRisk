ALTER TABLE validation_cohort_enrollment ADD COLUMN workflow_status VARCHAR(30) NOT NULL DEFAULT 'AUTHORIZED';

ALTER TABLE validation_cohort_enrollment ADD CONSTRAINT ck_validation_workflow_status
    CHECK (workflow_status IN ('DRAFT','PENDING_ADMIN','AUTHORIZED','IN_ANALYSIS','REPORTED','DOCTOR_REVIEW','CLOSED','RETURNED','REVOKED'));

CREATE INDEX idx_validation_enrollment_workflow ON validation_cohort_enrollment(workflow_status, project_code);
