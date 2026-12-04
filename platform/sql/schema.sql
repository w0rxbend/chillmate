CREATE EXTENSION IF NOT EXISTS timescaledb;

CREATE TABLE hub (
  hub_id      TEXT        PRIMARY KEY,
  metrics_url TEXT        NOT NULL,
  create_time TIMESTAMPTZ NOT NULL,
  update_time TIMESTAMPTZ NOT NULL
);

CREATE TABLE sensor (
  hub_id       TEXT NOT NULL REFERENCES hub (hub_id) ON DELETE CASCADE,
  sensor_id    TEXT NOT NULL,
  display_name TEXT NOT NULL,
  mac          TEXT NOT NULL,
  PRIMARY KEY (hub_id, sensor_id)
);

CREATE TABLE scrape (
  started_at   TIMESTAMPTZ NOT NULL,
  hub_id       TEXT        NOT NULL REFERENCES hub (hub_id) ON DELETE CASCADE,
  scrape_id    TEXT        NOT NULL,
  state        TEXT        NOT NULL,
  finished_at  TIMESTAMPTZ NOT NULL,
  metrics_url  TEXT        NOT NULL,
  http_status  INTEGER     NULL,
  sensor_count INTEGER     NOT NULL,
  sample_count INTEGER     NOT NULL,
  error_code   TEXT        NULL,
  error_detail TEXT        NULL,
  PRIMARY KEY (hub_id, scrape_id, started_at),
  CONSTRAINT scrape_error_detail_absent_on_success
    CHECK (state <> 'SUCCEEDED' OR error_detail IS NULL)
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'hub_id',
  tsdb.orderby = 'started_at DESC'
);

CREATE INDEX ON scrape (hub_id, started_at DESC, scrape_id);

CREATE TABLE sample (
  observed_at TIMESTAMPTZ      NOT NULL,
  hub_id      TEXT             NOT NULL,
  sensor_id   TEXT             NOT NULL,
  sample_id   TEXT             NOT NULL,
  metric      TEXT             NOT NULL,
  value       DOUBLE PRECISION NOT NULL,
  scrape_id   TEXT             NOT NULL,
  PRIMARY KEY (hub_id, sensor_id, sample_id, observed_at),
  FOREIGN KEY (hub_id, sensor_id) REFERENCES sensor (hub_id, sensor_id) ON DELETE CASCADE
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'hub_id',
  tsdb.orderby = 'observed_at DESC'
);

CREATE INDEX ON sample (hub_id, sensor_id, observed_at, metric, sample_id);

CREATE TABLE idempotency_key (
  key_value     TEXT        PRIMARY KEY,
  method        TEXT        NOT NULL,
  path          TEXT        NOT NULL,
  raw_query     TEXT        NOT NULL,
  body_sha256   BYTEA       NOT NULL,
  http_status   INTEGER     NULL,
  content_type  TEXT        NULL,
  response_body BYTEA       NULL,
  received_at   TIMESTAMPTZ NOT NULL
);

CREATE TABLE page_cursor (
  token       TEXT        PRIMARY KEY,
  list_name   TEXT        NOT NULL,
  fingerprint TEXT        NOT NULL,
  sort_key    TEXT        NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL
);
