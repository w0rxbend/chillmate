// The panel calls /v1 on its own origin. The dev server forwards it to the API,
// which sends no CORS headers. fs.allow lets it serve ../out/web/fastLinkJS.dest.
// index.html is the dashboard, tv.html the view-only TV screen.
// Only GET reaches the API. The API has no auth, so a page served to the LAN must not
// let other devices delete hubs or start scrapes; any other method gets a 404 here.
// changeOrigin sends the API the Host 127.0.0.1:<api port>. The API refuses any other Host,
// so without it a TV, a phone on the LAN, or the Android emulator at 10.0.2.2 gets a 403.
import { fileURLToPath } from "node:url"

const apiPort = process.env.CHILLMATE_API_PORT || "8080"
const page = (name) => fileURLToPath(new URL(name, import.meta.url))

export default {
  base: "./",
  server: {
    proxy: {
      "/v1": {
        target: `http://127.0.0.1:${apiPort}`,
        changeOrigin: true,
        bypass: (req) => (req.method === "GET" ? undefined : false),
      },
    },
    fs: { allow: [".", "../out/web/fastLinkJS.dest"] },
  },
  build: { rollupOptions: { input: { dash: page("index.html"), tv: page("tv.html") } } },
}
