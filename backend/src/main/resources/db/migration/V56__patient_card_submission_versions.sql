ALTER TABLE patient_card_draft_preview ADD COLUMN published BOOLEAN;
ALTER TABLE patient_flash_card ADD COLUMN review_version BIGINT NOT NULL DEFAULT 0;
