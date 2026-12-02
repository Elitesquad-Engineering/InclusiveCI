-- Check publisher bookkeeping (durable-integration Task 6, Req 5.2, 5.7, 5.8). V1 is unchanged.
-- superseded_at: set by CheckPublicationQueue.supersede on every unfinished row of an older run,
--   including rows a publisher holds IN_PROGRESS, so the publisher can re-check it under the row
--   lock before calling GitHub and before marking a row PUBLISHED.
-- lease_token: identifies the publisher that holds the current lease; a publisher whose lease was
--   taken over (expired) never writes the row again.
-- state_after: the outbox state an audited call or transition left the row in.
ALTER TABLE check_publication ADD COLUMN superseded_at timestamptz;
ALTER TABLE check_publication ADD COLUMN lease_token uuid;
ALTER TABLE check_publication_audit ADD COLUMN state_after text
  CHECK (state_after IN ('PENDING','IN_PROGRESS','RETRY','UNCERTAIN','PUBLISHED','DEAD','SUPERSEDED'));
CREATE INDEX check_publication_due ON check_publication (next_attempt_at, id)
  WHERE state IN ('PENDING','RETRY','UNCERTAIN','IN_PROGRESS');
