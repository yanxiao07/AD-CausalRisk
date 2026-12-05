-- Versioned corrections for structured features. A correction never overwrites
-- the row a clinician originally recorded; it supersedes it with a new version.
ALTER TABLE subject_feature ADD COLUMN version_no INT NOT NULL DEFAULT 1;
ALTER TABLE subject_feature ADD COLUMN is_current BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE subject_feature ADD COLUMN replaces_id BIGINT NULL;
ALTER TABLE subject_feature ADD COLUMN correction_reason VARCHAR(500) NULL;
ALTER TABLE subject_feature ADD COLUMN corrected_by BIGINT NULL;
ALTER TABLE subject_feature ADD COLUMN corrected_at TIMESTAMP NULL;
CREATE INDEX idx_subject_feature_current ON subject_feature (subject_id, is_current);
ALTER TABLE subject_feature ADD CONSTRAINT fk_subject_feature_replaces
    FOREIGN KEY (replaces_id) REFERENCES subject_feature (id) ON DELETE SET NULL;
ALTER TABLE subject_feature ADD CONSTRAINT fk_subject_feature_corrected_by
    FOREIGN KEY (corrected_by) REFERENCES sys_user (id) ON DELETE SET NULL;
