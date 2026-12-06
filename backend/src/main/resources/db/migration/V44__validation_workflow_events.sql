CREATE TABLE validation_workflow_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    enrollment_id CHAR(36) NOT NULL,
    from_status VARCHAR(30) NULL,
    to_status VARCHAR(30) NOT NULL,
    action VARCHAR(30) NOT NULL,
    actor_id BIGINT NULL,
    comment VARCHAR(500) NULL,
    next_role VARCHAR(20) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_validation_workflow_enrollment
        FOREIGN KEY (enrollment_id) REFERENCES validation_cohort_enrollment(id),
    CONSTRAINT fk_validation_workflow_actor
        FOREIGN KEY (actor_id) REFERENCES sys_user(id) ON DELETE SET NULL,
    CONSTRAINT ck_validation_workflow_to_status
        CHECK (to_status IN ('DRAFT','PENDING_ADMIN','AUTHORIZED','IN_ANALYSIS','REPORTED','DOCTOR_REVIEW','CLOSED','RETURNED','REVOKED'))
);

CREATE INDEX idx_validation_workflow_event_enrollment
    ON validation_workflow_event(enrollment_id, created_at, id);
CREATE INDEX idx_validation_workflow_event_next_role
    ON validation_workflow_event(next_role, created_at);
