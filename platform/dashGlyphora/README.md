# dashGlyphora

Terminal dashboard built with glyphora (`com.worxbend::tui-dsl`). It draws the same screen as [`../dashUni`](../dashUni/README.md), through [`../dash`](../dash/README.md).

The published jar on Maven Central is `0.20.0`. The project site names `0.21.1`. That pom is not on Maven Central, so the build stays on `0.20.0`.

From [`platform/`](../README.md):

```bash
./mill -j 1 dashGlyphora.run -- http://127.0.0.1:8080
```

An empty argument list uses `http://127.0.0.1:8080`. `q` quits. `r` reloads off the render thread. The client calls `GET /v1` only.

```bash
./mill -j 1 dashGlyphora.test
```
