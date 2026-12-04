# refs

`measurements.yaml` is where a caliper reading replaces a nominal size. Every `value:` in the file is empty. The model keeps the defaults in `src/chillmate_case/parameters.py` until a reading is entered.

From `cad/`:

```bash
uv run --frozen chillmate-case unmeasured
```

That command lists dimensions that still have no reading. The eleven requested measurements are numbered in the file. Units are millimetres.

In this file, names such as `board.pcb_length` mean the ESP32 PCB. They are not the Mill module `platform/board`.
