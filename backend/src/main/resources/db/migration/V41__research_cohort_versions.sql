-- Phase 3: immutable research cohort versions + outcome completeness metadata.
ALTER TABLE validation_follow_up ADD COLUMN loss_reason VARCHAR(40) NULL;
ALTER TABLE validation_follow_up ADD COLUMN last_confirmed_date DATE NULL;
ALTER TABLE validation_follow_up ADD CONSTRAINT ck_validation_loss_reason
    CHECK (loss_reason IS NULL OR loss_reason IN (
        'LOST_TO_FOLLOW_UP', 'WITHDREW', 'REFUSED', 'TRANSFERRED', 'DECEASED', 'OTHER'));

CREATE TABLE research_cohort_version (
    id CHAR(36) NOT NULL PRIMARY KEY,
    project_code VARCHAR(50) NOT NULL,
    version_no INT NOT NULL,
    name VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    criteria_json LONGTEXT NOT NULL,
    preview_case_count INT NOT NULL DEFAULT 0,
    frozen_case_count INT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    frozen_by BIGINT NULL,
    frozen_at DATETIME(6) NULL,
    CONSTRAINT uq_research_cohort_version UNIQUE (project_code, version_no),
    CONSTRAINT ck_research_cohort_status CHECK (status IN ('DRAFT', 'FROZEN', 'ARCHIVED')),
    CONSTRAINT fk_research_cohort_project FOREIGN KEY (project_code)
        REFERENCES research_project(project_code),
    CONSTRAINT fk_research_cohort_creator FOREIGN KEY (created_by) REFERENCES sys_user(id),
    CONSTRAINT fk_research_cohort_freezer FOREIGN KEY (frozen_by) REFERENCES sys_user(id)
);
CREATE INDEX idx_research_cohort_project_status
    ON research_cohort_version (project_code, status, version_no);

CREATE TABLE research_cohort_case (
    cohort_version_id CHAR(36) NOT NULL,
    subject_id BIGINT NOT NULL,
    enrollment_id CHAR(36) NULL,
    case_code VARCHAR(50) NOT NULL,
    PRIMARY KEY (cohort_version_id, subject_id),
    CONSTRAINT uq_research_cohort_case_code UNIQUE (cohort_version_id, case_code),
    CONSTRAINT fk_research_cohort_case_version FOREIGN KEY (cohort_version_id)
        REFERENCES research_cohort_version(id),
    CONSTRAINT fk_research_cohort_case_subject FOREIGN KEY (subject_id) REFERENCES subject(id)
);
CREATE INDEX idx_research_cohort_case_subject
    ON research_cohort_case (subject_id);
