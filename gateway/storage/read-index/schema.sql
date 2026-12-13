CREATE TABLE IF NOT EXISTS session_watermarks (
  session_key TEXT PRIMARY KEY,
  platform TEXT NOT NULL,
  source_path TEXT NOT NULL,
  file_identity TEXT NOT NULL,
  file_size INTEGER NOT NULL CHECK (file_size >= 0),
  next_offset INTEGER NOT NULL CHECK (next_offset BETWEEN 0 AND file_size),
  tail_anchor BLOB NOT NULL CHECK (length(tail_anchor) = min(next_offset, 64)),
  source_stamp TEXT,
  wal_generation TEXT,
  parser_version INTEGER NOT NULL,
  state TEXT NOT NULL CHECK (state IN ('ready', 'rebuilding', 'stale')),
  updated_at_ms INTEGER NOT NULL
) STRICT;

CREATE TABLE IF NOT EXISTS message_index (
  session_key TEXT NOT NULL,
  seq INTEGER NOT NULL,
  msg_id TEXT NOT NULL,
  turn_id TEXT,
  role TEXT,
  kind TEXT NOT NULL CHECK (kind IN ('message', 'tool_label', 'system_notice')),
  created_at_ms INTEGER,
  title_label TEXT,
  preview_text TEXT,
  byte_offset INTEGER CHECK (byte_offset >= 0),
  byte_len INTEGER CHECK (byte_len > 0),
  turn_start_offset INTEGER CHECK (turn_start_offset >= 0),
  turn_end_offset INTEGER CHECK (turn_end_offset > turn_start_offset),
  turn_partial INTEGER NOT NULL CHECK (turn_partial IN (0, 1)),
  step_index INTEGER,
  visible INTEGER NOT NULL CHECK (visible IN (0, 1)),
  PRIMARY KEY (session_key, seq)
) STRICT;

CREATE INDEX IF NOT EXISTS message_index_by_id ON message_index (session_key, msg_id, seq DESC);
CREATE INDEX IF NOT EXISTS message_index_by_turn ON message_index (session_key, turn_id);

CREATE VIRTUAL TABLE IF NOT EXISTS message_fts USING fts5(
  session_key UNINDEXED, msg_id UNINDEXED, body, tokenize='trigram'
);
