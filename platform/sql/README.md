# sql

Timescale schema for the API. The tables are `hub`, `sensor`, `scrape`, `sample`, `idempotency_key`, and `page_cursor`. `scrape` and `sample` are hypertables.

[`schema.sql`](schema.sql) starts with `CREATE EXTENSION IF NOT EXISTS timescaledb`. Apply the file yourself. `com.worxbend.chillmate.platform.Main` does not run DDL. [`../compose.yaml`](../compose.yaml) does not mount this file.

Missing tables fail the call. They do not create themselves.
