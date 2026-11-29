"""Base: the plate that closes the shell from below, with snap hooks and keyholes.

Built in the device frame (see layout.py). Print orientation: as it lies in the
device, outer face on the bed, hooks and keyhole pockets rising from the plate.
"""

from build123d import Axis, Circle, Part, Plane, Pos, Rectangle, chamfer, mirror

from ._shapes import OVERCUT, OVERLAP, box, centered, extruded, fuse, prism, rounded_slab
from .layout import BARB_CREST, Layout
from .parameters import HubParameters


def build_base(params: HubParameters) -> Part:
    place = Layout(params)
    hooks = [_hook(place, side, y) for side, y in place.hook_places]
    solid = fuse("base", [_plate(place), *_keyhole_bosses(place), *hooks])
    for seat_y in place.keyhole_seat_ys:
        solid -= _keyhole(place, seat_y)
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


def _hook(place: Layout, side: int, center_y: float) -> Part:
    """Cantilever arm beside a side wall; its barb points at the wall, both flanks at 45 degrees."""
    base = place.params.base
    face, tip, barb = place.hook_face_x, place.hook_tip_z, place.barb_height
    inner, root, gusset = face - base.hook_thickness, place.base_top_z, base.hook_root_gusset
    along = centered(center_y, base.hook_width)
    arm = box((inner, face), along, (root - OVERLAP, tip))
    barb_outline = [
        (face - OVERLAP, tip),
        (face, tip),
        (face + barb, tip - barb),
        (face + barb, tip - barb - BARB_CREST),
        (face, tip - 2 * barb - BARB_CREST),
        (face - OVERLAP, tip - 2 * barb - BARB_CREST),
    ]
    # The gusset lies on the inner side; the outer side must pass the catch.
    gusset_outline = [
        (inner - gusset - OVERLAP, root - OVERLAP),
        (inner + OVERLAP, root + gusset + OVERLAP),
        (inner + OVERLAP, root - OVERLAP),
    ]
    hook = arm + prism("Y", barb_outline, along) + prism("Y", gusset_outline, along)
    return hook if side > 0 else mirror(hook, Plane.YZ)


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
