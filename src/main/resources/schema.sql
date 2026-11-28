CREATE TABLE IF NOT EXISTS samples (
  id     BIGSERIAL PRIMARY KEY,
  ts     TIMESTAMPTZ NOT NULL DEFAULT now(),
  kind   TEXT NOT NULL,          -- gateway | tcp | dns | http
  target TEXT NOT NULL,
  ms     DOUBLE PRECISION,
  ok     BOOLEAN NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_samples_ts ON samples (ts DESC);
CREATE INDEX IF NOT EXISTS idx_samples_kind_ts ON samples (kind, ts DESC);

CREATE TABLE IF NOT EXISTS events (
  id         BIGSERIAL PRIMARY KEY,
  started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  ended_at   TIMESTAMPTZ,
  layer      TEXT NOT NULL,
  peak_p95   DOUBLE PRECISION,
  peak_loss  DOUBLE PRECISION NOT NULL DEFAULT 0,
  snapshot   TEXT
);
CREATE INDEX IF NOT EXISTS idx_events_started_at ON events (started_at DESC);

CREATE TABLE IF NOT EXISTS throughput_runs (
  id         BIGSERIAL PRIMARY KEY,
  ts         TIMESTAMPTZ NOT NULL DEFAULT now(),
  down_mbps  DOUBLE PRECISION,
  idle_ms    DOUBLE PRECISION,
  loaded_ms  DOUBLE PRECISION,
  bloat_ms   DOUBLE PRECISION,
  grade      TEXT,
  ok         BOOLEAN NOT NULL,
  error      TEXT
);
CREATE INDEX IF NOT EXISTS idx_throughput_runs_ts ON throughput_runs (ts DESC);

CREATE TABLE IF NOT EXISTS interface_samples (
  id        BIGSERIAL PRIMARY KEY,
  ts        TIMESTAMPTZ NOT NULL DEFAULT now(),
  iface     TEXT NOT NULL,
  rx_mbps   DOUBLE PRECISION NOT NULL,
  tx_mbps   DOUBLE PRECISION NOT NULL,
  saturated BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX IF NOT EXISTS idx_interface_samples_ts ON interface_samples (ts DESC);
