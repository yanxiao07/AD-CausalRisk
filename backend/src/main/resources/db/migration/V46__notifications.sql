-- Persisted in-app notifications for role hand-offs and operational reminders.
CREATE TABLE notification (
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    recipient_user_id BIGINT       NOT NULL,
    role_code         VARCHAR(20)  NOT NULL,
    title             VARCHAR(200) NOT NULL,
    detail            VARCHAR(1000) NULL,
    target            VARCHAR(500) NULL,
    read_at           DATETIME(6)  NULL,
    created_at        DATETIME(6)  NOT NULL,
    CONSTRAINT pk_notification PRIMARY KEY (id),
    CONSTRAINT fk_notification_recipient FOREIGN KEY (recipient_user_id) REFERENCES sys_user(id) ON DELETE CASCADE
);

CREATE INDEX idx_notification_recipient_unread
    ON notification (recipient_user_id, read_at, created_at);
CREATE INDEX idx_notification_role_created
    ON notification (role_code, created_at);
