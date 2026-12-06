-- Patient master index and reversible multi-archive merge.
CREATE TABLE patient (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    patient_code VARCHAR(50)  NOT NULL,
    display_name VARCHAR(100) NOT NULL,
    status       VARCHAR(20)  NOT NULL,
    created_by   BIGINT       NOT NULL,
    created_at   DATETIME(6)  NOT NULL,
    updated_at   DATETIME(6)  NOT NULL,
    CONSTRAINT pk_patient PRIMARY KEY (id),
    CONSTRAINT uq_patient_code UNIQUE (patient_code),
    CONSTRAINT ck_patient_status CHECK (status IN ('ACTIVE', 'MERGED')),
    CONSTRAINT fk_patient_creator FOREIGN KEY (created_by) REFERENCES sys_user(id)
);

ALTER TABLE subject ADD COLUMN patient_id BIGINT NULL;
ALTER TABLE subject ADD CONSTRAINT fk_subject_patient
    FOREIGN KEY (patient_id) REFERENCES patient(id);
CREATE INDEX idx_subject_patient ON subject (patient_id);

CREATE TABLE patient_merge_operation (
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    patient_id      BIGINT       NOT NULL,
    reason          VARCHAR(500) NOT NULL,
    operator_id     BIGINT       NOT NULL,
    created_at      DATETIME(6)  NOT NULL,
    rolled_back_at  DATETIME(6)  NULL,
    rolled_back_by  BIGINT       NULL,
    rollback_reason VARCHAR(500) NULL,
    CONSTRAINT pk_patient_merge_operation PRIMARY KEY (id),
    CONSTRAINT fk_patient_merge_patient FOREIGN KEY (patient_id) REFERENCES patient(id),
    CONSTRAINT fk_patient_merge_operator FOREIGN KEY (operator_id) REFERENCES sys_user(id),
    CONSTRAINT fk_patient_merge_rollback_by FOREIGN KEY (rolled_back_by) REFERENCES sys_user(id)
);

CREATE TABLE patient_merge_member (
    merge_id           BIGINT NOT NULL,
    subject_id         BIGINT NOT NULL,
    previous_patient_id BIGINT NULL,
    CONSTRAINT pk_patient_merge_member PRIMARY KEY (merge_id, subject_id),
    CONSTRAINT fk_patient_merge_member_merge FOREIGN KEY (merge_id)
        REFERENCES patient_merge_operation(id),
    CONSTRAINT fk_patient_merge_member_subject FOREIGN KEY (subject_id)
        REFERENCES subject(id),
    CONSTRAINT fk_patient_merge_member_previous FOREIGN KEY (previous_patient_id)
        REFERENCES patient(id)
);

CREATE INDEX idx_patient_merge_operation_patient ON patient_merge_operation (patient_id, created_at);
