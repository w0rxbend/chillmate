"""Shell: roof and four walls in one piece, the only part that shows.

Built in the device frame (see layout.py). Print orientation: upside down, the
roof on the bed. Everything inside rises from the roof as a vertical rib.
"""

from build123d import Axis, Circle, Cylinder, Part, Pos, Rectangle, Sketch, chamfer

from ._shapes import OVERCUT, OVERLAP, Span, box, extruded, fuse, rounded_slab
from .layout import Layout
from .parameters import HubParameters


def build_shell(params: HubParameters) -> Part:
    place = Layout(params)
    form = outer_form(place)
    walls = form - _cavity(place) - _base_opening(place) - _port(place)
    inside = [*_rails(place), _front_stop(place), *_cradles(place), *_screw_bosses(place)]
    # Clipping to the outer form keeps a feature from showing through a rounded corner.
    solid = fuse("shell", [walls, fuse("internals", inside) & form])
    for hole in _pilot_holes(place):
        solid -= hole
    solid.label = "shell"
    return solid


def outer_form(place: Layout) -> Part:
    """The calm outside: square with large corner radii, a small chamfer on both edges."""
    case = place.params.case
    form = rounded_slab(place.side / 2, place.outer_radius, (0, place.height))
    form = chamfer(form.edges().group_by(Axis.Z)[-1], case.top_chamfer)
    return chamfer(form.edges().group_by(Axis.Z)[0], case.bed_chamfer)


def _cavity(place: Layout) -> Part:
    return rounded_slab(place.inner_half, place.inner_radius, (-OVERCUT, place.roof_inner_z))


def _base_opening(place: Layout) -> Part:
    """Rebate in the rim: the base rests on the step it leaves in the wall."""
    seat = place.params.base.seat_width
    return rounded_slab(
        place.inner_half + seat, place.inner_radius + seat, (-OVERCUT, place.base_top_z)
    )


def port_outline(place: Layout) -> Sketch:
    """Notch in (x, z): the plug body grown by port_margin, so its upper corners are round."""
    half, top, margin = place.port_half_width, place.port_top_z, place.params.case.port_margin
    below_corners = Pos(0, (top - margin - OVERCUT) / 2) * Rectangle(
        2 * half, top - margin + OVERCUT
    )
    between_corners = Pos(0, top - margin) * Rectangle(2 * (half - margin), 2 * margin)
    corners = [Pos(side * (half - margin), top - margin) * Circle(margin) for side in (-1, 1)]
    return below_corners + between_corners + corners


def _port(place: Layout) -> Part:
    """The one opening: a notch from the bottom rim of the back wall."""
    through_wall = (place.inner_half - OVERLAP, place.side / 2 + OVERCUT)
    return extruded("Y", port_outline(place), through_wall)


def _hanging(place: Layout) -> Span:
    """Height of what hangs from the roof down to the board stop level."""
    return (place.stop_z, place.roof_inner_z + OVERLAP)


def _rails(place: Layout) -> list[Part]:
    """Two ribs beside the header strips: they locate the board along X."""
    gap, rib = place.params.manufacturing.board_gap, place.params.case.rib
    along = (place.pcb_front_y - gap - rib, place.inner_half + OVERLAP)
    rails = []
    for side in (-1, 1):
        inner = place.board_x + side * (place.board_half_width + gap)
        across = sorted((inner, inner + side * rib))
        rails.append(box((across[0], across[1]), along, _hanging(place)))
    return rails


def _front_stop(place: Layout) -> Part:
    """Rib across the front PCB edge, above the module end: it stops the board toward the front."""
    gap, rib = place.params.manufacturing.board_gap, place.params.case.rib
    reach = place.board_half_width + gap + rib
    back_face = place.pcb_front_y - gap
    return box(
        (place.board_x - reach, place.board_x + reach),
        (back_face - rib, back_face),
        _hanging(place),
    )


def _cradles(place: Layout) -> list[Part]:
    """One cradle at each end of the antenna sleeve; the cable and the bare tip pass their ends."""
    feed_end, _, axis_z = place.antenna_origin
    return [
        _cradle(place, feed_end, outward=-1, line_z=place.cable_z),
        _cradle(place, place.sleeve_end_x, outward=1, line_z=axis_z),
    ]


def _cradle(place: Layout, sleeve_end: float, outward: int, line_z: float) -> Part:
    """Block on the front wall with a slot open toward the base.

    The slot holds `cradle_grip` of the sleeve. Past the sleeve end it narrows
    to the cable or the tip, which runs at `line_z`: that step stops the sleeve
    along X. `outward` is +1 if the sleeve ends toward +X.
    """
    case, antenna = place.params.case, place.params.antenna
    gap = case.antenna_gap
    sleeve_reach = antenna.sleeve_diameter.value / 2 + gap
    line_reach = antenna.cable_diameter.value / 2 + gap
    _, axis_y, axis_z = place.antenna_origin
    stop_face = sleeve_end + outward * gap
    open_end = place.base_top_z + place.params.manufacturing.printed_part_gap
    block = box(
        _span(sleeve_end - outward * case.cradle_grip, stop_face + outward * case.rib),
        (-place.inner_half - OVERLAP, axis_y + sleeve_reach + case.rib),
        (open_end, place.roof_inner_z + OVERLAP),
    )
    sleeve_slot = box(
        _span(sleeve_end - outward * (case.cradle_grip + OVERCUT), stop_face),
        (axis_y - sleeve_reach, axis_y + sleeve_reach),
        (open_end - OVERCUT, axis_z + sleeve_reach),
    )
    line_slot = box(
        _span(sleeve_end, stop_face + outward * (case.rib + OVERCUT)),
        (axis_y - line_reach, axis_y + line_reach),
        (open_end - OVERCUT, line_z + line_reach),
    )
    return block - sleeve_slot - line_slot


def _span(one_end: float, other_end: float) -> Span:
    return (min(one_end, other_end), max(one_end, other_end))


def _screw_bosses(place: Layout) -> list[Part]:
    """Boss under the roof at each lid screw. The pilot is cut after the boss is clipped."""
    radius = place.params.base.m2_boss / 2
    low, high = place.m2_boss_z, place.roof_inner_z + OVERLAP
    return [
        Pos(x, y, (low + high) / 2) * Cylinder(radius, high - low)
        for x, y in place.lid_screw_places
    ]


def _pilot_holes(place: Layout) -> list[Part]:
    """Tap drill for an M2 screw. Stops one pitch past the tip, so the roof stays closed."""
    radius = place.params.base.m2_pilot / 2
    low, high = place.m2_boss_z - OVERCUT, place.m2_pilot_end_z
    return [
        Pos(x, y, (low + high) / 2) * Cylinder(radius, high - low)
        for x, y in place.lid_screw_places
    ]
