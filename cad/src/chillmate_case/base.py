"""Base: the plate that closes the shell from below, with M2 holes and keyholes.

Built in the device frame (see layout.py). Print orientation: as it lies in the
device, outer face on the bed, countersinks and keyhole pockets opening upward.
"""

from build123d import Axis, Circle, Cone, Cylinder, Part, Pos, Rectangle, chamfer

from ._shapes import OVERCUT, OVERLAP, box, centered, extruded, fuse, prism, rounded_slab
from .layout import Layout
from .parameters import HubParameters


def build_base(params: HubParameters) -> Part:
    place = Layout(params)
    solid = fuse("base", [_plate(place), *_keyhole_bosses(place)])
    for seat_y in place.keyhole_seat_ys:
        solid -= _keyhole(place, seat_y)
    for hole in _lid_holes(place):
        solid -= hole
    solid.label = "base"
    return solid


def _plate(place: Layout) -> Part:
    case, base = place.params.case, place.params.base
    inset = base.seat_width - place.params.manufacturing.printed_part_gap
    plate = rounded_slab(
        place.inner_half + inset, place.inner_radius + inset, (0, place.base_top_z)
    )
    # The outer face lies on the bed: a chamfer, never a fillet, on its edge.
    plate = chamfer(plate.edges().group_by(Axis.Z)[0], case.bed_chamfer)
    return plate - _port_notch(place) - _nail_relief(place)


def _port_notch(place: Layout) -> Part:
    """The plate ends before the plug body, which reaches below the plate's inner face."""
    half = place.port_half_width
    return box(
        (-half, half),
        (place.base_notch_y, place.side / 2 + OVERCUT),
        (-OVERCUT, place.base_top_z + OVERCUT),
    )


def _nail_relief(place: Layout) -> Part:
    """45 degree relief under the plate edge at the port: a fingernail gets under the base."""
    edge, relief, half = place.base_notch_y, place.params.base.nail_relief, place.port_half_width
    below_slope = [
        (edge - relief - OVERCUT, -OVERCUT),
        (edge + OVERCUT, -OVERCUT),
        (edge + OVERCUT, relief + OVERCUT),
    ]
    return prism("X", below_slope, (-half, half))


def _lid_holes(place: Layout) -> list[Part]:
    """Countersink from the outer face, then a clearance hole through the plate.

    The cone continues past the outer face so the cut does not end on that face.
    It is 45 degrees, so the mouth at z = 0 is still `m2_pocket`.
    """
    base = place.params.base
    depth = place.m2_cone_depth
    mouth, hole = base.m2_pocket / 2, base.m2_clearance / 2
    cone_height = depth + OVERCUT
    low, high = depth - OVERLAP, place.base_top_z + OVERCUT
    holes = []
    for x, y in place.lid_screw_places:
        cone = Pos(x, y, -OVERCUT + cone_height / 2) * Cone(mouth + OVERCUT, hole, cone_height)
        bore = Pos(x, y, (low + high) / 2) * Cylinder(hole, high - low)
        holes.append(cone + bore)
    return holes


def _keyhole_bosses(place: Layout) -> list[Part]:
    """Closed boxes on the plate: a screw head never reaches the electronics."""
    base, half = place.params.base, place.keyhole_boss_half
    top = place.base_top_z + base.keyhole_depth + place.params.case.rib
    return [
        box(
            centered(place.keyhole_x, 2 * half),
            (seat_y - half, seat_y + base.keyhole_travel + half),
            (place.base_top_z - OVERLAP, top),
        )
        for seat_y in place.keyhole_seat_ys
    ]


def _keyhole(place: Layout, seat_y: float) -> Part:
    """Opening for one wall screw: entry for the head, slot toward the front, head pocket."""
    base, x = place.params.base, place.keyhole_x
    head, slot, entry_y = base.keyhole_head, base.keyhole_slot, seat_y + base.keyhole_travel
    opening = Pos(x, entry_y) * Circle(head / 2) + Pos(x, seat_y) * Circle(slot / 2)
    opening += Pos(x, (entry_y + seat_y) / 2) * Rectangle(slot, base.keyhole_travel)
    through_plate = extruded("Z", opening, (-OVERCUT, place.base_top_z + OVERLAP))
    half = place.keyhole_pocket_half
    pocket = box(
        centered(x, 2 * half),
        (seat_y - half, entry_y + half),
        (place.base_top_z, place.base_top_z + base.keyhole_depth),
    )
    return through_plate + pocket
