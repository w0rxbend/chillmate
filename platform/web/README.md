# web

Scala.js page titled Readings. It lists hubs, the sensors on one hub, the latest gauges, and one metric over a time window.

The API does not serve this HTML. A browser page on another origin cannot call the API: `PlatformServer` sets no CORS header. Serve the page from the same loopback origin, or open it only where that limit is acceptable.

From [`platform/`](../README.md):

```bash
./mill -j 1 web.fastLinkJS
```

`platform/web/main.js` imports the fastLink output and `style.css`. `vite.config.js` sets `base` to `./`. The dev note in [`../docs/design/frontend.md`](../docs/design/frontend.md) uses `npx vite` from this folder. That note names no npm version and no port.

```bash
./mill -j 1 web.test
```
