# dist

Published STEP and STL files for the case, plus `manifest.json`.

These files are tracked. `uv run --frozen chillmate-case export` runs `validate` first. `validate` fails the high PCB and antenna corner, and a failed export writes nothing. A fresh export does not refresh this directory while that check fails.

The case is a design proposal. It is not printed. Hardware dimensions are not measured. Reference solids are not written as STL.

| File | Content |
| --- | --- |
| `step/chillmate-hub.step` | Assembly: two printed parts and three reference solids |
| `step/shell.step`, `step/base.step` | One printed part each, device frame |
| `stl/shell.stl`, `stl/base.stl` | One printed part each, print orientation |
| `manifest.json` | Units, hashes, print orientation, parameters |

The model note is [`../README.md`](../README.md).
