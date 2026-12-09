-- Old rows keep their original receipts. A non-null fingerprint identifies new,
-- resumable batches whose result_json holds the committed prefix of item receipts.
ALTER TABLE follow_up_batch_operation ADD COLUMN request_sha256 CHAR(64) NULL;
