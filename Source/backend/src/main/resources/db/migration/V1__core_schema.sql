-- InclusiveCI core schema (durable-integration design, "Data Models").
-- Runs as the migrator role in schema inclusiveci. Table, sequence and default privileges for the
-- runtime role come from the migrator's default privileges (SELECT/INSERT/UPDATE on tables,
-- USAGE/SELECT on sequences); this migration only removes what the runtime role must not have.

CREATE TABLE comparison_run (
  id bigserial PRIMARY KEY,
  repository_id bigint NOT NULL CHECK (repository_id >= 1),
  repository_full_name text NOT NULL,
  installation_id bigint NOT NULL CHECK (installation_id >= 1),
  pull_request_number int NOT NULL CHECK (pull_request_number >= 1),
  run_id uuid NOT NULL,
  attempt int NOT NULL CHECK (attempt BETWEEN 1 AND 100),
  base_selection text NOT NULL,
  base_sha char(40) NOT NULL, head_sha char(40) NOT NULL,
  manifest_sha256 char(64) NOT NULL, configuration_hash char(64) NOT NULL, scanner_revision char(40) NOT NULL,
  upload_token_sha256 char(64) NOT NULL,
  superseded_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (run_id, attempt),
  UNIQUE (repository_id, pull_request_number, run_id, attempt));

CREATE TABLE side_upload (
  id bigserial PRIMARY KEY,
  run_pk bigint NOT NULL REFERENCES comparison_run(id),
  side text NOT NULL CHECK (side IN ('BASE','HEAD')),
  scan_result bytea NOT NULL, scan_result_sha256 char(64) NOT NULL,
  provenance bytea NOT NULL, provenance_sha256 char(64) NOT NULL,
  received_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (run_pk, side));

CREATE TABLE evaluation (
  id bigserial PRIMARY KEY,
  run_pk bigint NOT NULL UNIQUE REFERENCES comparison_run(id),
  comparison_status text NOT NULL, outcome text NOT NULL,
  comparison_json bytea NOT NULL, decision_json bytea NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now());

CREATE TABLE check_publication (
  id bigserial PRIMARY KEY,
  external_id text NOT NULL UNIQUE,
  repository_id bigint NOT NULL, repository_full_name text NOT NULL, installation_id bigint NOT NULL,
  pull_request_number int NOT NULL, head_sha char(40) NOT NULL, check_name text NOT NULL,
  check_status text NOT NULL CHECK (check_status = 'completed'),
  conclusion text NOT NULL CHECK (conclusion IN ('success','failure')),
  title text NOT NULL CHECK (length(title) <= 255), summary text NOT NULL CHECK (length(summary) <= 65535),
  state text NOT NULL CHECK (state IN ('PENDING','IN_PROGRESS','RETRY','UNCERTAIN','PUBLISHED','DEAD','SUPERSEDED')),
  attempts int NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now(),
  lease_until timestamptz, check_run_id bigint, last_error_code text,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now());

CREATE TABLE check_publication_audit (
  id bigserial PRIMARY KEY, publication_id bigint NOT NULL REFERENCES check_publication(id),
  at timestamptz NOT NULL DEFAULT now(), action text NOT NULL, http_status int, outcome_code text NOT NULL);

-- immutable evidence and append-only audit for the runtime role
REVOKE UPDATE, DELETE, TRUNCATE ON side_upload, evaluation, check_publication_audit FROM inclusiveci_app;
REVOKE ALL ON flyway_schema_history FROM inclusiveci_app;
