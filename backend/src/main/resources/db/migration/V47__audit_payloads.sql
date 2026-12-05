CREATE TABLE audit_payload (
    audit_log_id BIGINT NOT NULL PRIMARY KEY,
    request_json LONGTEXT NULL,
    response_json LONGTEXT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT fk_audit_payload_log FOREIGN KEY (audit_log_id) REFERENCES audit_log(id) ON DELETE CASCADE
);
