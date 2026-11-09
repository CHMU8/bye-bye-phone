-- 可配置分钟时长。调用方在事务外暂时关闭外键，迁移后检查外键完整性。
ALTER TABLE app_config ADD COLUMN entertainment_minutes INTEGER NOT NULL DEFAULT 20
  CHECK (typeof(entertainment_minutes) = 'integer' AND entertainment_minutes BETWEEN 1 AND 120);
ALTER TABLE app_config ADD COLUMN rest_minutes INTEGER NOT NULL DEFAULT 60
  CHECK (typeof(rest_minutes) = 'integer' AND rest_minutes BETWEEN 1 AND 120);

CREATE TABLE play_cycle_v2 (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES control_session(id),
  ordinal INTEGER NOT NULL CHECK (ordinal > 0),
  budget_ms INTEGER NOT NULL CHECK (budget_ms BETWEEN 60000 AND 7200000 AND budget_ms % 60000 = 0),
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
INSERT INTO play_cycle_v2 (
  id, session_id, ordinal, budget_ms, observed_used_ms, measurement_precision, grant_source,
  grant_key, monitor_generation, platform_monitor_ref, status, prepared_at_ms, active_at_ms, exhausted_at_ms
)
SELECT id, session_id, ordinal, budget_ms, observed_used_ms, measurement_precision, grant_source,
  grant_key, monitor_generation, platform_monitor_ref, status, prepared_at_ms, active_at_ms, exhausted_at_ms FROM play_cycle;
DROP TABLE play_cycle;
ALTER TABLE play_cycle_v2 RENAME TO play_cycle;
CREATE UNIQUE INDEX one_live_cycle ON play_cycle (session_id) WHERE status IN ('PREPARING','ACTIVE');

CREATE TABLE rest_session_v2 (
  id TEXT PRIMARY KEY,
  session_id TEXT NOT NULL REFERENCES control_session(id),
  source_paper_id TEXT NOT NULL UNIQUE REFERENCES paper(id),
  trigger_reason TEXT NOT NULL CHECK (trigger_reason IN ('voluntary','paper_limit')),
  duration_ms INTEGER NOT NULL CHECK (duration_ms BETWEEN 60000 AND 7200000 AND duration_ms % 60000 = 0),
  started_wall_ms INTEGER NOT NULL,
  started_monotonic_ms INTEGER NOT NULL CHECK (started_monotonic_ms >= 0),
  boot_session_id TEXT NOT NULL,
  expected_wall_deadline_ms INTEGER NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('ACTIVE','EXPIRED','BYPASSED','SESSION_ENDED')),
  release_grant_key TEXT UNIQUE,
  finished_at_ms INTEGER
);
INSERT INTO rest_session_v2 (
  id, session_id, source_paper_id, trigger_reason, duration_ms, started_wall_ms, started_monotonic_ms,
  boot_session_id, expected_wall_deadline_ms, status, release_grant_key, finished_at_ms
)
SELECT id, session_id, source_paper_id, trigger_reason, duration_ms, started_wall_ms, started_monotonic_ms,
  boot_session_id, expected_wall_deadline_ms, status, release_grant_key, finished_at_ms FROM rest_session;
DROP TABLE rest_session;
ALTER TABLE rest_session_v2 RENAME TO rest_session;
CREATE UNIQUE INDEX one_active_rest ON rest_session (session_id) WHERE status = 'ACTIVE';

