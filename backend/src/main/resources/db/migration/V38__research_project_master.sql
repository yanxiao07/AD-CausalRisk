-- Phase 0: research project master data and explicit authorization review state.
--
-- The existing validation cohort was authorized with a free-text project code only.
-- This migration introduces the project/member master data and marks every legacy
-- enrollment REVIEW_REQUIRED so it cannot silently keep passing under the new rules.
CREATE TABLE research_project (
    project_code VARCHAR(50) NOT NULL PRIMARY KEY,
    name VARCHAR(150) NOT NULL,
    status VARCHAR(20) NOT NULL,
    ethics_ref VARCHAR(150) NULL,
    approval_expires_at DATE NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT ck_research_project_status
        CHECK (status IN ('ACTIVE', 'SUSPENDED', 'ARCHIVED', 'REVIEW_REQUIRED')),
    CONSTRAINT fk_research_project_creator FOREIGN KEY (created_by) REFERENCES sys_user(id)
);

CREATE TABLE research_project_member (
    project_code VARCHAR(50) NOT NULL,
    user_id BIGINT NOT NULL,
    member_role VARCHAR(20) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    added_by BIGINT NOT NULL,
    added_at DATETIME(6) NOT NULL,
    PRIMARY KEY (project_code, user_id),
    CONSTRAINT ck_research_project_member_role
        CHECK (member_role IN ('RESEARCHER', 'DOCTOR', 'ADMIN')),
    CONSTRAINT fk_research_project_member_project
        FOREIGN KEY (project_code) REFERENCES research_project(project_code),
    CONSTRAINT fk_research_project_member_user
        FOREIGN KEY (user_id) REFERENCES sys_user(id),
    CONSTRAINT fk_research_project_member_added_by
        FOREIGN KEY (added_by) REFERENCES sys_user(id)
);

-- Keep legacy projects visible for review, but never grant them automatically.
INSERT INTO research_project
    (project_code, name, status, created_by, created_at, updated_at)
SELECT DISTINCT e.project_code, e.project_code, 'REVIEW_REQUIRED',
       (SELECT MIN(id) FROM sys_user), CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM validation_cohort_enrollment e;

INSERT INTO research_project_member
    (project_code, user_id, member_role, active, added_by, added_at)
SELECT DISTINCT e.project_code, e.researcher_id, 'RESEARCHER', TRUE,
       (SELECT MIN(id) FROM sys_user), CURRENT_TIMESTAMP
FROM validation_cohort_enrollment e;

ALTER TABLE validation_cohort_enrollment ADD COLUMN review_status VARCHAR(20) NOT NULL DEFAULT 'REVIEW_REQUIRED';
ALTER TABLE validation_cohort_enrollment ADD COLUMN reviewed_by BIGINT NULL;
ALTER TABLE validation_cohort_enrollment ADD COLUMN reviewed_at DATETIME(6) NULL;
ALTER TABLE validation_cohort_enrollment ADD COLUMN review_note VARCHAR(500) NULL;
ALTER TABLE validation_cohort_enrollment ADD COLUMN consent_record_id BIGINT NULL;

ALTER TABLE validation_cohort_enrollment ADD CONSTRAINT ck_validation_enrollment_review
    CHECK (review_status IN ('APPROVED', 'REVIEW_REQUIRED', 'REJECTED'));
ALTER TABLE validation_cohort_enrollment ADD CONSTRAINT fk_validation_enrollment_project
    FOREIGN KEY (project_code) REFERENCES research_project(project_code);
ALTER TABLE validation_cohort_enrollment ADD CONSTRAINT fk_validation_enrollment_reviewer
    FOREIGN KEY (reviewed_by) REFERENCES sys_user(id);
ALTER TABLE validation_cohort_enrollment ADD CONSTRAINT fk_validation_enrollment_consent
    FOREIGN KEY (consent_record_id) REFERENCES patient_consent_record(id);

CREATE INDEX idx_validation_enrollment_review
    ON validation_cohort_enrollment (project_code, review_status);
