-- 1. 活动层：最小幂等贡献账本
CREATE TABLE IF NOT EXISTS usage_contributions (
  contrib_key        TEXT PRIMARY KEY,   -- 跨物理代稳定逻辑键（按三平台身份表生成）
  platform           TEXT NOT NULL,
  source_key         TEXT NOT NULL,
  scope_key          TEXT NOT NULL,      -- 重建切流粒度（单会话或单源）
  generation         INTEGER NOT NULL,
  session_key        TEXT NOT NULL,
  session_title      TEXT,
  project_hint       TEXT,
  synthetic          INTEGER NOT NULL DEFAULT 0,
  occurred_at_ms     INTEGER NOT NULL,
  local_date         TEXT NOT NULL,      -- YYYY-MM-DD（继承活动快照 time_zone）
  local_hour         INTEGER NOT NULL,   -- 0..23
  model              TEXT NOT NULL,
  effort             TEXT,               -- NULL | 'off'|'minimal'|'low'|'medium'|'high'|'xhigh'...
  measure_basis      TEXT NOT NULL,      -- 'as_reported' | 'includes_cache_read' | 'excludes_cache_read'
  visible_in_branch  INTEGER NOT NULL DEFAULT 1,
  counted_request    INTEGER NOT NULL DEFAULT 1,
  measured_request   INTEGER NOT NULL DEFAULT 0,
  input_tokens       INTEGER,            -- NULL 表示缺失，与 0 严格区分
  cached_tokens      INTEGER,
  output_tokens      INTEGER,
  thinking_tokens    INTEGER,
  duration_ms        INTEGER,
  ttft_ms            INTEGER,
  cost_usd           REAL,
  cost_basis         TEXT,
  time_zone          TEXT NOT NULL,
  rules_version      INTEGER NOT NULL DEFAULT 1
);
CREATE INDEX IF NOT EXISTS idx_contrib_scope ON usage_contributions(scope_key);
CREATE INDEX IF NOT EXISTS idx_contrib_date_platform ON usage_contributions(local_date, platform, session_key);
CREATE INDEX IF NOT EXISTS idx_contrib_session ON usage_contributions(session_key, visible_in_branch);

-- 2. 活动层：会话级物化概览（服务单会话 /context 与 /telemetry 概览）
CREATE TABLE IF NOT EXISTS session_summary (
  session_key        TEXT PRIMARY KEY,
  platform           TEXT NOT NULL,
  scope_key          TEXT NOT NULL,
  generation         INTEGER NOT NULL,
  coverage_status    TEXT NOT NULL,      -- 'complete' | 'partial' | 'stale'
  freshness_at_ms    INTEGER NOT NULL,
  occupied_tokens    INTEGER,
  window_tokens      INTEGER,
  compaction_limit   INTEGER,
  latest_input       INTEGER,
  latest_cached      INTEGER,
  latest_output      INTEGER,
  latest_status      TEXT,
  model_id           TEXT,
  model_label        TEXT,
  actual_model_id    TEXT,
  thinking_effort    TEXT,
  total_calls        INTEGER NOT NULL DEFAULT 0,
  main_calls         INTEGER NOT NULL DEFAULT 0,
  compaction_calls   INTEGER NOT NULL DEFAULT 0,
  compaction_count   INTEGER NOT NULL DEFAULT 0,
  last_compacted_at  TEXT,
  total_prompt       INTEGER,
  total_cached       INTEGER,
  total_output       INTEGER,
  total_thinking     INTEGER,
  speed_tokens       INTEGER NOT NULL DEFAULT 0,
  speed_ms           INTEGER NOT NULL DEFAULT 0,
  speed_samples      INTEGER NOT NULL DEFAULT 0,
  ttft_total_ms      INTEGER NOT NULL DEFAULT 0,
  ttft_samples       INTEGER NOT NULL DEFAULT 0,
  cost_usd           REAL,
  cost_basis         TEXT,
  priced_calls       INTEGER NOT NULL DEFAULT 0,
  models_json        TEXT,
  buckets_json       TEXT,
  env_json           TEXT
);

-- 3. 活动层：按日可去重细粒度桶（严格复用 gateway/recap/aggregate.mjs _rollupBuckets 语义！）
-- 维度：(platform, date, hour, model, effort_key, session_key, time_zone)，完整保留 effort 与 latest_at_ms
-- 周/月回顾直接由此表喂给既有 buildRollupSnapshot 语义，精确去重独立会话数、thinkingEfforts、模型/小时/项目排名，不另造第二套统计器！
CREATE TABLE IF NOT EXISTS daily_rollup_buckets (
  platform           TEXT NOT NULL,
  date               TEXT NOT NULL,      -- YYYY-MM-DD（继承活动快照 time_zone）
  hour               INTEGER NOT NULL,   -- 0..23
  model              TEXT NOT NULL,
  effort_key         TEXT NOT NULL,      -- COALESCE(effort, '')，主键非空
  effort             TEXT,               -- 保留真实 NULL vs 'low'/'high' 等空值语义
  session_key        TEXT NOT NULL,
  session_title      TEXT,
  project_hint       TEXT,
  synthetic          INTEGER NOT NULL DEFAULT 0,
  measure_basis      TEXT NOT NULL,
  requests           INTEGER NOT NULL DEFAULT 0,
  measured_requests  INTEGER NOT NULL DEFAULT 0,
  input_tokens       INTEGER,            -- NULL 表示该桶无有效输入计量，与 0 区分
  cached_tokens      INTEGER,
  output_tokens      INTEGER,
  thinking_tokens    INTEGER,
  latest_at_ms       INTEGER NOT NULL,
  time_zone          TEXT NOT NULL,
  rules_version      INTEGER NOT NULL DEFAULT 1,
  PRIMARY KEY (platform, date, hour, model, effort_key, session_key, time_zone)
);
CREATE INDEX IF NOT EXISTS idx_daily_buckets_date_platform ON daily_rollup_buckets(date, platform);
CREATE INDEX IF NOT EXISTS idx_daily_buckets_session ON daily_rollup_buckets(session_key, date);

-- 4. 活动层：按平台按日物化表（热图唯一查询表，28 天 <= 84 行；取消刚性 sealed=1，改用 dirty+revision）
CREATE TABLE IF NOT EXISTS daily_platform_rollup (
  platform           TEXT NOT NULL,
  date               TEXT NOT NULL,
  time_zone          TEXT NOT NULL,
  source_name        TEXT NOT NULL,
  input_basis        TEXT NOT NULL,
  coverage           TEXT NOT NULL,      -- 'complete' | 'partial' | 'source_days' | 'stale'
  requests           INTEGER,            -- NULL 表示缺失，不误填 0
  measured_requests  INTEGER,
  input_tokens       INTEGER,
  cached_tokens      INTEGER,
  output_tokens      INTEGER,
  thinking_tokens    INTEGER,
  dirty              INTEGER NOT NULL DEFAULT 0, -- 迟到回执/跨日修正/规则升级置 1，同时重算旧/新日及其父周/月
  rules_version      INTEGER NOT NULL DEFAULT 1,
  revision           TEXT NOT NULL,
  updated_at_ms      INTEGER NOT NULL,
  PRIMARY KEY (platform, date, time_zone)
);

-- 5. 重建作业与 Staging 隔离表（分批写此区，单事务原子切流到活动表，崩溃零污染）
CREATE TABLE IF NOT EXISTS rebuild_jobs (
  job_id             TEXT PRIMARY KEY,
  scope_key          TEXT NOT NULL,      -- 单源/单会话，或 '__GLOBAL__'（时区/规则重算）
  build_generation   INTEGER NOT NULL,
  time_zone          TEXT NOT NULL,
  rules_version      INTEGER NOT NULL,
  cursor_json        TEXT,
  affected_dates_json TEXT NOT NULL DEFAULT '[]', -- 记录旧日与新日，跨周/跨月修正双边重算
  status             TEXT NOT NULL,      -- 'building' | 'publishing' | 'published' | 'aborted'
  updated_at_ms      INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS staging_contributions (
  job_id             TEXT NOT NULL,
  contrib_key        TEXT NOT NULL,
  platform           TEXT NOT NULL,
  source_key         TEXT NOT NULL,
  scope_key          TEXT NOT NULL,
  generation         INTEGER NOT NULL,
  session_key        TEXT NOT NULL,
  session_title      TEXT,
  project_hint       TEXT,
  synthetic          INTEGER NOT NULL DEFAULT 0,
  occurred_at_ms     INTEGER NOT NULL,
  local_date         TEXT NOT NULL,
  local_hour         INTEGER NOT NULL,
  model              TEXT NOT NULL,
  effort             TEXT,
  measure_basis      TEXT NOT NULL,
  visible_in_branch  INTEGER NOT NULL DEFAULT 1,
  counted_request    INTEGER NOT NULL DEFAULT 1,
  measured_request   INTEGER NOT NULL DEFAULT 0,
  input_tokens       INTEGER,
  cached_tokens      INTEGER,
  output_tokens      INTEGER,
  thinking_tokens    INTEGER,
  duration_ms        INTEGER,
  ttft_ms            INTEGER,
  cost_usd           REAL,
  cost_basis         TEXT,
  time_zone          TEXT NOT NULL,
  rules_version      INTEGER NOT NULL DEFAULT 1,
  PRIMARY KEY (job_id, contrib_key)
);

CREATE TABLE IF NOT EXISTS staging_session_summary (
  job_id             TEXT NOT NULL,
  session_key        TEXT NOT NULL,
  payload_json       TEXT NOT NULL,
  PRIMARY KEY (job_id, session_key)
);

CREATE TABLE IF NOT EXISTS staging_daily_buckets (
  job_id             TEXT NOT NULL,
  platform           TEXT NOT NULL,
  date               TEXT NOT NULL,
  hour               INTEGER NOT NULL,
  model              TEXT NOT NULL,
  effort_key         TEXT NOT NULL,
  effort             TEXT,
  session_key        TEXT NOT NULL,
  session_title      TEXT,
  project_hint       TEXT,
  synthetic          INTEGER NOT NULL DEFAULT 0,
  measure_basis      TEXT NOT NULL,
  requests           INTEGER NOT NULL DEFAULT 0,
  measured_requests  INTEGER NOT NULL DEFAULT 0,
  input_tokens       INTEGER,
  cached_tokens      INTEGER,
  output_tokens      INTEGER,
  thinking_tokens    INTEGER,
  latest_at_ms       INTEGER NOT NULL,
  time_zone          TEXT NOT NULL,
  rules_version      INTEGER NOT NULL DEFAULT 1,
  PRIMARY KEY (job_id, platform, date, hour, model, effort_key, session_key, time_zone)
);

CREATE TABLE IF NOT EXISTS staging_daily_platform (
  job_id             TEXT NOT NULL,
  platform           TEXT NOT NULL,
  date               TEXT NOT NULL,
  time_zone          TEXT NOT NULL,
  source_name        TEXT NOT NULL,
  input_basis        TEXT NOT NULL,
  coverage           TEXT NOT NULL,
  requests           INTEGER,
  measured_requests  INTEGER,
  input_tokens       INTEGER,
  cached_tokens      INTEGER,
  output_tokens      INTEGER,
  thinking_tokens    INTEGER,
  dirty              INTEGER NOT NULL DEFAULT 0,
  rules_version      INTEGER NOT NULL DEFAULT 1,
  revision           TEXT NOT NULL,
  updated_at_ms      INTEGER NOT NULL,
  PRIMARY KEY (job_id, platform, date, time_zone)
);

-- 6. 来源水位与活动代际表
CREATE TABLE IF NOT EXISTS source_watermarks (
  source_key         TEXT PRIMARY KEY,
  platform           TEXT NOT NULL,
  file_identity      TEXT,
  active_generation  INTEGER NOT NULL DEFAULT 1,
  cursor_primary     INTEGER NOT NULL DEFAULT 0,
  cursor_secondary   INTEGER NOT NULL DEFAULT 0,
  cursor_meta_json   TEXT,
  last_verified_ms   INTEGER NOT NULL DEFAULT 0,
  updated_at_ms      INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_stage_session ON staging_contributions(job_id, session_key);
CREATE INDEX IF NOT EXISTS idx_stage_day ON staging_contributions(job_id, platform, local_date, time_zone);
CREATE INDEX IF NOT EXISTS idx_summary_scope ON session_summary(scope_key);
