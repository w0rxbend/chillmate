# platform/docs

Design notes for the API and the Readings page. These files are not the public site.

The public site and the user guides are [`../../docs/`](../../docs/). Each Mill module has its own README under [`../`](../README.md).

| File | Role |
| --- | --- |
| [`design/openapi.yaml`](design/openapi.yaml) | Wire contract. The server follows this file. |
| [`design/api.md`](design/api.md) | The same contract in sentences. The YAML wins a disagreement. |
| [`design/api-review.md`](design/api-review.md) | Review notes that `PLAN.md` already applied. |
| [`PLAN.md`](PLAN.md) | Implementation plan. It says not to start `HubScrapeLoop`. The source still matches that. |
| [`design/backend.md`](design/backend.md) | Earlier design. `PLAN.md` overrides it where they disagree. |
| [`design/frontend.md`](design/frontend.md) | Readings page notes. |
| [`research/`](research/) | Source notes for Uni, Timescale, AIP-136, and the firmware metrics. |
