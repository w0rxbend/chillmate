# chillmate case

Parametric CAD model of the case for the hub: one ESP32-S3 board and its
2.4 GHz wire antenna, powered by one USB-C cable. The board is described in the
[repo overview](../README.md#hardware).

The model is Python code built on build123d. It holds three printed parts
(body, back, stand), three reference solids of the hardware (board, antenna,
USB-C plug), eleven checks and the exports.

**State: design proposal. Nothing is printed and no hardware dimension is
measured.** All checks pass on nominal values from datasheets, a photo and
guesses. A pass is about geometry only.

## Next action

1. Install once: `uv sync --frozen`
2. Make the review pictures: `uv run --frozen chillmate-case preview`
3. Open `artifacts/previews/preview_front.png`, then the other ten files there.
4. Decide on the look and on the height (see "Size").
5. Measure the hardware (see "The eleven measurements"). The USB cable comes
   first: it decides 75 mm of the height.

## Size

One slim tower, 48 mm wide, 30 mm deep, 213.7 mm tall. On its stand the device
is 216.7 mm tall. The foot covers 80.5 x 62.5 mm and is 18 mm tall. The expected envelope was
150 to 180 mm tall, 44 to 48 mm wide, 28 to 32 mm deep. Width and depth fit.
The height does not, and this is where it goes:

| Zone, bottom to top | Height (mm) | Driven by |
| --- | --- | --- |
| USB plug, strain relief, cable bend | 74.7 | `usb_plug.body_length` 25, `strain_relief_length` 15, `cable_bend_radius` 30, `cable_diameter` 4 |
| Board | 63.4 | `board.pcb_length`, `board.module_overhang` |
| Gap between board and antenna | 12.0 | `case.antenna_standoff` |
| Antenna sleeve and tip | 55.0 | `antenna.sleeve_length`, `antenna.tip_length` |
| Seam and rounded top | 8.6 | `case.top_radius`, `back.seat_width` |

Three of the four USB cable values are guesses. With every USB value at the low
end of its band the body is 185.5 mm tall, at the high end 241.9 mm. Each
millimetre of plug or bend is one millimetre of height. `validate` prints this
table as `height_budget_mm`.

## Commands

Run from this directory, one at a time: this PC resets under parallel load.
`--root PATH` names another project directory and goes before the command.
A command prints one JSON document. On an error it prints one line and exits
with status 1.

| Command after `uv run --frozen chillmate-case` | Result | Time here |
| --- | --- | --- |
| `unmeasured` | Hardware dimensions without a reading, the eleven requests first | 1 s |
| `parameters` | Full parameter tree with value, tolerance, evidence and source | 1 s |
| `validate` | Runs all checks, writes `artifacts/reports/validation.json`. Exit status 1 if one fails | 5 to 8 min |
| `export [--output DIR]` | Runs `validate` first. Then writes STEP, STL and `manifest.json` to `dist/` | 5.5 to 8 min |
| `preview [--output DIR]` | Writes eight SVG drawings and three PNG pictures to `artifacts/previews/` | 30 s |

`export` writes nothing when a check fails. `dist/` and `artifacts/` are
ignored by git.

Changing a parameter regenerates everything: edit `refs/measurements.yaml` (a
hardware reading) or a default in `src/chillmate_case/parameters.py` (a design
value), then run the command again.

### Files

| File | Content |
| --- | --- |
| `dist/step/chillmate-hub.step` | Assembly: three printed parts and three reference solids, device frame |
| `dist/step/{body,back,stand}.step` | One printed part each, device frame |
| `dist/stl/{body,back,stand}.stl` | One printed part each, already in print orientation, bed face on Z = 0 |
| `dist/manifest.json` | Units, SHA-256 of each file, print orientation, all parameters and their hash, hash of the model code |
| `artifacts/previews/view_{front,back,side,top,isometric}.svg` | Line drawings of the assembled device, hidden lines removed, scale 1:1 in mm |
| `artifacts/previews/view_exploded.svg` | All six solids pulled apart |
| `artifacts/previews/section_middle.svg` | Cut at X = 0, seen from the left. Grey: printed. Blue: hardware. Behind the cut: USB cable |
| `artifacts/previews/section_loop.svg` | Cut through the antenna axis, seen from the front: antenna, clips, cable loop, guide ribs, pin rows |
| `artifacts/previews/preview_{front,back,open}.png` | Shaded pictures. `open` shows the hardware with the back plate off |

Reference solids are never written as STL. Two runs of `preview` write the same
bytes (checked).

## Parts and printing

FDM, 0.4 mm nozzle, PLA or PETG. No part needs support. The settings are a
starting point; nothing is print-tested.

| Part | On the bed | Printed size (mm) | Volume (cm3) | Settings to start with |
| --- | --- | --- | --- | --- |
| `body` | Bottom face. The body stands upright | 48 x 30 x 213.7 | 63.9 | 0.2 mm layers, 5 perimeters (walls print solid), brim, seam at the back |
| `back` | Outer face. Hooks, ribs and keyhole pockets point up | 31.5 x 203 x 19.2 | 18.4 | 0.2 mm layers, 5 perimeters, textured plate for a matte face. PETG (see hooks) |
| `stand` | Bottom face. The pocket opens upward | 80.5 x 62.5 x 18 | 53.7 | 0.2 mm layers, solid (100 % infill): the foot is the ballast and gate 10 weighs it solid |

1. The body needs a printer with at least 215 mm of Z height.
2. Edges on the bed carry a 0.6 mm chamfer, never a fillet.
3. Widest bridges: 29.6 mm in the body (hidden, above the window), 10.2 mm in
   the back (keyhole pocket). The limit is 40 mm.
4. Overhangs are 45 degrees at most: every inner rib starts on a 45 degree
   slope.

## Assembly order

1. LED: cover the red LED on the board with a piece of opaque tape (see
   "Still assumed", item 2).
2. Antenna: press the sleeve into its two clips from the back. Each clip is a
   pair of spring fingers that open 0.15 mm per side. Lay the cable loop
   between the two guide ribs. Leave the plug end hanging out.
3. Board: pins toward the front wall, USB end down, between the rails. The pin
   rows straddle the cable loop.
4. Antenna plug: bring it over the upper board end and press it onto its socket.
5. USB plug: from below into either socket. The cable leaves through the port
   at the bottom rear.
6. Back: press the plate in until all eight hooks snap. To open, pull its lower
   edge at the cable port.
7. Shelf: drop the body into the stand, cable through the rear channel.
   Wall: two screws 60 mm apart, one above the other, with 2.5 mm between wall
   and screw head. Hang the body by its keyholes and slide it down 8 mm. The
   stand is not used.

The keyholes take a screw with a head up to 8 mm across and a shank up to 4 mm.

## Design rules and how each is met

| Owner decision | How the model meets it | Checked by |
| --- | --- | --- |
| One calm form, soft radii, nothing on the front | Rounded cross-section (10 mm front, 7 mm back), 6 mm around the top, no feature on front or sides | Gate 5, previews |
| Exactly one seam, on the back | The back plate sits flush inside a frame on the back face | Gate 5, `view_back.svg` |
| Slim upright body, board vertical, USB end down | Board parallel to the front, pins forward, parts toward the back plate | Gate 2 |
| Antenna straight, vertical, above the board, centred | Two spring clips, a web behind each and a seat on the centre line, 12 mm above the board | Gates 2 and 3. Gate 11: the clips hold it |
| Shelf: must not tip | Separate foot, 16 mm wider than the body on every side, with a pocket 15 mm deep. The body is loose in it and jams after at most 2.3 degrees of lean | Gate 10: tips at 21.8 degrees |
| Wall: two keyholes in the back, away from the antenna | Closed pockets in the plate, top screw 20 mm below the sleeve | Gate 6 |
| No supports, clearances, wall thickness | 0.25 mm between printed parts, 0.4 mm around the board, shell 2.2 mm, ribs 1.6 mm | Gates 2, 4, 8 |
| Snap-in back, hidden hooks, opens again | Eight cantilever hooks on the plate, both barb flanks at 45 degrees, gusset at each root, strain 0.9 % | Gate 3 (way in, strain reported), layout rule (strain limit), gate 11 (the catches hold it) |
| One cable, hidden at the bottom rear, either socket | One port through the bottom wall and the sill, wide enough for both sockets | Gates 3 and 7 |
| No LED light on the front or the sides | No opening there. The LED faces the back plate. Tape on the LED | Gate 5 for openings only. Glow through the walls is not checked |

## The checks

`validate` runs gates 1 to 9 from the specification, one more for the stand
and one for retention. Every check measures the placed solids.

| No. | Check | How | Blind spot |
| --- | --- | --- | --- |
| 1 | Each printed part is one valid closed solid | Solid count, validity, manifold, volume | |
| 2 | No intersections, stated clearances hold | Boolean overlap and exact distance for every pair. Parts that rest on each other must move 0.24 mm across the seat without touching | |
| 3 | Hardware can be put in by hand | Seen from the back, nothing fitted earlier lies behind the item. Snap lips may cover it by their stated interference. The strain of each snap arm is reported; the layout refuses to build above 1.5 % | Straight path along Y only, 0.1 mm grid. Strain is a beam formula, not a measurement |
| 4 | Minimum wall 1.6 mm | Rays through the material from points 2 mm apart, between opposed faces | A thin spot smaller than the spacing |
| 5 | Front, sides, top have no opening | Device against a wall and on a floor: the air around the board must be cut off from outside | The lowest 1 mm and the rearmost 1 mm are covered by the wall and the floor |
| 6 | Keyholes outside the antenna zone | Openings in the back face, then a screw in each: seat free, entry free, solid plate under the head | |
| 7 | Cable bay holds the plug in either socket | Gate 2 for the plug in each socket | |
| 8 | Prints without support | Flat bed face, overhang at most 45 degrees, every level face a bridge held at both ends | Bridges probed 1.5 mm apart |
| 9 | Passes at the tolerance limits | Rebuilds with each hardware group at its low and its high end and reruns 1 to 8, 10 and 11. Then moves each of the 33 dimensions with a tolerance alone to each end (66 models): each must build and keep every hardware clearance, with the plug in either socket | Single moves do not rerun gates 3 to 6, 8, 10 and 11. Mixed corners are not covered |
| 10 | Does not tip on the stand | The body stands loose in the pocket. Toward each side it is turned about the pocket rim until it touches the pocket again; that must happen before its centre of mass passes the rim. Then body and foot tip as one. Limit 15 degrees | Printed parts as solid bodies. Hardware weight, friction and cable pull are not included |
| 11 | What is fitted is held | Back plate, board, antenna and body are pushed 0.8 mm each way. A printed part must be in the way: catch, seat, frame, rail, stop, retainer, clip or pocket wall | Any overlap counts; strength is not assessed. Upward the antenna and the body are held by weight only |

Each check has a test that breaks the geometry on purpose and expects the
failure (`tests/test_assembly.py`). For gate 11 the tests delete the catches,
the retainers, the rails, the stops and the clips, one at a time.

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

Eighteen more hardware dimensions are in the model and also unmeasured. Three
of them move the height and are worth a reading:

1. `usb_plug.strain_relief_length`: 15 ± 7, a guess.
2. `usb_plug.cable_bend_radius`: 30 ± 10, the tightest bend the cable takes
   without force.
3. `usb_plug.cable_diameter`: 4.0 ± 1.0.

Measurement 10 matters for another reason: no public drawing shows an antenna
socket on this module. Both values are placeholders.

## Departures from the design guidance

1. Height 213.7 mm instead of 150 to 180 mm. The hardware alone stacks to
   192.7 mm with the nominal values. See "Size".
2. The antenna is centred across the width, not across the depth. Its axis is
   7.2 mm behind the front face, in the plane of the stowed cable loop between
   the pin rows. Centring it in depth would move the board back and leave no
   room for the keyhole pockets behind it. The 5 mm from the front wall to the
   axis are also the length of the clip fingers: shorter fingers strain more.
3. The cable loop is guided by two ribs outside its legs and by the PCB behind
   it. The ribs have no lip: the loop is held by its own spring. The stretch
   over the upper board end to the plug is not guided and not modelled, and no
   gate checks it. The drawn loop spends the whole cable, so the real loop is
   shorter. Calculated from the layout, not modelled: loop and plug are about
   7.5 mm apart in depth, so a plain U-turn there has a radius near 3.8 mm,
   below the 6.8 mm bend radius. A wider turn has to rise beside the sleeve.
   Both plug position values are guesses, so this route stays open until
   measurement 10 is in.
4. The board is captured, not clamped. Rails hold the header strips sideways,
   two shelves carry the lower PCB corners, two wedges stop the upper ends of
   the header strips, two ribs on the back plate stop the tallest parts. Each
   keeps 0.4 mm, so the board can move 0.8 mm front to back.
5. The corners of the seam are 45 degree chamfers, not radii. A rounded upper
   corner would overhang by more than 45 degrees when the body prints upright.
6. The cable port is larger than the cable: 17.9 mm wide and open from the back
   face to below the plug. That serves both sockets and lets the cable drop
   straight down on a wall.
7. Gates 10 and 11 are additions. Gate 10 checks the owner rule that the
   device must not tip. Gate 11 checks that every fitted part is held.
8. The PNG pictures are written with zlib from the standard library. Pillow is
   not a dependency.
9. A socket that sits further back than the plug's 0.31 mm mouth gap cannot
   take the plug fully. The model then lets the plug body stop at the PCB edge.
10. The foot is 18 mm tall, not a thin plate. The body is not locked to it. A
    pocket 6 mm deep let the body turn out without touching (measured). At
    15 mm the body jams after at most 2.3 degrees of lean.
11. `board.component_height` is no longer required to be the tallest value. The
    layout uses the tallest of component, USB socket, module and antenna plug,
    so one lone reading cannot stop the build.

## Still assumed, not verified

1. Hardware: 37 of 37 dimensions are unmeasured. Public material says a genuine
   ESP32-S3-WROOM-1 has no antenna socket at all. Check the module first.
2. Light: the gates prove there is no opening on the front, the sides and the
   top. They do not prove that 2.2 mm of filament blocks the red LED. The model
   has no light barrier: a cup around the LED needs the LED position and the
   parts around it, and neither is measured. Until then: tape on the LED, an
   opaque filament, and a look at the closed case in a dark room.
3. Print: nothing is printed. Clearances, the snap force of hooks and clips and
   the fit of the plate are untested.
4. Hooks: they print standing, so they bend across the layers. The strain is
   0.9 % with the plate pushed to one side and 0.6 % with it centred (limit
   1.5 %, beam formula). Print the back in PETG. PLA is untested.
5. Clips: each finger bends 0.15 mm, strain 0.9 % by the same formula. The
   fingers bend within the layers. The mouth is only 0.3 mm narrower than the
   sleeve, so measure the sleeve (request 6) before printing the body.
6. Back plate: it can move 0.35 mm outward before the hooks hold (measured).
   Less play needs hooks that press on the catches, and the 0.2 to 0.3 mm rule
   between printed parts forbids that. Decide after the first print.
7. Seam: the top edge of the window is a level bridge of 27 mm, 0.25 mm above
   the plate. A sagging bridge closes that gap. Check it on the first print.
8. Stability: 21.8 degrees is for solid printed parts alone. A stiff USB cable
   can push a light device over. The body lifts out of the foot freely.

More limits, smaller: the metal tongue of the USB plug is not modelled. It
needs about 6.5 mm of travel below the socket, so plug the cable in before the
body goes into the stand. Keyhole screw sizes are what
the case accepts, not a measured screw. The radio effect of the board, the
screws and the wall on the antenna is not assessed. The second export in one
Python process differs from the first in one OCCT counter; a fresh process
repeated the same bytes when checked.

## Model and evidence

Units are millimetres. Device frame: +X right as seen from the front, +Y from
front to back (the back touches the wall), +Z up. Z = 0 is the plane the device
stands on. The printed parts are built in case coordinates (origin in the
middle of the body's bottom face) and lifted by the floor of the stand.

| File in `src/chillmate_case/` | Holds |
| --- | --- |
| `parameters.py`, `measurements.py` | Parameters, evidence, caliper readings |
| `layout.py` | Every derived position, and the rules that say when the hardware no longer fits |
| `body.py`, `back.py`, `stand.py`, `references.py` | The three printed parts and the three reference solids |
| `assembly.py`, `printing.py` | Placement, exploded arrangement, print orientation |
| `validation.py`, `mesh.py` | The checks and the mesh measurements they use |
| `export.py`, `drawing.py`, `shading.py`, `cli.py` | STEP, STL, manifest, drawings, pictures, commands |

Parameters are frozen dataclasses in seven groups. `board`, `antenna` and
`usb_plug` are hardware. `manufacturing` holds the print rules fixed by the
owner and the strain limit for snap arms. `case`, `back` and `stand` hold
design values: chosen, not measured, so they carry no evidence tag. A few small
design values are constants in the code, for example the barb crest. The
manifest covers them with `source_sha256`, a hash of the model code.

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

The reference solids are envelopes and are never printed. The board shows its
pin side to the front, so X is mirrored against a drawing of the component
face: the native "USB" socket is at +X, the UART "COM" socket at -X. The
assembly shows the cable in the native USB socket. Each docstring in
`references.py` lists what the solid leaves out.

## Development checks

Run one at a time.

```bash
uv run --frozen ruff check .
uv run --frozen ruff format --check .
uv run --frozen mypy
uv run --frozen pytest
uv run --frozen chillmate-case validate
```

`pytest` takes about 7 minutes. It runs three of the 66 single moves of gate 9;
`validate` runs all of them. `uv.lock` fixes the dependency versions.
