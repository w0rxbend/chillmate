# chillmate case

Parametric CAD model of the case for the hub: one ESP32-S3 board and its
2.4 GHz wire antenna, powered by one USB-C cable. The board is described in the
[repo overview](../README.md#hardware). In this folder, board means that PCB.

The model is Python code built on build123d. It holds two printed parts
(shell, base), three reference solids of the hardware (board, antenna,
USB-C plug), eleven checks and the exports.

**State: design proposal. Nothing is printed and no hardware dimension is
measured.** All checks pass on nominal values from datasheets, a photo and
guesses. A pass is about geometry only.

## Next action

1. Install once: `uv sync --frozen`
2. Make the review pictures: `uv run --frozen chillmate-case preview`
3. Open `artifacts/previews/preview_front.png`, then `preview_back.png` and `preview_open.png`.
4. Measure the hardware (see "The eleven measurements"). The antenna cable comes
   first: it decides the side of the case.

## Size

One flat square puck, 80.5 mm on a side and 19.16 mm tall. Corner radius
16.91 mm. It is meant for a Bambu Lab A1 mini (180 × 180 × 180 mm). The side
is the smallest multiple of 0.5 mm that holds the hardware, and on the nominal
values it is driven by the antenna cable loop.

| Zone, bottom to top | Height (mm) | Driven by |
| --- | --- | --- |
| Base plate | 2.8 | `base.thickness` |
| Gap under the board | 0.4 | `manufacturing.board_gap` |
| Tallest component | 3.26 | the taller of the USB socket, module, antenna plug and `board.component_height` |
| PCB | 1.6 | `board.pcb_thickness` |
| Header pins | 8.5 | `board.pin_length_below_pcb` |
| Gap above the pins | 0.4 | `manufacturing.board_gap` |
| Roof | 2.2 | `case.roof` |

Across the depth, front to back: front wall 3.0, antenna lane 4.05, cable turn
and cradle 12.91, PCB 57.15, socket gap 0.4, back wall 3.0. `validate` prints
this split as `size_mm`.

Over the tolerance ends the side stays between 79.0 and 85.5 mm and the height
between 18.11 and 20.21 mm. That range is layout only. All six group
corners and all 64 single moves pass the gates.

## Commands

Run from this directory, one at a time: this PC resets under parallel load.
`--root PATH` names another project directory and goes before the command.
A command prints one JSON document. On an error it prints one line and exits
with status 1.

| Command after `uv run --frozen chillmate-case` | Result |
| --- | --- |
| `unmeasured` | Hardware dimensions without a reading, the eleven requests first |
| `parameters` | Full parameter tree with value, tolerance, evidence and source |
| `validate` | Runs all checks, writes `artifacts/reports/validation.json`. Exit status 1 if one fails |
| `export [--output DIR]` | Runs `validate` first. Then writes STEP, STL and `manifest.json` to `dist/` |
| `preview [--output DIR]` | Writes eight SVG drawings and three PNG pictures to `artifacts/previews/` |

`export` writes nothing when a check fails. The files in [`dist/`](dist/README.md)
and `artifacts/previews/` are tracked. Other files under `artifacts/` stay
ignored.

Changing a parameter regenerates everything: edit `refs/measurements.yaml` (a
hardware reading) or a default in `src/chillmate_case/parameters.py` (a design
value), then run the command again.

### Files

| File | Content |
| --- | --- |
| `dist/step/chillmate-hub.step` | Assembly: two printed parts and three reference solids, device frame |
| `dist/step/{shell,base}.step` | One printed part each, device frame |
| `dist/stl/{shell,base}.stl` | One printed part each, already in print orientation, bed face on Z = 0 |
| `dist/manifest.json` | Units, SHA-256 of each file, print orientation, all parameters and their hash, hash of the model code |
| `artifacts/previews/view_{front,back,side,top,isometric}.svg` | Line drawings of the assembled device, hidden lines removed, scale 1:1 in mm |
| `artifacts/previews/view_exploded.svg` | Shell lifted, base dropped, plug pulled out the back |
| `artifacts/previews/section_middle.svg` | Cut at X = 0. Grey: printed. Blue: hardware |
| `artifacts/previews/section_loop.svg` | Cut through the antenna axis |
| `artifacts/previews/preview_{front,back,open}.png` | Shaded pictures. `open` shows the hardware with the shell off |

Reference solids are never written as STL.

## Print

| Part | On the bed | Size (mm) | Notes |
| --- | --- | --- | --- |
| `shell` | Roof. The shell lies upside down, open side up | 80.5 × 80.5 × 19.16 | 0.2 mm layers. The roof edge is a chamfer so it does not overhang |
| `base` | Outer face. Countersunk M2 holes and keyhole pockets point up | inside the shell, 2.8 mm plate | 0.2 mm layers. The countersinks are 45 degrees |

Both parts fit a 180 mm bed with 5 mm of brim margin. The shell is turned
180 degrees about X. The base is not turned.

## Assembly

1. Lay the shell upside down, roof on the table.
2. Board: pins down into the shell, between the two rails, USB end against the back wall.
3. Antenna: sleeve into the two cradles along the front wall, cable loop beside the board, plug onto its socket.
4. Base: set the plate on the seat. Drive four M2×8 countersunk screws through the base into the lid. To open, remove the screws and lift at the port.
5. USB plug: in from the back through the port, after the device stands or hangs.
6. Wall: two keyholes in the base, 32.1 mm apart. The cable hangs down from the back notch.

The one port serves the COM socket. The board is shifted so that socket's axis
is at X = 0.

## What the shape is for

| Wanted | What the model does | Where it is checked |
| --- | --- | --- |
| Fits the A1 mini | Side and height stay under 180 mm, with 5 mm of brim | Gate 10 |
| One low rounded box | Square plan, corner radius 0.21 of the side, flat roof | Layout, previews |
| One seam, hidden under the device | The base closes the bottom. The shell has no split on the sides or the roof | Gate 5 |
| One USB-C port | A notch in the back wall and the base, centred on the COM socket | Gate 7 |
| Antenna inside, lying flat | Sleeve in two cradles along the front wall, cable loop beside the board | Layout, gate 2 |
| Wall mount | Two keyholes in the base, 15 mm clear of the antenna | Gate 6 |
| Screwed lid | Four M2×8 countersunk screws through the base into bosses in the lid | Layout, gate 6, gate 11 |
| No opening except the port | Top, front and both sides are closed | Gate 5 |

## The checks

`validate` runs gates 1 to 8, then 10 and 11, on the nominal model. Gate 9
rebuilds at the tolerance ends. Every check measures the placed solids.

| No. | Check | How | Blind spot |
| --- | --- | --- | --- |
| 1 | Each printed part is one valid closed solid | Solid count, validity, manifold, volume | |
| 2 | No intersections, stated clearances hold | Boolean overlap and exact distance. Shell and base rest on Z and must still move 0.24 mm in X and Y | |
| 3 | Board, antenna and base go in from the open side | Seen along Z, nothing fitted earlier lies over the item. The screws go in after the base is seated | Straight path only, 0.1 mm grid |
| 4 | Minimum wall 1.6 mm | Rays through the material from points 2 mm apart | A thin spot smaller than the spacing |
| 5 | The port is the only opening | Floor under the device and a stopper in the port. The air around the board must not reach outside | The lowest 1 mm and the port stopper are what close the seam |
| 6 | Two keyholes and four M2 holes, each able to take its screw. Keyholes clear the antenna | Openings in the outer face of the base, then a screw in each | |
| 7 | The port takes one straight plug that clears the table | Plug body keeps `port_margin`, reaches the socket within the mouth gap, stays on X = 0, and a fingernail gets under the base | One socket, the COM socket |
| 8 | Prints without support | Flat bed face, overhang at most 45 degrees, every level face a bridge held at both ends | Bridges probed 1.5 mm apart |
| 9 | Passes at the tolerance limits | Each hardware group at its low and high end, gates 1 to 8, 10 and 11 again. Then each dimension that has a tolerance, alone, at each end: the model must build and the hardware must keep its gaps | Single moves do not rerun gates 3 to 6, 8, 10 and 11. Mixed corners are not covered |
| 10 | Each part fits the printer with a brim | Print-oriented size against 180 mm, minus 5 mm of brim on X and Y | |
| 11 | What is fitted is held | Base, board and antenna are pushed 0.8 mm each way. A shell or base feature, or an M2 screw that bites the shell, must be in the way | Any overlap counts. Strength is not assessed |

Each check has a test that breaks the geometry on purpose and expects the
failure (`tests/test_assembly.py`).

## The eleven measurements

List what is open with `uv run --frozen chillmate-case unmeasured`. Write each
reading into [refs/measurements.yaml](refs/measurements.yaml) after `value:`
and say how you measured after `source:`. A reading replaces the nominal value
and changes its evidence to `measured`. Its band becomes ± 0.1 mm unless you
state another one after `tolerance:`. The same name twice in the file is an
error.

| No. | What to measure | Parameter | Now (mm) | Evidence |
| --- | --- | --- | --- | --- |
| 1 | PCB length, bare PCB without the module end that sticks out | `board.pcb_length` | 57.15 ± 0.2 | manufacturer |
| 1 | PCB width | `board.pcb_width` | 27.94 ± 0.2 | manufacturer |
| 2 | PCB thickness, on a bare edge | `board.pcb_thickness` | 1.6 ± 0.4 | guess |
| 3 | Tallest part above the component face of the PCB | `board.component_height` | 3.26 ± 0.15 | manufacturer |
| 4 | Pin length below the PCB, plastic strip included | `board.pin_length_below_pcb` | 8.5 ± 0.5 | typical |
| 5 | USB-C: outside span across both sockets | `board.usb_span` | 20.88 ± 0.3 | manufacturer |
| 5 | USB-C: socket height above the PCB | `board.usb_socket_height` | 3.26 ± 0.15 | manufacturer |
| 5 | USB-C: overhang of the socket mouth past the PCB edge (negative if it sits back) | `board.usb_overhang` | 0.0 ± 0.4 | guess |
| 6 | Antenna sleeve length | `antenna.sleeve_length` | 30 ± 5 | estimated_from_photo |
| 6 | Antenna sleeve diameter | `antenna.sleeve_diameter` | 4.0 ± 0.6 | typical |
| 7 | Bare tip length, from the end of the sleeve | `antenna.tip_length` | 25 ± 3 | estimated_from_photo |
| 8 | Antenna cable length, plug centre to sleeve | `antenna.cable_length` | 80 ± 10 | estimated_from_photo |
| 8 | Antenna cable diameter | `antenna.cable_diameter` | 1.13 ± 0.25 | typical |
| 9 | Antenna plug height above the PCB, plug seated | `board.antenna_plug_height` | 3.2 ± 0.2 | typical |
| 10 | Antenna plug centre to the PCB edge opposite the USB end (negative if the plug sits beyond that edge) | `board.antenna_plug_from_end` | 2.46 ± 5 | guess |
| 10 | Antenna plug centre to the left long edge (component face up, USB sockets toward you) | `board.antenna_plug_from_left_edge` | 7.97 ± 2.5 | guess |
| 11 | USB-C cable plug body length | `usb_plug.body_length` | 25 ± 10 | guess |
| 11 | USB-C cable plug body width | `usb_plug.body_width` | 12.35 | standard |
| 11 | USB-C cable plug body thickness | `usb_plug.body_thickness` | 6.5 | standard |

Seventeen more hardware dimensions are in the model and also unmeasured.
`antenna.cable_length`, `antenna.cable_bend_radius` and `antenna.cable_diameter`
move the side. `board.pin_length_below_pcb` moves the height.

Measurement 10 matters for another reason: no public drawing shows an antenna
socket on this module. Both values are placeholders.

## What this shape decided

1. The case is a puck, not a tower. The A1 mini has 180 mm of height, and the
   earlier tower was about 214 mm. The tower is archived outside git at
   `artifacts/v0-tower.tar.gz` on the machine that built it.
2. One port, on the COM socket. Say so if the USB socket needs a notch too.
3. The antenna lies flat along the front wall. An upright antenna does not fit
   this height.
4. The board sits component face down. The header pins point at the roof. The
   LEDs face the base. Gate 5 checks openings only. It does not check whether
   the plastic blocks the LED.
5. The roof prints on the bed, so its edge is a chamfer, not a fillet.
6. A socket that sits further back than the plug's 0.31 mm mouth gap cannot
   take the plug fully. The model then lets the plug body stop at the PCB edge.
7. `board.component_height` does not have to be the tallest value. The layout
   uses the tallest of the component, the USB socket, the module and the
   antenna plug.
8. The PNG pictures are written with zlib from the standard library. Pillow is
   not a dependency.

## Still assumed, not verified

1. Hardware: 36 of 36 dimensions are unmeasured. Public material says a genuine
   ESP32-S3-WROOM-1 has no antenna socket at all. Check the module first.
2. Radio: the antenna lies next to the board. Range is not modelled.
3. Print: nothing is printed. Clearances are untested.
4. Lid screws: ISO 10642 M2×8 countersunk. Head sizes are the standard's
   maximums, not a measured screw. The pilot is 1.6 mm and the screw forms the
   thread. Strength in PLA or PETG is untested.
5. The metal tongue of the USB plug is not modelled. Keyhole screw sizes are
   what the case accepts, not a measured screw.

## Model and evidence

Units are millimetres. Device frame: origin in the middle of the footprint,
+X right as seen from the front, +Y front to back, +Z up. Z = 0 is the plane
the device stands on. The back wall carries the port.

| File in `src/chillmate_case/` | Holds |
| --- | --- |
| `parameters.py`, `measurements.py` | Parameters, evidence, caliper readings |
| `layout.py` | Every derived position, and the rules that say when the hardware no longer fits |
| `shell.py`, `base.py`, `references.py` | The two printed parts and the three reference solids |
| `assembly.py`, `printing.py` | Placement, exploded arrangement, print orientation |
| `validation.py`, `mesh.py` | The checks and the mesh measurements they use |
| `export.py`, `drawing.py`, `shading.py`, `cli.py` | STEP, STL, manifest, drawings, pictures, commands |

Parameters are frozen dataclasses in six groups. `board`, `antenna` and
`usb_plug` are hardware. `manufacturing` holds the print rules. `case` and
`base` hold design values: chosen, not measured, so they carry no evidence
tag. A few small design values are constants in the code, for example the M2
head. The manifest covers them with `source_sha256`, a hash of the model code.

A hardware dimension carries a value, a ± tolerance, a source, a measuring
instruction and one evidence tag:

| Tag | Meaning |
| --- | --- |
| `measured` | Read from the real part and entered in `refs/measurements.yaml` |
| `manufacturer` | Drawing or datasheet of this part, or derived from one |
| `standard` | Limit from the USB Type-C specification |
| `typical` | Usual value for this kind of part; the real part is not identified |
| `estimated_from_photo` | Read off the owner's photo on a 10 mm grid mat |
| `guess` | No source. The tolerance is a working band, not a bound |

A gap in `manufacturing` is the distance between two facing surfaces, per side.

The reference solids are envelopes and are never printed. The board lies
component face down, so its own X axis points to -X in the device: the native
"USB" socket is then toward -X and the UART "COM" socket toward +X of the
device. The drawn cable is in the COM socket. Each docstring in
`references.py` lists what the solid leaves out.

The antenna plug is assumed to sit on bare module PCB, outside the shield can.
Across the module, from the back of the plug to the PCB edge, the board envelope
is only the module PCB, so the cable leaves the plug over it. Before this, the
plug 7.46 mm in from the PCB edge (the high end of
`board.antenna_plug_from_end`) put the cable inside the can and failed gate 9.

## Development checks

Run one at a time.

```bash
uv run --frozen ruff check .
uv run --frozen ruff format --check .
uv run --frozen mypy
uv run --frozen pytest
uv run --frozen chillmate-case validate
```

`pytest` builds the nominal model and the six tolerance-group models. Every
gate passes on each. It runs four single moves of gate 9. `validate` runs
every dimension that has a tolerance.
`uv.lock` fixes the dependency versions.

## See also

The repo map is the [root README](../README.md). How to build each part is
[docs/develop.html](../docs/develop.html).
