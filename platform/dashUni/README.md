# dashUni

Terminal dashboard built with Uni CLI. It draws the screen from [`../dash`](../dash/README.md).

From [`platform/`](../README.md):

```bash
./mill -j 1 dashUni.run -- http://127.0.0.1:8080
```

An empty argument list uses `http://127.0.0.1:8080`. `q` quits. `r` reloads. The client calls `GET /v1` only.

On a TTY the title is cyan when the terminal has color. Data columns stay plain. A pipe prints one frame and exits.

```bash
./mill -j 1 dashUni.test
```
