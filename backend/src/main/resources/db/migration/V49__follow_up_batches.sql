-- Idempotency record for doctor bulk follow-up scheduling. Each request is
-- executed item-by-item; the stored result is replayed for the same key.
CREATE TABLE follow_up_batch_operation (
  id              CHAR(36)     NOT NULL,
  idempotency_key VARCHAR(100) NOT NULL,
  created_by      BIGINT       NOT NULL,
  created_at      TIMESTAMP    NOT NULL,
  result_json     LONGTEXT     NULL,
  CONSTRAINT pk_follow_up_batch PRIMARY KEY (id),
  CONSTRAINT uq_follow_up_batch_key UNIQUE (created_by, idempotency_key),
  CONSTRAINT fk_follow_up_batch_user FOREIGN KEY (created_by) REFERENCES sys_user (id)
);
