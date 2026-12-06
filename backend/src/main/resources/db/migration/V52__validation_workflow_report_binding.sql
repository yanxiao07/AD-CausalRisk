ALTER TABLE validation_workflow_event
    ADD COLUMN report_id CHAR(36) NULL;

CREATE INDEX idx_validation_workflow_event_report
    ON validation_workflow_event(report_id);
