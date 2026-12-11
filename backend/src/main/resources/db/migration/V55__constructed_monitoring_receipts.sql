CREATE TABLE research_monitoring_run (
    id CHAR(36) PRIMARY KEY,
    researcher_id BIGINT NOT NULL,
    fixture_version VARCHAR(48) NOT NULL,
    reference_batch_id VARCHAR(64) NOT NULL,
    current_batch_id VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL,
    report_json LONGTEXT NOT NULL,
    created_at DATETIME NOT NULL,
    CONSTRAINT fk_monitoring_owner FOREIGN KEY (researcher_id) REFERENCES sys_user(id),
    CONSTRAINT uq_monitoring_pair UNIQUE (researcher_id,fixture_version,reference_batch_id,current_batch_id),
    CONSTRAINT ck_monitoring_status CHECK (status IN ('COMPLETE','COMPLETE_WITH_LIMITATIONS','SUPPRESSED','BLOCKED'))
);
