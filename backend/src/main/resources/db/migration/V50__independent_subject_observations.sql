-- Independent clinical observations with an append-only version chain.
CREATE TABLE subject_observation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    observation_name VARCHAR(100) NOT NULL,
    observation_value VARCHAR(500) NULL,
    unit VARCHAR(40) NULL,
    observed_at DATE NOT NULL,
    source VARCHAR(40) NULL,
    missing_reason VARCHAR(200) NULL,
    data_version VARCHAR(100) NULL,
    version_no INT NOT NULL DEFAULT 1,
    is_current BOOLEAN NOT NULL DEFAULT TRUE,
    replaces_id BIGINT NULL,
    correction_reason VARCHAR(500) NULL,
    corrected_by BIGINT NULL,
    corrected_at TIMESTAMP NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_subject_observation_subject FOREIGN KEY (subject_id) REFERENCES subject(id) ON DELETE CASCADE,
    CONSTRAINT fk_subject_observation_replaces FOREIGN KEY (replaces_id) REFERENCES subject_observation(id) ON DELETE SET NULL,
    CONSTRAINT fk_subject_observation_actor FOREIGN KEY (corrected_by) REFERENCES sys_user(id) ON DELETE SET NULL,
    CONSTRAINT uk_subject_observation_version UNIQUE (subject_id, observation_name, observed_at, version_no)
);
CREATE INDEX idx_subject_observation_current ON subject_observation(subject_id, is_current);
