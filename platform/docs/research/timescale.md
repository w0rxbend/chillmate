# TimescaleDB for gauge samples

TimescaleDB is a PostgreSQL extension. A hypertable is a PostgreSQL table partitioned into time chunks. Insert and select use ordinary SQL. `time_bucket` is the extension function that groups rows into time intervals.

Checked 2026-12-02. SQL below was not executed against a database.

## Docker image

`https://docs.timescale.com/self-hosted/latest/install/installation-docker/` redirects to `https://www.tigerdata.com/docs/self-hosted/latest/install/installation-docker`. That page does not print a version-pinned tag. It prints two floating tags:

| Image | Tag on the install page | What the page says |
| --- | --- | --- |
| `timescale/timescaledb-ha` | `pg18` | HA image. Ubuntu. Includes Toolkit, PostGIS, and Patroni. Pull: `docker pull timescale/timescaledb-ha:pg18` |
| `timescale/timescaledb` | `latest-pg18` | Light Alpine image. No Toolkit, PostGIS, or Patroni. |

The same `timescale/timescaledb-ha:pg18` command is in the repository README: `https://github.com/timescale/timescaledb`.

The install page points at `https://hub.docker.com/r/timescale/timescaledb/tags` for other tags. The Hub tag API, read the same day, had these version tags. Digests are the index digests returned for the tag.

| Tag | Index digest | Seen |
| --- | --- | --- |
| `timescale/timescaledb-ha:pg18.7-ts2.32.2-oss` | `sha256:b9f4564beb6e231a8ba6cbf5e28c28cd97ccb6c8f38b18bc7467b961ace1261c` | Hub `timescale/timescaledb-ha` tags, `last_updated` `2026-12-02T14:45:23Z` |
| `timescale/timescaledb:2.32.2-pg18` | `sha256:6b38681d5832254df944b5af2afaaacbe624fe51d6a3027d0a6413da4240eedf` | Hub `timescale/timescaledb` tags, `last_updated` `2026-12-01T17:57:34Z` |

`timescale/timescaledb-ha:pg18-ts2.32-oss` returned the same digest as `pg18.7-ts2.32.2-oss`. That shorter tag does not pin the PostgreSQL patch. `timescale/timescaledb:latest-pg18` returned the same digest as `2.32.2-pg18`.

Use `timescale/timescaledb-ha:pg18.7-ts2.32.2-oss`. It is the HA image the install page recommends, and the tag pins PostgreSQL 18.7 and TimescaleDB 2.32.2. The light pin, if Toolkit is not required, is `timescale/timescaledb:2.32.2-pg18`.

GitHub release `2.32.2` matches that TimescaleDB version: `https://github.com/timescale/timescaledb/releases/tag/2.32.2`, published `2026-12-01T17:49:19Z`.

Both images pre-create the `timescaledb` extension in the default `postgres` database and add it to new databases. A stock PostgreSQL install still needs `shared_preload_libraries = 'timescaledb'` and:

```sql
CREATE EXTENSION IF NOT EXISTS timescaledb;
```

That statement is on the same install page, in the non-Docker sections.

## Create a hypertable

Current docs say to create a new hypertable with `CREATE TABLE ... WITH (tsdb.hypertable)`, not `create_hypertable()`. Source: `https://www.tigerdata.com/docs/reference/timescaledb/hypertables/create_hypertable` and `https://www.tigerdata.com/docs/api/latest/hypertable/create_hypertable`.

The time column must be `NOT NULL`. The first `timestamptz` column is the partition column on TimescaleDB 2.23.0 and later. The statement also installs a columnstore policy. Default chunk interval on a hypertable is 7 days (`https://www.tigerdata.com/docs/use-timescale/latest/hypertables/`).

Official `conditions` example from those pages:

```sql
CREATE TABLE conditions (
  time        TIMESTAMPTZ       NOT NULL,
  location    TEXT              NOT NULL,
  device      TEXT              NOT NULL,
  temperature DOUBLE PRECISION  NULL,
  humidity    DOUBLE PRECISION  NULL
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'device',
  tsdb.orderby = 'time DESC'
);
```

`tsdb.segmentby` is the column used most often as a filter. `tsdb.orderby` is the columnstore order.

To convert an existing empty table, the same reference page shows:

```sql
CREATE TABLE conditions (
   time        TIMESTAMPTZ         NOT NULL,
   location    text                NOT NULL,
   temperature DOUBLE PRECISION    NULL
);

SELECT create_hypertable('conditions', by_range('time'));
```

A one-day chunk interval, from that page:

```sql
SELECT create_hypertable('conditions', by_range('time', INTERVAL '1 day'));
```

`by_range` is the v2.13 interface. The old call `SELECT create_hypertable('conditions', 'time')` is deprecated: `https://www.tigerdata.com/docs/reference/timescaledb/hypertables/create_hypertable_old`.

## Gauge sample

A gauge sample is one stored reading. It is not a TimescaleDB type. The hub exposition in `platform/docs/research/firmware-metrics.md` has no timestamp. The writer supplies `time`. Labels on that exposition are `name` and `mac`. A scrape repeats the last value, so two rows can carry the same number.

Same `CREATE TABLE` shape as `conditions`. `gauge_id` stands in for one gauge (metric plus sensor). `segmentby` is that id.

```sql
CREATE TABLE gauge_sample (
  time     TIMESTAMPTZ      NOT NULL,
  gauge_id TEXT             NOT NULL,
  value    DOUBLE PRECISION NULL
) WITH (
  tsdb.hypertable,
  tsdb.segmentby = 'gauge_id',
  tsdb.orderby = 'time DESC'
);
```

TimescaleDB does not add a placeholder syntax. Parameters are PostgreSQL `PREPARE`: `$1`, `$2`, and so on. Opened `https://www.postgresql.org/docs/current/sql-prepare.html` (PostgreSQL 19). The synopsis there is `PREPARE name [ ( data_type [, ...] ) ] AS statement`. The same page lists PostgreSQL 18, which is the major version in the image tags above. The body of `https://www.postgresql.org/docs/18/sql-prepare.html` was not opened.

Insert shape is `INSERT INTO ... VALUES`, from `https://www.tigerdata.com/docs/build/data-management/write-data/insert`:

```sql
INSERT INTO conditions(time, location, temperature, humidity)
  VALUES (NOW(), 'office', 70.0, 50.0);
```

Prepared insert for `gauge_sample`:

```sql
PREPARE insert_gauge_sample (timestamptz, text, double precision) AS
  INSERT INTO gauge_sample (time, gauge_id, value)
  VALUES ($1, $2, $3);
```

A hypertable accepts a normal `SELECT`. Filters are ordinary comparisons. Source: `https://www.tigerdata.com/docs/use-timescale/latest/query-data/select`. That page uses `WHERE time > NOW() - INTERVAL '12 hours'`. The range below is the same kind of comparison, bounded on both sides. The end is exclusive so adjacent ranges do not share a row.

```sql
PREPARE gauge_sample_range (text, timestamptz, timestamptz) AS
  SELECT time, gauge_id, value
  FROM gauge_sample
  WHERE gauge_id = $1
    AND time >= $2
    AND time < $3
  ORDER BY time;
```

`EXECUTE gauge_sample_range('mijia_temperature_celsius{name=living-room}', '2026-12-01 00:00:00+00', '2026-12-02 00:00:00+00');`

An index on the filter column and time follows the docs pattern `CREATE INDEX ON conditions (location, time DESC)` at `https://www.tigerdata.com/docs/build/performance-optimization/indexing`. The hypertable already gets a default time index.

```sql
CREATE INDEX ON gauge_sample (gauge_id, time DESC);
```

## time_bucket

`time_bucket` returns the start of the bucket that contains the timestamp. For intervals shorter than a month, the default origin is midnight on 3 January 2000 UTC. Source: `https://www.tigerdata.com/docs/api/latest/hyperfunctions/time_bucket`.

Official five-minute average from that page:

```sql
SELECT time_bucket('5 minutes', time) AS five_min, avg(cpu)
FROM metrics
GROUP BY five_min
ORDER BY five_min DESC LIMIT 10;
```

The select page uses the same function inside a time filter: `time_bucket('15 minutes', time)` with `WHERE time > NOW() - INTERVAL '3 hours'`.

Prepared bucket query for one gauge. `$1` is the bucket width (`interval`). This pairing was not run.

```sql
PREPARE gauge_sample_buckets (interval, text, timestamptz, timestamptz) AS
  SELECT time_bucket($1, time) AS bucket,
         avg(value) AS avg_value
  FROM gauge_sample
  WHERE gauge_id = $2
    AND time >= $3
    AND time < $4
  GROUP BY bucket
  ORDER BY bucket;
```

## Not checked

The image was not pulled. None of the SQL was executed. `pg18.7-ts2.32.2` without the `-oss` suffix was not in the first Hub page, so it is not recorded. The PostgreSQL 18 `PREPARE` page body was not opened.
