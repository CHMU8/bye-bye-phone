-- 不玩手机 SQLite 结构设计 1.0
-- 仅用于设计验证，不包含应用实现或真实用户数据。
PRAGMA foreign_keys = ON;

CREATE TABLE app_config (
  singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
  rule_version TEXT NOT NULL,
  school_stage TEXT NOT NULL CHECK (school_stage IN ('primary','junior','senior')),
  grade_tag TEXT,
  device_scenario TEXT NOT NULL CHECK (device_scenario IN ('child_own','parent_loan')),
  control_mode TEXT NOT NULL CHECK (control_mode IN ('standard','managed')),
  selected_app_set_id TEXT,
  daily_limit_seconds INTEGER CHECK (daily_limit_seconds IS NULL),
  revision INTEGER NOT NULL DEFAULT 1 CHECK (revision > 0),
  updated_at_ms INTEGER NOT NULL
);

CREATE TABLE selected_app_set (
  id TEXT PRIMARY KEY,
  platform TEXT NOT NULL CHECK (platform IN ('android','ios','harmony')),
  semantics TEXT NOT NULL CHECK (semantics IN ('selected_apps','allowlist_complement')),
  protected_payload BLOB NOT NULL,
  selection_hash TEXT NOT NULL,
  capability_version TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL
);

CREATE TABLE content_bundle (
  id TEXT PRIMARY KEY,
  version TEXT NOT NULL,
  sha256 TEXT NOT NULL UNIQUE,
  signature_key_id TEXT NOT NULL,
  schema_version INTEGER NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('staged','verified','active','retired','rejected')),
  private_path TEXT NOT NULL,
  activated_at_ms INTEGER,
  created_at_ms INTEGER NOT NULL
);

CREATE TABLE control_session (
  id TEXT PRIMARY KEY,
  rule_version TEXT NOT NULL,
  config_snapshot_json TEXT NOT NULL,
  phase TEXT NOT NULL CHECK (phase IN ('IDLE','ARMING_PLAY','PLAYING','EXAM','RESTING','STOPPING')),
  health TEXT NOT NULL CHECK (health IN ('PENDING','ACTIVE','DEGRADED','UNAVAILABLE')),
  runtime_hold TEXT,
  state_version INTEGER NOT NULL DEFAULT 1 CHECK (state_version > 0),
  current_cycle_id TEXT,
  current_paper_id TEXT,
  current_rest_id TEXT,
  selected_app_set_id TEXT NOT NULL REFERENCES selected_app_set(id),
  started_at_ms INTEGER NOT NULL,
  ended_at_ms INTEGER,
  updated_at_ms INTEGER NOT NULL
);
CREATE UNIQUE INDEX one_open_session ON control_session ((1)) WHERE ended_at_ms IS NULL;

CREATE TABLE play_cycle (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES control_session(id),
  ordinal INTEGER NOT NULL CHECK (ordinal > 0),
  budget_ms INTEGER NOT NULL CHECK (budget_ms = 1200000),
  observed_used_ms INTEGER CHECK (observed_used_ms IS NULL OR observed_used_ms >= 0),
  measurement_precision TEXT NOT NULL CHECK (measurement_precision IN ('exact','estimated','threshold_only')),
  grant_source TEXT NOT NULL CHECK (grant_source IN ('session_start','paper_pass','rest_expired','parent_override')),
  grant_key TEXT NOT NULL UNIQUE,
  monitor_generation INTEGER NOT NULL CHECK (monitor_generation > 0),
  platform_monitor_ref TEXT,
  status TEXT NOT NULL CHECK (status IN ('PREPARING','ACTIVE','EXHAUSTED','REVOKED')),
  prepared_at_ms INTEGER NOT NULL,
  active_at_ms INTEGER,
  exhausted_at_ms INTEGER,
  UNIQUE (session_id, ordinal)
);
CREATE UNIQUE INDEX one_live_cycle ON play_cycle (session_id) WHERE status IN ('PREPARING','ACTIVE');

CREATE TABLE paper (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES control_session(id),
  source_cycle_id TEXT NOT NULL UNIQUE REFERENCES play_cycle(id),
  rule_version TEXT NOT NULL,
  bundle_id TEXT NOT NULL REFERENCES content_bundle(id),
  seed TEXT NOT NULL,
  school_stage TEXT NOT NULL CHECK (school_stage IN ('primary','junior','senior')),
  grade_tag TEXT,
  status TEXT NOT NULL CHECK (status IN ('PREPARING','ACTIVE','COMPLETED','ABANDONED_REST','CAPPED','PARENT_RELEASED')),
  question_count INTEGER NOT NULL DEFAULT 6 CHECK (question_count >= 6 AND question_count <= 100 AND question_count % 2 = 0),
  incorrect_count INTEGER NOT NULL DEFAULT 0 CHECK (incorrect_count >= 0 AND incorrect_count <= 47),
  correct_count INTEGER NOT NULL DEFAULT 0 CHECK (correct_count >= 0 AND correct_count <= question_count),
  focus_instance_id TEXT,
  revision INTEGER NOT NULL DEFAULT 1 CHECK (revision > 0),
  created_at_ms INTEGER NOT NULL,
  closed_at_ms INTEGER,
  CHECK (question_count = 6 + 2 * incorrect_count)
);
CREATE UNIQUE INDEX one_live_paper ON paper (session_id) WHERE status IN ('PREPARING','ACTIVE');

CREATE TABLE paper_question (
  instance_id TEXT PRIMARY KEY,
  paper_id TEXT NOT NULL REFERENCES paper(id),
  ordinal INTEGER NOT NULL CHECK (ordinal > 0 AND ordinal <= 100),
  question_id TEXT NOT NULL,
  bundle_id TEXT NOT NULL REFERENCES content_bundle(id),
  subject TEXT NOT NULL CHECK (subject IN ('english','chinese','math')),
  origin TEXT NOT NULL CHECK (origin IN ('initial','penalty')),
  origin_attempt_id TEXT,
  question_snapshot_json TEXT NOT NULL,
  answer_key_ref TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('PENDING','EXPLANATION','CORRECTION_REQUIRED','CORRECT')),
  incorrect_count INTEGER NOT NULL DEFAULT 0 CHECK (incorrect_count >= 0),
  answered_at_ms INTEGER,
  UNIQUE (paper_id, ordinal)
);
CREATE INDEX question_lookup ON paper_question (paper_id, status, ordinal);

CREATE TABLE answer_attempt (
  id TEXT PRIMARY KEY,
  request_id TEXT NOT NULL UNIQUE,
  paper_id TEXT NOT NULL REFERENCES paper(id),
  instance_id TEXT NOT NULL REFERENCES paper_question(instance_id),
  attempt_ordinal INTEGER NOT NULL CHECK (attempt_ordinal > 0),
  normalized_answer_json TEXT NOT NULL,
  result TEXT NOT NULL CHECK (result IN ('CORRECT','INCORRECT')),
  added_question_count INTEGER NOT NULL CHECK (added_question_count IN (0,2)),
  revision_before INTEGER NOT NULL,
  revision_after INTEGER NOT NULL,
  created_at_ms INTEGER NOT NULL,
  UNIQUE (instance_id, attempt_ordinal),
  CHECK ((result = 'CORRECT' AND added_question_count = 0) OR (result = 'INCORRECT' AND added_question_count = 2)),
  CHECK (revision_after = revision_before + 1)
);

CREATE TABLE rest_session (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES control_session(id),
  source_paper_id TEXT NOT NULL UNIQUE REFERENCES paper(id),
  trigger_reason TEXT NOT NULL CHECK (trigger_reason IN ('voluntary','paper_limit')),
  duration_ms INTEGER NOT NULL CHECK (duration_ms = 3600000),
  started_wall_ms INTEGER NOT NULL,
  started_monotonic_ms INTEGER NOT NULL CHECK (started_monotonic_ms >= 0),
  boot_session_id TEXT NOT NULL,
  expected_wall_deadline_ms INTEGER NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('ACTIVE','EXPIRED','BYPASSED','SESSION_ENDED')),
  release_grant_key TEXT UNIQUE,
  finished_at_ms INTEGER
);
CREATE UNIQUE INDEX one_active_rest ON rest_session (session_id) WHERE status = 'ACTIVE';

CREATE TABLE policy_operation (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES control_session(id),
  cycle_id TEXT REFERENCES play_cycle(id),
  operation_key TEXT NOT NULL UNIQUE,
  kind TEXT NOT NULL CHECK (kind IN ('APPLY_RESTRICTION','ARM_MONITOR','RELEASE_RESTRICTION','CLEAR_OWN_POLICIES')),
  target_generation INTEGER NOT NULL,
  intent_json TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('QUEUED','EXECUTING','SUCCEEDED','FAILED','CANCELLED')),
  attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  platform_receipt_json TEXT,
  last_error_code TEXT,
  created_at_ms INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);
CREATE INDEX pending_policy_operations ON policy_operation (session_id, status, created_at_ms);

CREATE TABLE platform_snapshot (
  session_id TEXT PRIMARY KEY REFERENCES control_session(id),
  state_version INTEGER NOT NULL,
  authorization_status TEXT NOT NULL,
  desired_restriction TEXT NOT NULL CHECK (desired_restriction IN ('restricted','allowed','clear_own')),
  observed_restriction TEXT NOT NULL CHECK (observed_restriction IN ('restricted','allowed','unknown','partial')),
  verification_level TEXT NOT NULL CHECK (verification_level IN ('requested','api_accepted','query_verified')),
  active_monitor_generation INTEGER,
  last_checked_at_ms INTEGER NOT NULL,
  sanitized_error_json TEXT
);

CREATE TABLE command_result (
  request_id TEXT PRIMARY KEY,
  session_id TEXT REFERENCES control_session(id),
  command_name TEXT NOT NULL,
  input_digest TEXT NOT NULL,
  result_json TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL
);

CREATE TABLE processed_system_event (
  platform TEXT NOT NULL CHECK (platform IN ('android','ios','harmony')),
  session_id TEXT NOT NULL REFERENCES control_session(id),
  event_key TEXT NOT NULL,
  monitor_generation INTEGER NOT NULL,
  outcome TEXT NOT NULL CHECK (outcome IN ('APPLIED','DUPLICATE','STALE','DEFERRED')),
  created_at_ms INTEGER NOT NULL,
  PRIMARY KEY (platform, session_id, event_key)
);

CREATE TABLE audit_event (
  sequence INTEGER PRIMARY KEY AUTOINCREMENT,
  session_id TEXT,
  category TEXT NOT NULL,
  event_code TEXT NOT NULL,
  state_version INTEGER,
  redacted_payload_json TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL
);

CREATE TABLE schema_migration (
  version INTEGER PRIMARY KEY,
  migration_hash TEXT NOT NULL,
  applied_at_ms INTEGER NOT NULL
);
