-- One row per subject, model artifact and source snapshot. A validation cohort
-- can therefore hold the same subject under more than one model version while
-- keeping the comparison set identical. Existing completed tasks are indexed
-- by the application backfill after startup, because H2 and MySQL JSON syntax
-- differs inside a Flyway migration.
CREATE TABLE validation_case_prediction (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    subject_id BIGINT NOT NULL,
    artifact_sha256 CHAR(64) NOT NULL,
    snapshot_id BIGINT NOT NULL,
    risk DECIMAL(6,5) NULL,
    input_sha256 CHAR(64) NULL,
    clinical_use BOOLEAN NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_validation_prediction_subject FOREIGN KEY (subject_id) REFERENCES subject(id),
    CONSTRAINT fk_validation_prediction_snapshot FOREIGN KEY (snapshot_id) REFERENCES research_table_snapshot(id),
    CONSTRAINT uq_validation_prediction_source UNIQUE (subject_id,artifact_sha256,snapshot_id)
);

CREATE INDEX idx_validation_prediction_subject_artifact
    ON validation_case_prediction(subject_id,artifact_sha256,created_at);
