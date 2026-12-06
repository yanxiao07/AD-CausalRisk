-- Phase 2: idempotent, server-side validation grant batches.
CREATE TABLE validation_grant_batch (
    id CHAR(36) NOT NULL PRIMARY KEY,
    idempotency_key VARCHAR(120) NOT NULL,
    preview_hash CHAR(64) NOT NULL,
    project_code VARCHAR(50) NOT NULL,
    authorization_ref VARCHAR(150) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    case_count INT NOT NULL,
    patient_count INT NOT NULL,
    researcher_count INT NOT NULL,
    created_count INT NOT NULL,
    existing_count INT NOT NULL,
    skipped_count INT NOT NULL,
    result_json LONGTEXT NOT NULL,
    CONSTRAINT uq_validation_grant_batch_key UNIQUE (created_by, idempotency_key),
    CONSTRAINT fk_validation_grant_batch_project
        FOREIGN KEY (project_code) REFERENCES research_project(project_code),
    CONSTRAINT fk_validation_grant_batch_creator
        FOREIGN KEY (created_by) REFERENCES sys_user(id)
);

CREATE INDEX idx_validation_grant_batch_project
    ON validation_grant_batch (project_code, created_at);
