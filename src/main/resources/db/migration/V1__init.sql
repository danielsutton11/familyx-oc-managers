CREATE TABLE faction (
  faction_id      BIGINT PRIMARY KEY,
  name            TEXT NOT NULL,
  active          BOOLEAN NOT NULL DEFAULT TRUE,
  config_version  INTEGER NOT NULL DEFAULT 0,
  updated_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
  created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE faction_editor (
  faction_id   BIGINT NOT NULL REFERENCES faction ON DELETE CASCADE,
  player_id    BIGINT NOT NULL,
  player_name  TEXT,
  added_by     BIGINT,
  added_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (faction_id, player_id)
);

CREATE TABLE oc_catalogue (
  crime_key     TEXT PRIMARY KEY,
  name          TEXT NOT NULL,
  difficulty    SMALLINT NOT NULL,
  prerequisite  TEXT,
  slots         JSONB NOT NULL,
  present       BOOLEAN NOT NULL DEFAULT TRUE,
  fetched_at    TIMESTAMPTZ NOT NULL
);

CREATE TABLE oc_crime_config (
  faction_id  BIGINT NOT NULL REFERENCES faction ON DELETE CASCADE,
  crime_key   TEXT NOT NULL,
  blocked     BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (faction_id, crime_key)
);

CREATE TABLE oc_role_config (
  faction_id  BIGINT NOT NULL REFERENCES faction ON DELETE CASCADE,
  crime_key   TEXT NOT NULL,
  slot_id     TEXT NOT NULL,
  min_cpr     SMALLINT CHECK (min_cpr BETWEEN 0 AND 100),
  paid        BOOLEAN NOT NULL DEFAULT TRUE,
  PRIMARY KEY (faction_id, crime_key, slot_id)
);

CREATE TABLE oc_priority_rule (
  faction_id  BIGINT NOT NULL REFERENCES faction ON DELETE CASCADE,
  position    SMALLINT NOT NULL,
  rule_type   TEXT NOT NULL,
  params      JSONB NOT NULL DEFAULT '{}',
  PRIMARY KEY (faction_id, position)
);

CREATE TABLE service_secret (
  name        TEXT PRIMARY KEY,
  ciphertext  BYTEA NOT NULL,
  iv          BYTEA NOT NULL,
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE audit_log (
  id          BIGSERIAL PRIMARY KEY,
  faction_id  BIGINT NOT NULL,
  actor_id    BIGINT,
  actor_name  TEXT,
  action      TEXT NOT NULL,
  detail      JSONB NOT NULL,
  at          TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX audit_log_faction_idx ON audit_log (faction_id, id DESC);
