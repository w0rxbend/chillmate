"""The gates: each one measures the placed solids and reports what it measured.

A failing gate raises GateFailure with the measured number. The tolerances in
this module are numerical. Manufacturing gaps and print rules come from the
parameters. A pass covers geometry only: no hardware dimension is measured yet,
and nothing here proves strength, radio performance or light tightness.
"""

from collections.abc import Callable, Sequence
from dataclasses import asdict, replace
from itertools import combinations
from math import hypot, radians, sin, sqrt
from typing import Literal, NamedTuple, NotRequired, TypedDict

import numpy as np
from build123d import BoundBox, Compound, Cone, GeomType, Part, Pos, Solid, Wire
from numpy.typing import NDArray

from ._shapes import Span, box, span_between, upright_cylinder
from .assembly import Model, build_model
from .layout import SIDE_RULES, Layout
from .mesh import (
    Array,
    Grid,
    Mesh,
    cast_rays,
    depth_image,
    surface_samples,
    tessellate_in_place,
    thinnest_wall,
)
from .parameters import (
    HARDWARE_GROUPS,
    M2_HEAD_DIAMETER,
    M2_HEAD_HEIGHT,
    M2_MAJOR,
    HubParameters,
    at_tolerance_limit,
    hardware_dimensions,
    with_one_at_limit,
)
from .printing import PRINT_SETUPS, print_oriented

VOLUME_TOLERANCE = 1e-6  # mm3
DISTANCE_TOLERANCE = 1e-6  # mm
# Solids further apart than this are not measured exactly; the report then says "more than".
NEAR = 5.0
# A part resting on another may move this much less than the printed gap without touching.
FLOAT_MARGIN = 0.01
# Chord error of a meshed curved wall, counted on both of its faces.
WALL_TOLERANCE = 0.05
WALL_SAMPLE_SPACING = 2.0
INSERTION_PIXEL = 0.1
# Depth difference below which two meshed surfaces count as touching.
DEPTH_TOLERANCE = 0.03
# The floor under the device and the stopper in the port reach this far into the case:
# deeper than the bed chamfer, shallower than any wall.
SEAL_OVERLAP = 1.0
BED_TOLERANCE = 1e-3
# A facet counts as level when the cosine of its tilt is this close to 1.
LEVEL_COSINE_SLACK = 1e-6
MINIMUM_BED_AREA = 25.0  # mm2
# Mesh angle (rad) for the print check, and what is left of its error: the flat facets of a
# meshed 45 degree cone tilt up to 0.6 degrees past the limit, on slivers of under 1 mm2.
PRINT_CHECK_ANGLE = 0.05
SLOPE_TOLERANCE = 0.01  # as a sine
OVERHANG_AREA_TOLERANCE = 1.0  # mm2
BRIDGE_SAMPLE_SPACING = 1.5
# A bridge is probed in the air just below it and in the material just above it.
BRIDGE_PROBE_BELOW = 0.3
BRIDGE_PROBE_ABOVE = 0.1
# The screw that proves a keyhole: this much smaller than the opening it passes.
SCREW_HEAD_EASE = 1.0
SCREW_SHANK_EASE = 0.5
# Size (mm) of the two probes beside the slot that must be solid plate under the screw head.
BEARING_PROBE = 1.0
# The fingernail that opens the case: this thick and wide, and it reaches this far under the base.
NAIL_THICKNESS = 0.4
NAIL_WIDTH = 6.0
NAIL_REACH = 0.5
# A fitted item that is held meets its holder before it has moved this far: twice the board gap,
# more than any stated play.
HOLD_REACH = 0.8
# An M2 screw holds the base only when at least this much of its shank is in the shell.
M2_BITE = 1.0  # mm3
# A lid hole in the outer face must sit this close to its screw place.
LID_HOLE_MATCH = 0.5

# Printed parts that rest on each other, and the axis along which they do.
_RESTS_ALONG = {("shell", "base"): "Z"}
_AXES = {"X": (1.0, 0.0, 0.0), "Y": (0.0, 1.0, 0.0), "Z": (0.0, 0.0, 1.0)}

type Measured = dict[str, object]


class GateEntry(TypedDict):
    """One gate in the report: what it measured if it passed, why not if it failed."""

    gate: int
    name: str
    passed: bool
    measured: NotRequired[Measured]
    error: NotRequired[str]


class VariantOutcome(TypedDict):
    """Gate 9 for one hardware group at one end of its tolerances."""

    passed: bool
    side_mm: NotRequired[float]
    height_mm: NotRequired[float]
    error: NotRequired[str]


class Report(TypedDict):
    """What `validate` returns. The command line adds `parameters_hash`."""

    valid: bool
    units: str
    scope: str
    unmeasured_hardware: list[str]
    size_mm: Measured
    size_range_mm: Measured
    gates: list[GateEntry]
    parameters: dict[str, object]
    parameters_hash: NotRequired[str]


class GateFailure(ValueError):
    """A gate measured something outside its limit."""


# ---- gate 1 ----------------------------------------------------------------------------


def check_solids(model: Model) -> Measured:
    """Each printed part is one valid closed solid."""
    measured: Measured = {}
    for name, part in model.printed.items():
        solids = len(part.solids())
        if solids != 1 or not part.is_valid or not part.is_manifold:
            raise GateFailure(
                f"{name}: {solids} solids, valid {part.is_valid}, manifold {part.is_manifold}"
            )
        if part.volume <= VOLUME_TOLERANCE:
            raise GateFailure(f"{name}: volume {part.volume:.6f} mm3")
        measured[name] = {"volume_mm3": round(part.volume, 3)}
    return measured


# ---- gate 2 ----------------------------------------------------------------------------


def check_clearances(model: Model) -> Measured:
    """No solid intersects another, and the stated gaps hold.

    Printed parts that rest on each other touch along one axis; across it they
    must be free to move by the printed gap. Everything else keeps its gap as a
    measured distance.
    """
    gap = model.params.manufacturing.printed_part_gap
    measured: Measured = {}
    for (name_a, a), (name_b, b) in combinations(model.printed.items(), 2):
        pair = f"{name_a}/{name_b}"
        rests_along = _RESTS_ALONG.get((name_a, name_b))
        if rests_along is None:
            measured[pair] = {"gap_mm": _require_gap(pair, a, b, gap)}
        else:
            _require_no_overlap(pair, a, b)
            _require_play(pair, a, b, rests_along, gap - FLOAT_MARGIN)
            measured[pair] = {"rests_along": rests_along, "play_across_mm": gap - FLOAT_MARGIN}
    for name, reference in model.references.items():
        measured[name] = _reference_gaps(model, name, reference)
    for (name_a, a), (name_b, b) in combinations(model.references.items(), 2):
        _require_no_overlap(f"{name_a}/{name_b}", a, b)
    measured["unmeasured_hardware"] = _unmeasured_count(model.params)
    return measured


def check_hardware_fit(model: Model) -> Measured:
    """Board, antenna and USB plug keep their gaps to every printed part.

    The part of gates 2 and 7 that involves hardware; gate 9 runs it for every
    dimension that moves alone.
    """
    board, antenna = model.references["board"], model.references["antenna"]
    measured: Measured = {
        "board": _reference_gaps(model, "board", board),
        "antenna": _reference_gaps(model, "antenna", antenna),
    }
    _require_no_overlap("board/antenna", board, antenna)
    measured["usb_plug"] = check_port(model)
    return measured


def required_gap(params: HubParameters, reference: str) -> float:
    """Smallest distance a reference solid keeps from every printed part."""
    gaps = {
        "board": params.manufacturing.board_gap,
        "antenna": params.case.antenna_gap,
        "usb_plug": params.case.port_margin,
    }
    return gaps[reference]


def _reference_gaps(model: Model, name: str, reference: Part) -> Measured:
    needed = required_gap(model.params, name)
    gaps = {
        part_name: _require_gap(f"{name}/{part_name}", reference, part, needed)
        for part_name, part in model.printed.items()
    }
    return {"required_mm": needed, "gap_mm": gaps}


def _unmeasured_count(params: HubParameters) -> str:
    dimensions = hardware_dimensions(params)
    still_open = sum(not dimension.is_measured for dimension in dimensions.values())
    return f"{still_open} of {len(dimensions)} hardware dimensions are not measured"


def _box_gap(a: Compound, b: Compound) -> float:
    """Distance between the bounding boxes of two shapes; 0 if the boxes overlap."""
    box_a, box_b = a.bounding_box(), b.bounding_box()
    apart = [
        max(low_a - high_b, low_b - high_a, 0.0)
        for low_a, high_a, low_b, high_b in zip(
            tuple(box_a.min), tuple(box_a.max), tuple(box_b.min), tuple(box_b.max), strict=True
        )
    ]
    return sqrt(sum(distance**2 for distance in apart))


def overlap_volume(a: Compound, b: Compound) -> float:
    """Volume two solids share, in mm3."""
    if _box_gap(a, b) > 0:
        return 0.0
    common = a.intersect(b)
    if common is None:
        return 0.0
    return float(sum(solid.volume for shape in common for solid in shape.solids()))


def _require_no_overlap(pair: str, a: Compound, b: Compound) -> None:
    shared = overlap_volume(a, b)
    if shared > VOLUME_TOLERANCE:
        raise GateFailure(f"{pair}: the solids intersect by {shared:.4f} mm3")


def _require_gap(pair: str, a: Compound, b: Compound, needed: float) -> float | str:
    """Measured distance, or "more than NEAR" for solids that are far apart."""
    if _box_gap(a, b) > NEAR:
        return f"more than {NEAR}"
    _require_no_overlap(pair, a, b)
    distance = a.distance_to(b)
    if distance < needed - DISTANCE_TOLERANCE:
        raise GateFailure(f"{pair}: gap {distance:.4f} mm, required {needed:.4f} mm")
    return round(distance, 4)


def _require_play(pair: str, a: Part, b: Part, rests_along: str, play: float) -> None:
    for axis, direction in _AXES.items():
        if axis == rests_along:
            continue
        for sign in (-1, 1):
            offset = [sign * play * component for component in direction]
            shared = overlap_volume(Pos(*offset) * a, b)
            if shared > VOLUME_TOLERANCE:
                raise GateFailure(
                    f"{pair}: moved {sign * play:+.2f} mm along {axis} the parts "
                    f"intersect by {shared:.4f} mm3"
                )


# ---- gate 3 ----------------------------------------------------------------------------

ASSEMBLY_ORDER = (
    "shell: lay it upside down, the roof on the table",
    "board: pins down into the shell, between the two rails, USB end against the back wall",
    "antenna: lay the sleeve into its two cradles along the front wall, lay the cable loop "
    "beside the board, press the plug onto its socket",
    "base: set the plate on the seat and drive four M2 screws into the lid; to open, "
    "remove the screws and lift at the port",
    "USB plug: from the back through the port, after the device stands or hangs",
)


def check_insertion(model: Model) -> Measured:
    """Each item reaches its place straight down into the upturned shell, past what is in.

    Seen along Z from the open side, nothing fitted earlier may lie between any
    part of the item and the opening. The lid screws go in after the base is seated.
    Blind spot: the picture has INSERTION_PIXEL resolution, and only a straight
    path along Z is checked.
    """
    meshes = {name: tessellate_in_place(solid) for name, solid in model.solids.items()}
    steps = {
        "board": ["shell"],
        "antenna": ["shell", "board"],
        "base": ["shell", "board", "antenna"],
    }
    measured: Measured = {"order": list(ASSEMBLY_ORDER), "pixel_mm": INSERTION_PIXEL}
    for item, fitted_before in steps.items():
        blocked = _blocked_width(meshes[item], [meshes[name] for name in fitted_before])
        if blocked > 0:
            raise GateFailure(
                f"{item}: {blocked:.2f} mm of it lies behind fitted parts, allowed 0.00 mm"
            )
        measured[item] = {"blocked_mm": round(blocked, 2)}
    return measured


def _blocked_width(item: Mesh, obstacles: list[Mesh]) -> float:
    """Widest strip of the item, measured along X, with an obstacle between it and the opening.

    The opening is at the bottom, so an obstacle blocks where its lowest point
    lies below the highest point of the item.
    """
    grid = Grid.around(item.vertices[:, :2], INSERTION_PIXEL)
    seen_from_above = item.vertices * np.array([1.0, 1.0, -1.0])
    item_top_z = -depth_image(seen_from_above, item.triangles, grid).depth
    obstacle_bottom_z = np.full(item_top_z.shape, np.inf)
    for obstacle in obstacles:
        lowest = depth_image(obstacle.vertices, obstacle.triangles, grid).depth
        obstacle_bottom_z = np.minimum(obstacle_bottom_z, lowest)
    blocked = obstacle_bottom_z < item_top_z - DEPTH_TOLERANCE
    run = np.zeros(blocked.shape[0], dtype=np.int64)
    longest = 0
    for column in blocked.T:
        run = (run + 1) * column
        longest = max(longest, int(run.max()))
    return longest * INSERTION_PIXEL


# ---- gate 4 ----------------------------------------------------------------------------


def check_walls(model: Model) -> Measured:
    """No wall of a printed part is thinner than the minimum wall."""
    minimum = model.params.manufacturing.minimum_wall
    reach = 2 * minimum + 2
    measured: Measured = {"sample_spacing_mm": WALL_SAMPLE_SPACING}
    for name, part in model.printed.items():
        wall = thinnest_wall(tessellate_in_place(part), WALL_SAMPLE_SPACING, reach)
        if wall.thickness < minimum - WALL_TOLERANCE:
            where = ", ".join(f"{value:.1f}" for value in wall.point)
            raise GateFailure(
                f"{name}: wall {wall.thickness:.3f} mm at ({where}), minimum {minimum} mm"
            )
        measured[name] = {"thinnest_mm": round(min(wall.thickness, reach), 3), "rays": wall.rays}
    return measured


# ---- gate 5 ----------------------------------------------------------------------------


def check_closed_shell(model: Model) -> Measured:
    """The port is the only opening: top, front and both sides are closed.

    The device stands on a floor, which closes the seam around the base and the
    keyholes, and a stopper fills the port. If the air around the board is then
    cut off from the air outside, no other opening exists.
    """
    shell = model.printed["shell"].bounding_box()
    pocket = _board_pocket(model, _sealed_air(model, shell))
    leaves = _leak_directions(pocket.bounding_box(), shell)
    if leaves:
        raise GateFailure(
            "the inside is open to the outside at a place that is not the port "
            f"(the air reaches past the shell toward {', '.join(leaves)})"
        )
    return {"enclosed_air_mm3": round(pocket.volume, 1), "sealed": "floor and port"}


def _sealed_air(model: Model, shell: BoundBox) -> Part:
    """Air around the device once a floor closes the bottom and a stopper fills the port."""
    place, low, high = model.layout, shell.min, shell.max
    across, deep, tall = ((low.X, high.X), (low.Y, high.Y), (low.Z, high.Z))
    floor = box(_widened(across, NEAR), _widened(deep, NEAR), (low.Z - NEAR, low.Z + SEAL_OVERLAP))
    port_reach = place.port_half_width + SEAL_OVERLAP
    stopper = box(
        (-port_reach, port_reach),
        (high.Y - SEAL_OVERLAP, high.Y + NEAR),
        (low.Z - NEAR, low.Z + place.port_top_z + SEAL_OVERLAP),
    )
    world = box(_widened(across, 2 * NEAR), _widened(deep, 2 * NEAR), _widened(tall, 2 * NEAR))
    return world - (model.printed["shell"] + [model.printed["base"], floor, stopper])


def _board_pocket(model: Model, air: Part) -> Solid:
    """The one pocket of air that holds the middle of the PCB."""
    x, pcb_back_y, component_face_z = model.layout.board_origin
    board = model.params.board
    inside_pcb = (
        x,
        pcb_back_y - board.pcb_length.value / 2,
        component_face_z + board.pcb_thickness.value / 2,
    )
    around_board = [pocket for pocket in air.solids() if pocket.is_inside(inside_pcb)]
    if len(around_board) != 1:
        raise GateFailure("the place of the board is not in the air inside the case")
    return around_board[0]


def _leak_directions(pocket: BoundBox, shell: BoundBox) -> list[str]:
    """Sides on which the pocket reaches past the shell. The floor closes the bottom."""
    low, high = shell.min, shell.max
    return [
        direction
        for direction, outside in (
            ("-X", pocket.min.X < low.X),
            ("+X", pocket.max.X > high.X),
            ("front", pocket.min.Y < low.Y),
            ("back", pocket.max.Y > high.Y),
            ("top", pocket.max.Z > high.Z),
        )
        if outside
    ]


def _widened(span: Span, by: float) -> Span:
    return (span[0] - by, span[1] + by)


# ---- gate 6 ----------------------------------------------------------------------------


def check_keyholes(model: Model) -> Measured:
    """Two keyholes and four M2 lid holes in the outer face of the base.

    Each keyhole is proven with a wall screw that keeps keyhole_antenna_clearance
    from the antenna. Each lid hole is proven with an M2 screw: the head sits in
    the countersink above the table, the shank bites the shell, and the screw
    misses the board, the antenna and the plug.
    """
    limits = model.params.base
    openings = _outer_face_openings(model.printed["base"])
    keyholes, lid_holes = _split_openings(openings, limits.keyhole_head)
    if len(keyholes) != 2:
        raise GateFailure(f"the outer face has {len(keyholes)} keyholes, expected 2")
    if len(lid_holes) != 4:
        raise GateFailure(f"the outer face has {len(lid_holes)} M2 holes, expected 4")
    places = model.layout.lid_screw_places
    _require_lid_openings(lid_holes, places)
    measured = _prove_keyholes(model, keyholes)
    for x, y in places:
        _prove_lid_screw(model, x, y)
    measured["lid_screws"] = {
        "places_xy_mm": [[round(x, 3), round(y, 3)] for x, y in places],
        "engagement_mm": round(model.layout.m2_engagement, 2),
    }
    return measured


def _split_openings(openings: list[Wire], keyhole_head: float) -> tuple[list[Wire], list[Wire]]:
    """Keyholes are the long openings. Anything shorter is a lid hole."""
    keyholes: list[Wire] = []
    lid_holes: list[Wire] = []
    for opening in openings:
        bounds = opening.bounding_box()
        longer = max(bounds.size.X, bounds.size.Y)
        (keyholes if longer >= keyhole_head else lid_holes).append(opening)
    return keyholes, lid_holes


def _require_lid_openings(openings: list[Wire], places: tuple[tuple[float, float], ...]) -> None:
    pending = list(places)
    for opening in openings:
        # A circle's wire centre is a point on the rim. The bounding box centre is the hole.
        bounds = opening.bounding_box().center()
        distances = [hypot(x - bounds.X, y - bounds.Y) for x, y in pending]
        nearest = min(range(len(distances)), key=distances.__getitem__)
        if distances[nearest] > LID_HOLE_MATCH:
            raise GateFailure(
                f"M2 hole at ({bounds.X:.1f}, {bounds.Y:.1f}) is not at a screw place"
            )
        del pending[nearest]
    if pending:
        raise GateFailure("a screw place has no hole in the outer face")


def _prove_keyholes(model: Model, openings: list[Wire]) -> Measured:
    antenna = model.references["antenna"]
    limits, needed = model.params.base, model.params.case.keyhole_antenna_clearance
    measured: Measured = {"required_from_antenna_mm": needed}
    seats = []
    for index, opening in enumerate(sorted(openings, key=lambda wire: wire.center().Y)):
        bounds = opening.bounding_box()
        seat_y = bounds.min.Y + limits.keyhole_slot / 2
        entry_y = bounds.max.Y - limits.keyhole_head / 2
        x = bounds.center().X
        _prove_keyhole(model, x, seat_y, entry_y)
        from_antenna = _screw(model, x, seat_y).distance_to(antenna)
        if from_antenna < needed - DISTANCE_TOLERANCE:
            raise GateFailure(
                f"keyhole screw is {from_antenna:.2f} mm from the antenna, required {needed} mm"
            )
        seats.append(seat_y)
        measured[f"keyhole_{index + 1}"] = {
            "screw_seat_xy_mm": [round(x, 3), round(seat_y, 3)],
            "opening_y_mm": [round(bounds.min.Y, 3), round(bounds.max.Y, 3)],
            "from_antenna_mm": round(from_antenna, 2),
        }
    measured["screw_spacing_mm"] = round(seats[1] - seats[0], 2)
    return measured


def _outer_face_openings(base: Part) -> list[Wire]:
    """Holes in the outer face of the base, the planar face that lies on the table."""
    facing_table = [
        face
        for face in base.faces()
        if face.geom_type == GeomType.PLANE and face.normal_at().Z < -1 + DISTANCE_TOLERANCE
    ]
    outer = min(facing_table, key=lambda face: face.center().Z)
    return list(outer.inner_wires())


def _prove_keyhole(model: Model, x: float, seat_y: float, entry_y: float) -> None:
    base = model.printed["base"]
    seated = _screw(model, x, seat_y)
    for name, solid in model.solids.items():
        shared = overlap_volume(seated, solid)
        if shared > VOLUME_TOLERANCE:
            raise GateFailure(f"screw in the keyhole seat intersects {name} by {shared:.3f} mm3")
    entering = overlap_volume(_screw(model, x, entry_y), base)
    if entering > VOLUME_TOLERANCE:
        raise GateFailure(f"screw head does not pass the entry hole: {entering:.3f} mm3 overlap")
    for side in (-1, 1):
        probe = _bearing_probe(model, x, seat_y, side)
        solid_share = overlap_volume(probe, base) / probe.volume
        if solid_share < 1 - VOLUME_TOLERANCE:
            raise GateFailure(
                f"only {solid_share:.0%} of the plate beside the keyhole slot is solid: "
                "nothing holds the screw head"
            )


def _bearing_probe(model: Model, x: float, seat_y: float, side: int) -> Part:
    """Block in the plate beside the slot, where one half of the screw head bears."""
    limits = model.params.base
    beside_slot = limits.keyhole_slot / 2 + model.params.manufacturing.printed_part_gap
    under_head = (limits.keyhole_head - SCREW_HEAD_EASE) / 2
    return box(
        span_between(x + side * beside_slot, x + side * under_head),
        (seat_y - BEARING_PROBE / 2, seat_y + BEARING_PROBE / 2),
        (limits.thickness - BEARING_PROBE, limits.thickness),
    )


def _prove_lid_screw(model: Model, x: float, y: float) -> None:
    screw = _lid_screw(model, x, y)
    if screw.bounding_box().min.Z < -DISTANCE_TOLERANCE:
        raise GateFailure("M2 screw head stands proud of the table")
    shared = overlap_volume(screw, model.printed["base"])
    if shared > VOLUME_TOLERANCE:
        raise GateFailure(f"M2 screw intersects the base by {shared:.3f} mm3")
    bite = overlap_volume(screw, model.printed["shell"])
    if bite <= M2_BITE:
        raise GateFailure(f"M2 screw bites the shell by {bite:.3f} mm3")
    for name in ("board", "antenna", "usb_plug"):
        shared = overlap_volume(screw, model.references[name])
        if shared > VOLUME_TOLERANCE:
            raise GateFailure(f"M2 screw intersects {name} by {shared:.3f} mm3")


def _lid_screw(model: Model, x: float, y: float) -> Part:
    """M2 countersunk screw seated in the countersink, shank at the major diameter."""
    place = model.layout
    head_top, tip = place.m2_head_top_z, place.m2_tip_z
    head = Pos(x, y, head_top + M2_HEAD_HEIGHT / 2) * Cone(
        M2_HEAD_DIAMETER / 2, M2_MAJOR / 2, M2_HEAD_HEIGHT
    )
    shank = upright_cylinder(x, y, M2_MAJOR / 2, (head_top + M2_HEAD_HEIGHT, tip))
    return head + shank


def _screw(model: Model, x: float, y: float) -> Part:
    """Wall screw whose head hangs one printed gap above the plate, shank toward the wall."""
    limits, gap = model.params.base, model.params.manufacturing.printed_part_gap
    head_z = limits.thickness + gap
    head_length = limits.keyhole_depth - 2 * gap
    head_radius = (limits.keyhole_head - SCREW_HEAD_EASE) / 2
    head = upright_cylinder(0, 0, head_radius, (head_z, head_z + head_length))
    shank = upright_cylinder(0, 0, (limits.keyhole_slot - SCREW_SHANK_EASE) / 2, (-NEAR, head_z))
    return Pos(x, y, 0) * (head + shank)


# ---- gate 7 ----------------------------------------------------------------------------


def check_port(model: Model) -> Measured:
    """One straight plug passes the port, reaches its socket and clears the table.

    The plug body keeps port_margin from the shell and from the base, ends no
    more than the mouth gap from the socket, lies on X = 0 and stays
    table_clearance above the plane the device stands on. A fingernail must
    get under the edge of the base at the port.
    """
    params, plug = model.params, model.references["usb_plug"]
    needed = required_gap(params, "usb_plug")
    for name in ("board", "antenna"):
        _require_no_overlap(f"usb_plug/{name}", plug, model.references[name])
    gaps = {
        name: _require_gap(f"usb_plug/{name}", plug, part, needed)
        for name, part in model.printed.items()
    }
    reach = plug.distance_to(model.references["board"])
    mouth_gap = params.usb_plug.mouth_gap.value
    if reach > mouth_gap + DISTANCE_TOLERANCE:
        raise GateFailure(
            f"the plug body stops {reach:.3f} mm from the socket, more than the "
            f"mouth gap of {mouth_gap} mm: it does not reach"
        )
    bounds = plug.bounding_box()
    if abs(bounds.center().X) > DISTANCE_TOLERANCE:
        raise GateFailure(f"the port axis lies at X {bounds.center().X:.3f} mm, not at X = 0")
    table = params.case.table_clearance
    if bounds.min.Z < table - DISTANCE_TOLERANCE:
        raise GateFailure(f"the plug is {bounds.min.Z:.3f} mm above the table, required {table} mm")
    _require_nail_room(model)
    return {
        "socket": params.case.port_socket,
        "required_mm": needed,
        "gap_mm": gaps,
        "to_socket_mm": round(reach, 4),
        "above_table_mm": round(bounds.min.Z, 3),
        "fingernail_mm": {"thickness": NAIL_THICKNESS, "under_the_base": NAIL_REACH},
    }


def _require_nail_room(model: Model) -> None:
    """A fingernail comes in through the port and gets under the edge of the base."""
    edge_y = model.layout.base_notch_y
    behind = model.printed["shell"].bounding_box().max.Y + NEAR
    nail = box(
        (-NAIL_WIDTH / 2, NAIL_WIDTH / 2), (edge_y - NAIL_REACH, behind), (0, NAIL_THICKNESS)
    )
    for name, part in model.printed.items():
        shared = overlap_volume(nail, part)
        if shared > VOLUME_TOLERANCE:
            raise GateFailure(
                f"a fingernail does not get under the base at the port: {name} is in "
                f"its way by {shared:.3f} mm3"
            )


# ---- gate 8 ----------------------------------------------------------------------------


def check_printability(model: Model) -> Measured:
    """Each part prints in its stated orientation without support.

    A flat face lies on the bed, no face overhangs by more than the limit, and
    every level face above the bed is a bridge within the limit, held at both
    ends. Blind spot: bridges are probed BRIDGE_SAMPLE_SPACING apart.
    """
    return {name: _print_check(model, name) for name in model.printed}


def _print_check(model: Model, name: str) -> Measured:
    limits = model.params.manufacturing
    mesh = tessellate_in_place(print_oriented(name, model.printed[name]), angular=PRINT_CHECK_ANGLE)
    facing_down = -mesh.normals[:, 2]
    on_bed = mesh.corners[:, :, 2].max(axis=1) < BED_TOLERANCE
    level = facing_down > 1 - LEVEL_COSINE_SLACK
    bed_area = float(mesh.areas[on_bed & level].sum())
    if bed_area < MINIMUM_BED_AREA:
        raise GateFailure(f"{name}: only {bed_area:.1f} mm2 lie flat on the bed")
    steepest = sin(radians(limits.maximum_overhang_deg)) + SLOPE_TOLERANCE
    too_steep = float(mesh.areas[~on_bed & ~level & (facing_down > steepest)].sum())
    if too_steep > OVERHANG_AREA_TOLERANCE:
        raise GateFailure(
            f"{name}: {too_steep:.1f} mm2 overhang by more than "
            f"{limits.maximum_overhang_deg} degrees"
        )
    bridge = _widest_bridge(mesh, level & ~on_bed)
    if bridge > limits.maximum_bridge:
        raise GateFailure(
            f"{name}: a level face spans {bridge:.1f} mm between supports (inf: it is "
            f"not held at both ends), limit {limits.maximum_bridge} mm"
        )
    return {
        "bed_face": PRINT_SETUPS[name].bed_face,
        "bed_area_mm2": round(bed_area, 1),
        "widest_bridge_mm": round(bridge, 2),
        "print_height_mm": round(float(mesh.vertices[:, 2].max()), 2),
    }


def _widest_bridge(mesh: Mesh, level_faces: NDArray[np.bool_]) -> float:
    """Widest span under a level face; inf if some point of one is not held at both ends."""
    points, _ = surface_samples(mesh, level_faces, BRIDGE_SAMPLE_SPACING)
    if not len(points):
        return 0.0
    span = np.full(len(points), np.inf)
    for axis in ((1.0, 0.0, 0.0), (0.0, 1.0, 0.0)):
        span = np.minimum(span, _span_along(mesh, points, np.array(axis)))
    return float(span.max())


def _span_along(mesh: Mesh, points: Array, axis: Array) -> Array:
    """Air gap under each point along one axis; inf where the face ends before a support."""
    reach = float(np.linalg.norm(mesh.vertices.max(axis=0) - mesh.vertices.min(axis=0)))
    in_air = points - np.array([0.0, 0.0, BRIDGE_PROBE_BELOW])
    in_material = points + np.array([0.0, 0.0, BRIDGE_PROBE_ABOVE])
    span = np.zeros(len(points))
    for direction in (axis, -axis):
        along = np.broadcast_to(direction, points.shape)
        to_support, _ = cast_rays(in_air, along, mesh, reach)
        to_face_end, _ = cast_rays(in_material, along, mesh, reach)
        held = to_face_end >= to_support - 2 * BRIDGE_PROBE_BELOW
        span += np.where(held, to_support, np.inf)
    return span


# ---- gate 10 ---------------------------------------------------------------------------


def check_build_volume(model: Model) -> Measured:
    """Each printed part fits the printer in its print orientation, with room for a brim."""
    limits = model.params.manufacturing
    usable = {
        "X": limits.build_width - 2 * limits.brim_margin,
        "Y": limits.build_depth - 2 * limits.brim_margin,
        "Z": limits.build_height,
    }
    measured: Measured = {"usable_mm": usable, "brim_margin_mm": limits.brim_margin}
    for name, part in model.printed.items():
        size = print_oriented(name, part).bounding_box().size
        printed = {"X": size.X, "Y": size.Y, "Z": size.Z}
        for axis, length in printed.items():
            if length > usable[axis] + DISTANCE_TOLERANCE:
                raise GateFailure(
                    f"{name}: {length:.1f} mm along {axis} on the bed, the printer has "
                    f"{usable[axis]:.1f} mm"
                )
        measured[name] = {axis: round(length, 2) for axis, length in printed.items()}
    return measured


# ---- gate 11 ---------------------------------------------------------------------------

# Each fitted item and the printed parts that hold it. Every item is held in all six directions.
_HELD: tuple[tuple[str, tuple[str, ...]], ...] = (
    ("base", ("shell",)),
    ("board", ("shell", "base")),
    ("antenna", ("shell", "base")),
)
_DIRECTIONS = ("+X", "-X", "+Y", "-Y", "+Z", "-Z")


def check_retention(model: Model) -> Measured:
    """Every fitted item is held: pushed HOLD_REACH in any direction it meets its holder.

    The gaps of gate 2 only show that nothing touches. Here the base, the board
    and the antenna are pushed each way, and a rim, seat, wall, rail, stop,
    cradle, the base plate or an M2 screw threaded into the shell must be in
    the way. A head that only sits in the countersink does not count. Blind
    spot: any overlap counts; the strength of what holds is not assessed.
    """
    anchored = _anchored_screws(model)
    measured: Measured = {"reach_mm": HOLD_REACH}
    for item, holders in _HELD:
        measured[item] = {
            direction: _holder(model, item, holders, direction, anchored)
            for direction in _DIRECTIONS
        }
    return measured


def _anchored_screws(model: Model) -> list[Part]:
    """Lid screws whose thread bites the shell. One of them holds the whole plate."""
    shell = model.printed["shell"]
    anchored = []
    for x, y in model.layout.lid_screw_places:
        screw = _lid_screw(model, x, y)
        if overlap_volume(screw, shell) > M2_BITE:
            anchored.append(screw)
    return anchored


def _holder(
    model: Model, item: str, holders: Sequence[str], direction: str, anchored: Sequence[Part]
) -> str:
    """What stops `item` when it moves HOLD_REACH toward `direction`."""
    step = HOLD_REACH if direction[0] == "+" else -HOLD_REACH
    moved = Pos(*(step * component for component in _AXES[direction[1]])) * model.solids[item]
    for name in holders:
        if overlap_volume(moved, model.printed[name]) > VOLUME_TOLERANCE:
            return name
    held_by_screw = item == "base" and any(
        overlap_volume(moved, screw) > VOLUME_TOLERANCE for screw in anchored
    )
    if held_by_screw:
        return "m2_screw"
    raise GateFailure(
        f"{item}: moved {HOLD_REACH} mm toward {direction} it meets no printed part: "
        "nothing holds it there"
    )


# ---- report -----------------------------------------------------------------------------

type Gate = tuple[int, str, Callable[[Model], Measured]]

# Gates 1 to 8 of the specification, the owner's printer, and the check that what is fitted
# is also held.
MODEL_GATES: tuple[Gate, ...] = (
    (1, "each printed part is one valid closed solid", check_solids),
    (2, "no intersections and the stated clearances hold", check_clearances),
    (3, "board, antenna and base can be put in by hand", check_insertion),
    (4, "minimum wall thickness holds", check_walls),
    (5, "the port is the only opening", check_closed_shell),
    (6, "keyholes and M2 lid screws hold, and keyholes keep away from the antenna", check_keyholes),
    (7, "the port takes one straight plug that clears the table", check_port),
    (8, "each part prints in its orientation without support", check_printability),
    (10, "each part fits the build volume with a brim", check_build_volume),
    (11, "everything fitted is held in place", check_retention),
)
TOLERANCE_GATE = (9, "the model builds and passes at the tolerance limits")


def run_gates(model: Model) -> list[GateEntry]:
    """Run gates 1 to 8, 10 and 11 on one model; a failure does not stop the others."""
    results: list[GateEntry] = []
    for number, name, check in MODEL_GATES:
        try:
            entry: GateEntry = {
                "gate": number,
                "name": name,
                "passed": True,
                "measured": check(model),
            }
        except GateFailure as failure:
            entry = {"gate": number, "name": name, "passed": False, "error": str(failure)}
        results.append(entry)
    return results


_LIMITS: tuple[tuple[Literal[-1, 1], str], ...] = ((-1, "low"), (1, "high"))


class LimitMove(NamedTuple):
    """One move of gate 9: `target` (a group, or one `group.field`) to one end of its tolerance."""

    label: str
    target: str
    direction: Literal[-1, 1]


# Parameters with one move applied: with_group_at_limit or with_one_at_limit.
type _AtLimit = Callable[[HubParameters, str, Literal[-1, 1]], HubParameters]


def group_moves() -> list[LimitMove]:
    """Each hardware group at each end of its tolerances."""
    return [
        LimitMove(f"{group}_{limit}", group, direction)
        for group in HARDWARE_GROUPS
        for direction, limit in _LIMITS
    ]


def single_dimension_moves(params: HubParameters) -> list[LimitMove]:
    """Each hardware dimension that has a tolerance, alone, at each end of it."""
    return [
        LimitMove(f"{name}_{limit}", name, direction)
        for name, dimension in hardware_dimensions(params).items()
        if dimension.tolerance > 0
        for direction, limit in _LIMITS
    ]


def with_group_at_limit(
    params: HubParameters, group: str, direction: Literal[-1, 1]
) -> HubParameters:
    """Parameters with every dimension of one hardware group at one end of its tolerances."""
    return replace(params, **{group: at_tolerance_limit(getattr(params, group), direction)})


def tolerance_variants(params: HubParameters) -> dict[str, VariantOutcome]:
    """Gate 9, whole groups: each hardware group at each end of its tolerances, every gate rerun.

    All dimensions of one group move together. `single_moves` moves them one at
    a time. Mixed corners in between are not covered.
    """
    return {move.label: run_variant(params, move.target, move.direction) for move in group_moves()}


def run_variant(params: HubParameters, group: str, direction: Literal[-1, 1]) -> VariantOutcome:
    """Outcome of gates 1 to 8, 10 and 11 with one hardware group at one end of its tolerances."""
    try:
        model = build_model(with_group_at_limit(params, group, direction))
    except ValueError as error:
        return {"passed": False, "error": f"does not build: {error}"}
    failures = [
        f"gate {entry['gate']}: {entry['error']}"
        for entry in run_gates(model)
        if not entry["passed"]
    ]
    outcome: VariantOutcome = {
        "passed": not failures,
        "side_mm": model.layout.side,
        "height_mm": round(model.layout.height, 2),
    }
    if failures:
        outcome["error"] = "; ".join(failures)
    return outcome


def single_moves(params: HubParameters) -> dict[str, str | None]:
    """Gate 9, one at a time: each hardware dimension alone at each end of its tolerance.

    The model is rebuilt and its hardware clearances are measured
    (check_hardware_fit). The other gates run for whole groups only. Returns
    for each move why the hardware no longer fits, or None if it does.
    """
    return {
        move.label: single_move(params, move.target, move.direction)
        for move in single_dimension_moves(params)
    }


def single_move(params: HubParameters, name: str, direction: Literal[-1, 1]) -> str | None:
    """Why the hardware no longer fits with `name` at one end of its tolerance; None if it fits."""
    try:
        check_hardware_fit(build_model(with_one_at_limit(params, name, direction)))
    except GateFailure as failure:
        return str(failure)
    except ValueError as error:
        return f"does not build: {error}"
    return None


def validate(params: HubParameters) -> Report:
    """Build the model, run every gate and return the report. `valid` is true if all pass."""
    model = build_model(params)
    sweep = _tolerance_gate(params)
    gates = sorted([*run_gates(model), sweep], key=lambda entry: entry["gate"])
    dimensions = hardware_dimensions(params)
    still_open = [name for name, dimension in dimensions.items() if not dimension.is_measured]
    return {
        "valid": all(entry["passed"] for entry in gates),
        "units": "mm",
        "scope": (
            f"Geometry only. {len(still_open)} of {len(dimensions)} hardware dimensions are not "
            "measured, so a pass does not verify that the hardware fits: see unmeasured_hardware."
        ),
        "unmeasured_hardware": still_open,
        "size_mm": size_budget(model.layout),
        "size_range_mm": size_range(params),
        "gates": gates,
        "parameters": asdict(params),
    }


def _tolerance_gate(params: HubParameters) -> GateEntry:
    """Gate 9: whole groups and single dimensions at their tolerance limits."""
    variants, singles = tolerance_variants(params), single_moves(params)
    single_failures = {move: error for move, error in singles.items() if error}
    number, name = TOLERANCE_GATE
    failed = [variant for variant, outcome in variants.items() if not outcome["passed"]]
    failed += list(single_failures)
    sweep: GateEntry = {
        "gate": number,
        "name": name,
        "passed": not failed,
        "measured": {
            "groups": variants,
            "single_dimensions": {"moves": len(singles), "failed": single_failures},
        },
    }
    if failed:
        sweep["error"] = f"fails at {', '.join(failed)}"
    return sweep


def size_budget(place: Layout) -> Measured:
    """Side and height of the case, and what each of them is spent on."""
    params = place.params
    board, case, gap = params.board, params.case, params.manufacturing.board_gap
    height = {
        "base": place.base_top_z,
        "gap_below_the_board": gap,
        "tallest_component": place.tallest_component,
        "pcb": board.pcb_thickness.value,
        "header_pins": board.pin_length_below_pcb.value,
        "gap_above_the_pins": gap,
        "roof": case.roof,
        "total": place.height,
    }
    along_y = {
        "back_wall": case.shell_wall,
        "gap_and_socket_overhang": place.inner_half - place.pcb_back_y,
        "pcb": board.pcb_length.value,
        "cable_turn_and_cradle": place.pcb_front_y - place.antenna_y,
        "antenna_axis_to_front_wall": place.antenna_y + place.inner_half,
        "front_wall": case.shell_wall,
        "total": place.side,
    }
    return {
        "side": place.side,
        "side_driven_by": [SIDE_RULES[name] for name in place.side_drivers],
        "along_y": {zone: round(length, 2) for zone, length in along_y.items()},
        "height": {zone: round(length, 2) for zone, length in height.items()},
        "corner_radius": round(place.outer_radius, 2),
        "keyhole_screw_spacing": round(place.keyhole_spacing, 2),
    }


def size_range(params: HubParameters) -> Measured:
    """Smallest and largest side and height over the tolerance limits of gate 9.

    Layout only, no solids: whole groups and single dimensions, each at both ends.
    """
    variants: list[tuple[_AtLimit, LimitMove]] = [
        (with_group_at_limit, move) for move in group_moves()
    ]
    variants += [(with_one_at_limit, move) for move in single_dimension_moves(params)]
    sides, heights, unbuildable = [], [], 0
    for at_limit, move in variants:
        try:
            place = Layout(at_limit(params, move.target, move.direction))
        except ValueError:
            unbuildable += 1
            continue
        sides.append(place.side)
        heights.append(round(place.height, 2))
    return {
        "side": [min(sides), max(sides)],
        "height": [min(heights), max(heights)],
        "variants": len(variants),
        "do_not_build": unbuildable,
    }
