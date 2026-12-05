# web

Two Scala.js pages over the same data: every sensor on every hub.

- `index.html` is the dashboard. One card per room shows temperature, a humidity ring, battery, how recently the hub heard the sensor, and the last 24 hours of temperature. A card opens a sheet with rings for temperature, humidity, battery, and signal, and a chart of one gauge over 1 hour, 24 hours, or 7 days. The open sheet lives in the location hash, so a link reopens it.
- `tv.html` is the view-only TV screen. It shows the clock, the home summary, and the same room cards in a fixed 16:9 frame. Nothing on it takes input. The frame drifts a few pixels over half an hour, so static parts do not burn into the panel.

Both pages refresh the rooms every minute and the 24-hour trends every five minutes. A card turns amber after 5 minutes without a reading and red after 30. Room colours follow the sorted sensor names; a seventh sensor and later get a neutral grey.

The API does not serve this HTML. A browser page on another origin cannot call the API: `PlatformServer` sets no CORS header. The Vite dev server serves both pages and forwards `/v1` to the API. It forwards only GET. Any other method gets a 404, so a device that can open the pages cannot delete a hub or start a scrape.

From [`platform/`](../README.md):

```bash
./mill -j 1 web.fastLinkJS
./mill -j 1 web.test
```

`docker compose up -d` in `platform/` serves the pages. See [`../compose.yaml`](../compose.yaml).

## Show it on a TV

1. In `platform/.env`, set `CHILLMATE_PANEL_HOST=0.0.0.0`, then run `docker compose up -d panel`.
2. Allow the TV through the firewall, for example `sudo ufw allow from <tv ip> to any port <panel port> proto tcp`.
3. On the TV browser, open `http://<this machine's IP>:<panel port>/tv.html`.
