"""Where everything sits: positions derived from the parameters, never stored twice.

Device frame: origin in the middle of the footprint on the plane the device
stands on, +X right as seen from the front, +Y front to back, +Z up. The back
wall carries the port. The side of the square footprint is derived: the layout
takes the smallest side for which every side rule holds.
"""

from dataclasses import dataclass, field
from functools import cached_property
from math import acos, ceil, cos, hypot, inf, isfinite, pi, sin, sqrt

from .parameters import M2_HEAD_HEIGHT, M2_MAJOR, M2_PITCH, SOCKET_SIDES, HubParameters

type Point2 = tuple[float, float]
type Point3 = tuple[float, float, float]

# The head pocket is this much wider than the entry hole, so the two never meet at a tangent.
KEYHOLE_EASE = 0.6
# A boss may merge into the wall by this much instead of standing a printed gap off it.
BOSS_BITE = 0.5
# Extra keep-out so a boss that clears these rules still clears the solid.
SITE_MARGIN = 0.3
# Search step and how many steps a screw may walk off its first guess.
WALK_STEP = 0.5
WALK_LIMIT = 25
# Halvings of the angle search: 60 halvings of an interval under pi reach double precision.
_BISECTION_STEPS = 60
# The side is a multiple of this.
SIDE_STEP = 0.5
MAXIMUM_SIDE = 180.0
# Spacing (mm) of the points that stand for the antenna cable in the side rules, and what
# is added to its clearance for the path between two points.
CABLE_SAMPLE_SPACING = 1.0
CABLE_SAMPLE_SLACK = 0.05

# What each side rule stands for in the report.
SIDE_RULES = {
    "lane": "board length, cable turn at the antenna plug and antenna lane, along Y",
    "board": "board, rails and port position, along X",
    "antenna": "antenna length between the front corners",
    "cable": "antenna cable loop beside the board, inside the wall and the front corner",
    "keyholes": "two keyhole pockets beside the board",
    "screws": "four M2 bosses clear of the antenna, the board, the cable and the keyholes",
}


@dataclass(frozen=True)
class CableRoute:
    """Flat path of the antenna cable from the sleeve to the plug, every bend at `radius`.

    Seen from above, starting at the feed end of the sleeve and heading away from
    it: `lead` straight on, a quarter turn to the right, `wall_leg` toward the
    back, a half turn to the right, `board_leg` toward the front, `return_angle_rad`
    more to the right, then a left turn of half a circle plus `return_angle_rad`
    that ends on the antenna plug. The path lies `drop` below the sleeve axis.
    """

    radius: float
    lead: float
    wall_leg: float
    board_leg: float
    return_angle_rad: float
    drop: float

    @property
    def moves(self) -> tuple[tuple[float, float], ...]:
        """Each move: a straight length, then a turn in radians (positive to the left)."""
        return (
            (self.lead, -pi / 2),
            (self.wall_leg, -pi),
            (self.board_leg, -self.return_angle_rad),
            (0.0, pi + self.return_angle_rad),
        )

    @property
    def length(self) -> float:
        turned = sum(abs(turn) for _, turn in self.moves)
        return sum(straight for straight, _ in self.moves) + self.radius * turned

    def plan_points(self, spacing: float) -> list[Point2]:
        """Points about `spacing` apart along the path, in the antenna frame.

        Origin at the feed end of the sleeve, the sleeve along +X, so the path
        starts toward -X (see references.build_antenna).
        """
        x, y, heading = 0.0, 0.0, pi
        points = [(x, y)]
        for straight, turn in self.moves:
            steps = ceil(straight / spacing)
            for _ in range(steps):
                x += straight / steps * cos(heading)
                y += straight / steps * sin(heading)
                points.append((x, y))
            left = 1.0 if turn > 0 else -1.0
            center = (x - left * self.radius * sin(heading), y + left * self.radius * cos(heading))
            steps = ceil(self.radius * abs(turn) / spacing)
            for _ in range(steps):
                heading += turn / steps
                x = center[0] + left * self.radius * sin(heading)
                y = center[1] - left * self.radius * cos(heading)
                points.append((x, y))
        return points


@dataclass(frozen=True)
class Layout:
    """Derived positions in the device frame (mm). Building one checks that the hardware fits."""

    params: HubParameters
    side: float = field(init=False)
    # The side rules that fail one step below `side`: what the side is driven by.
    side_drivers: tuple[str, ...] = field(init=False)

    def __post_init__(self) -> None:
        step = SIDE_STEP
        first = ceil((self.params.board.overall_length + 2 * self.params.case.shell_wall) / step)
        drivers: tuple[str, ...] = ()
        for count in range(first, int(MAXIMUM_SIDE / step) + 1):
            object.__setattr__(self, "side", count * step)
            failing = tuple(name for name, holds in self._side_rules().items() if not holds)
            if not failing:
                break
            drivers = failing
        else:
            raise ValueError(
                f"no side up to {MAXIMUM_SIDE} mm holds the hardware: {', '.join(drivers)}"
            )
        object.__setattr__(self, "side_drivers", drivers)
        for fits, message in self._fit_rules():
            if not fits:
                raise ValueError(message)

    # ---- shell -------------------------------------------------------------------------

    @property
    def inner_half(self) -> float:
        """From the centre to the inner face of each wall, above the seat of the base."""
        return self.side / 2 - self.params.case.shell_wall

    @property
    def outer_radius(self) -> float:
        return self.params.case.corner_ratio * self.side

    @property
    def inner_radius(self) -> float:
        return self.outer_radius - self.params.case.shell_wall

    @property
    def flat_half(self) -> float:
        """Half the length of the flat part of each wall, between its two rounded corners."""
        return self.side / 2 - self.outer_radius

    @property
    def base_top_z(self) -> float:
        """Inner face of the base plate and height of its seat in the shell wall."""
        return self.params.base.thickness

    @property
    def roof_inner_z(self) -> float:
        board, gap = self.params.board, self.params.manufacturing.board_gap
        return self.pin_face_z + board.pin_length_below_pcb.value + gap

    @property
    def height(self) -> float:
        return self.roof_inner_z + self.params.case.roof

    # ---- board -------------------------------------------------------------------------

    @property
    def tallest_component(self) -> float:
        board = self.params.board
        return max(
            board.component_height.value,
            board.usb_socket_height.value,
            board.module_height.value,
            board.antenna_plug_height.value,
        )

    @property
    def component_face_z(self) -> float:
        """Component face of the PCB; it looks down, the tallest part board_gap above the base."""
        return self.base_top_z + self.params.manufacturing.board_gap + self.tallest_component

    @property
    def pin_face_z(self) -> float:
        return self.component_face_z + self.params.board.pcb_thickness.value

    @property
    def board_half_width(self) -> float:
        """Half the width of the board across its PCB or its header strips, whichever is wider."""
        board = self.params.board
        across_strips = board.header_row_spacing.value + board.header_pitch.value
        return max(board.pcb_width.value, across_strips) / 2

    @property
    def board_x(self) -> float:
        """Centre line of the board: shifted so the axis of the served socket is at X = 0.

        The board lies component face down, so its own X axis points to -X.
        """
        return SOCKET_SIDES[self.params.case.port_socket] * self.params.board.usb_socket_pitch / 2

    @property
    def pcb_back_y(self) -> float:
        """USB-end PCB edge: PCB and socket mouths keep board_gap from the back wall."""
        overhang = max(self.params.board.usb_overhang.value, 0.0)
        return self.inner_half - self.params.manufacturing.board_gap - overhang

    @property
    def pcb_front_y(self) -> float:
        return self.pcb_back_y - self.params.board.pcb_length.value

    @property
    def board_front_y(self) -> float:
        """Front end of the board: the module end or the crimp of the antenna plug."""
        board = self.params.board
        return self.pcb_back_y - max(board.overall_length, self._antenna_plug_end)

    @property
    def _antenna_plug_end(self) -> float:
        """Crimp end of the antenna plug, measured along the board from the USB-end PCB edge."""
        board = self.params.board
        return (
            board.pcb_length.value
            - board.antenna_plug_from_end.value
            + board.antenna_plug_length.value
        )

    @property
    def board_origin(self) -> Point3:
        """Middle of the USB-end PCB edge on the component face (datum of the board solid)."""
        return (self.board_x, self.pcb_back_y, self.component_face_z)

    @property
    def stop_z(self) -> float:
        """Lower end of the rails and of the front stop: board_gap above the module end."""
        return self.component_face_z + self.params.manufacturing.board_gap

    # ---- USB plug and port -------------------------------------------------------------

    @property
    def plug_origin(self) -> Point3:
        """Middle of the mouth of the served socket (datum of the plug solid).

        A socket that sits back from the PCB edge by more than the plug's mouth gap
        cannot take the plug fully: the plug body stops at the PCB edge.
        """
        board = self.params.board
        seated = max(board.usb_overhang.value, -self.params.usb_plug.mouth_gap.value)
        axis_z = self.component_face_z - board.usb_socket_axis_height.value
        return (0.0, self.pcb_back_y + seated, axis_z)

    @property
    def plug_body_y(self) -> float:
        """Face of the plug body that looks at the socket."""
        return self.plug_origin[1] + self.params.usb_plug.mouth_gap.value

    @property
    def plug_bottom_z(self) -> float:
        return self.plug_origin[2] - self.params.usb_plug.body_thickness.value / 2

    @property
    def port_half_width(self) -> float:
        return self.params.usb_plug.body_width.value / 2 + self.params.case.port_margin

    @property
    def port_top_z(self) -> float:
        plug_top = self.plug_origin[2] + self.params.usb_plug.body_thickness.value / 2
        return plug_top + self.params.case.port_margin

    @property
    def base_notch_y(self) -> float:
        """The base ends here below the plug body: port_margin before its face."""
        return self.plug_body_y - self.params.case.port_margin

    # ---- antenna -----------------------------------------------------------------------

    @property
    def cable_exit(self) -> Point2:
        """Where the cable leaves the crimp of the antenna plug, heading for the front wall."""
        board = self.params.board
        from_center_line = board.pcb_width.value / 2 - board.antenna_plug_from_left_edge.value
        return (self.board_x - from_center_line, self.pcb_back_y - self._antenna_plug_end)

    @property
    def cable_z(self) -> float:
        """Plane of the cable: the middle of the plug's mated height on the module."""
        board = self.params.board
        below_face = (board.module_pcb_thickness.value + board.antenna_plug_height.value) / 2
        return self.component_face_z - below_face

    @property
    def _cradle_wall(self) -> float:
        """From the antenna axis to the back face of a cradle."""
        case = self.params.case
        return self.params.antenna.sleeve_diameter.value / 2 + case.antenna_gap + case.rib

    @property
    def _cable_reach(self) -> float:
        """From the centre line of the cable to where a printed part may begin."""
        return self.params.antenna.cable_diameter.value / 2 + self.params.case.antenna_gap

    @property
    def antenna_y(self) -> float:
        """Antenna axis: the cradles clear the board end and the cable turn at the plug."""
        radius = self.params.antenna.cable_bend_radius.value
        behind_board = self.board_front_y - self.params.manufacturing.board_gap
        behind_cable_turn = self.cable_exit[1] - radius - self._cable_reach
        return min(behind_board, behind_cable_turn) - self._cradle_wall

    @property
    def antenna_z(self) -> float:
        """Antenna axis: the sleeve lies antenna_gap above the base, which closes the cradles."""
        sleeve_radius = self.params.antenna.sleeve_diameter.value / 2
        return self.base_top_z + self.params.case.antenna_gap + sleeve_radius

    @cached_property
    def cable_route(self) -> CableRoute:
        """The route that spends the whole cable with the loop as close to the board as it goes.

        The cable leaves the plug toward the front, turns back beside the board,
        runs to the back, turns again and comes forward along the side wall into
        the sleeve. A larger return angle brings the loop nearer to the board and
        uses more cable. What is left after the largest angle goes into the two legs.
        """
        antenna, case = self.params.antenna, self.params.case
        radius = antenna.cable_bend_radius.value
        lead = case.rib + 2 * case.antenna_gap
        rise = self.cable_exit[1] - self.antenna_y - radius
        shortest = lead + rise + 2.5 * pi * radius
        spare = antenna.cable_length.value - shortest
        if spare < 0:
            raise ValueError(
                f"cable_length is {-spare:.1f} mm too short to reach the antenna plug "
                "at cable_bend_radius"
            )
        beside_board = self.board_x - self.board_half_width - self._cable_reach
        from_board_leg = (self.cable_exit[0] - beside_board) / (2 * radius)
        if not 0 <= from_board_leg <= 1:
            raise ValueError(
                "the antenna plug is too far from the long PCB edge: the cable cannot "
                "turn back beside the board at cable_bend_radius"
            )
        angle = _largest_angle(acos(from_board_leg), spare / (2 * radius))
        board_leg = spare / 2 - radius * (angle + sin(angle))
        wall_leg = board_leg + rise + 2 * radius * sin(angle)
        return CableRoute(
            radius, lead, wall_leg, board_leg, angle, drop=self.antenna_z - self.cable_z
        )

    @property
    def antenna_origin(self) -> Point3:
        """Feed end of the sleeve on the antenna axis (datum of the antenna solid)."""
        route = self.cable_route
        beside_wall = self.cable_exit[0] - 2 * route.radius * (1 + cos(route.return_angle_rad))
        return (beside_wall + route.radius + route.lead, self.antenna_y, self.antenna_z)

    @property
    def sleeve_end_x(self) -> float:
        """Shoulder of the sleeve, where the bare tip begins."""
        return self.antenna_origin[0] + self.params.antenna.sleeve_length.value

    @property
    def cable_points(self) -> list[Point2]:
        """Points along the centre line of the cable, seen from above."""
        x, y, _ = self.antenna_origin
        return [
            (x + along, y + across)
            for along, across in self.cable_route.plan_points(CABLE_SAMPLE_SPACING)
        ]

    # ---- lid screws --------------------------------------------------------------------

    @property
    def m2_cone_depth(self) -> float:
        return self.params.base.cone_depth()

    @property
    def m2_head_top_z(self) -> float:
        """Top of a seated M2 head. Above the table, so the puck still sits flat."""
        return self.m2_cone_depth - M2_HEAD_HEIGHT

    @property
    def m2_tip_z(self) -> float:
        return self.m2_head_top_z + self.params.base.m2_length

    @property
    def m2_boss_z(self) -> float:
        """Face of a screw boss: one printed gap above the plate."""
        return self.base_top_z + self.params.manufacturing.printed_part_gap

    @property
    def m2_pilot_end_z(self) -> float:
        """Blind hole ends one pitch past the screw tip."""
        return self.m2_tip_z + M2_PITCH

    @property
    def m2_engagement(self) -> float:
        """How far the screw tip reaches past the face of the boss."""
        return self.m2_tip_z - self.m2_boss_z

    @property
    def lid_screw_places(self) -> tuple[Point2, ...]:
        """Four M2 sites. Not cached: the side search changes `side` on this same object.

        The cable owns the front-left corner, so that corner has no screw.
        """
        sites = self._screw_sites()
        if sites is None:
            raise ValueError(
                "no room for an M2 screw: the wall, the antenna or a keyhole is in the way"
            )
        return sites

    def _screw_sites(self) -> tuple[Point2, Point2, Point2, Point2] | None:
        back_left = self._walk_arc(-1, 1)
        back_right = self._walk_arc(1, 1)
        front_right = self._walk_arc(1, -1)
        left = self._walk_left()
        if back_left is None or back_right is None or front_right is None or left is None:
            return None
        return (back_left, back_right, front_right, left)

    def _wall_inset(self) -> float:
        """Boss centre inside the inner wall when the boss stands a printed gap off it.

        A deeper bite does not leave room for the countersink mouth inside the chamfered edge.
        """
        return self.params.base.m2_boss / 2 + self.params.manufacturing.printed_part_gap

    def _walk_arc(self, sx: int, sy: int) -> Point2 | None:
        """From the corner bisector toward the vertical wall, until the site is clear."""
        radius = self.inner_radius - self._wall_inset()
        if radius <= 0:
            return None
        turn = 0.0
        for _ in range(WALK_LIMIT + 1):
            site = self._arc_point(sx, sy, turn)
            if self._screw_site_clear(site):
                return site
            turn += WALK_STEP / radius
        return None

    def _arc_point(self, sx: int, sy: int, turn: float) -> Point2:
        """On the inner arc. `turn` (radians) leaves the bisector toward the vertical wall."""
        step = (self.inner_radius - self._wall_inset()) / sqrt(2)
        # Positive turn rotates toward the vertical wall: clockwise in +Y, counter-clockwise in -Y.
        angle = -sy * turn
        cos_a, sin_a = cos(angle), sin(angle)
        bx, by = sx * step, sy * step
        rx = bx * cos_a - by * sin_a
        ry = bx * sin_a + by * cos_a
        center = self._corner_center
        return (sx * center + rx, sy * center + ry)

    def _walk_left(self) -> Point2 | None:
        """On the -X wall, one gap off it, just behind the cable. Walks toward the back."""
        boss_r = self.params.base.m2_boss / 2
        gap = self.params.manufacturing.printed_part_gap
        x = -(self.inner_half - boss_r - gap)
        y = max(point[1] for point in self.cable_points) + self._cable_reach + boss_r + SITE_MARGIN
        return self._walk((x, y), (0.0, WALK_STEP))

    def _walk(self, start: Point2, step: Point2) -> Point2 | None:
        x, y = start
        for _ in range(WALK_LIMIT + 1):
            if self._screw_site_clear((x, y)):
                return (x, y)
            x += step[0]
            y += step[1]
        return None

    def _screw_site_clear(self, point: Point2) -> bool:
        return (
            self._hole_in_case(point)
            and self._pocket_in_plate(point)
            and self._boss_meets_wall(point)
            and self._clear_of_antenna(point)
            and self._clear_of_board(point)
            and self._clear_of_keyholes(point)
        )

    def _hole_in_case(self, point: Point2) -> bool:
        """The pilot stays minimum_wall inside the outer surface."""
        clearance = self.params.base.m2_pilot / 2 + self.params.manufacturing.minimum_wall
        return self._inside_rounded(point, clearance, self.side / 2, self.outer_radius)

    def _pocket_in_plate(self, point: Point2) -> bool:
        """The countersink mouth stays inside the chamfered bed edge of the plate."""
        base, case = self.params.base, self.params.case
        inset = base.seat_width - self.params.manufacturing.printed_part_gap
        clearance = base.m2_pocket / 2 + case.bed_chamfer
        return self._inside_rounded(
            point, clearance, self.inner_half + inset, self.inner_radius + inset
        )

    def _boss_meets_wall(self, point: Point2) -> bool:
        """Stands a printed gap off the wall, or bites it. A sliver between does neither."""
        gap = self._inner_surface_distance(point) - self.params.base.m2_boss / 2
        return gap >= self.params.manufacturing.printed_part_gap or gap <= -BOSS_BITE

    def _inner_surface_distance(self, point: Point2) -> float:
        """How far the point sits inside the inner wall. Negative when it is outside."""
        x, y = abs(point[0]), abs(point[1])
        if min(x, y) > self._corner_center:
            return self.inner_radius - hypot(x - self._corner_center, y - self._corner_center)
        return self.inner_half - max(x, y)

    def _clear_of_antenna(self, point: Point2) -> bool:
        boss_r = self.params.base.m2_boss / 2
        antenna, case = self.params.antenna, self.params.case
        sleeve_r = antenna.sleeve_diameter.value / 2
        cable_r = antenna.cable_diameter.value / 2
        extra = case.antenna_gap + boss_r + SITE_MARGIN
        origin_x, origin_y, _ = self.antenna_origin
        sleeve_end = self.sleeve_end_x
        tip_end = sleeve_end + antenna.tip_length.value
        spans = (
            ((origin_x, origin_y), (sleeve_end, origin_y), sleeve_r),
            ((sleeve_end, origin_y), (tip_end, origin_y), cable_r),
        )
        if any(
            _segment_distance(point, start, end) < radius + extra for start, end, radius in spans
        ):
            return False
        # Samples are a step apart, so a point between two of them needs half a step of pad.
        sample = cable_r + CABLE_SAMPLE_SPACING / 2
        return all(
            hypot(point[0] - x, point[1] - y) >= sample + extra for x, y in self.cable_points
        )

    def _clear_of_board(self, point: Point2) -> bool:
        needed = self.params.base.m2_boss / 2 + self.params.manufacturing.board_gap
        return (
            _rect_distance(
                point,
                (self.board_x - self.board_half_width, self.board_x + self.board_half_width),
                (self.board_front_y, self.pcb_back_y),
            )
            >= needed
        )

    def _clear_of_keyholes(self, point: Point2) -> bool:
        if any(not isfinite(seat_y) for seat_y in self.keyhole_seat_ys):
            return False
        pad = self.params.manufacturing.printed_part_gap + self.params.base.m2_boss / 2
        half = self.keyhole_boss_half
        span_x = (self.keyhole_x - half, self.keyhole_x + half)
        for seat_y in self.keyhole_seat_ys:
            span_y = (seat_y - half, seat_y + self.params.base.keyhole_travel + half)
            if _rect_distance(point, span_x, span_y) < pad:
                return False
        return True

    # ---- keyholes ----------------------------------------------------------------------

    @property
    def keyhole_pocket_half(self) -> float:
        return self.params.base.keyhole_head / 2 + KEYHOLE_EASE

    @property
    def keyhole_boss_half(self) -> float:
        return self.keyhole_pocket_half + self.params.case.rib

    @property
    def _keyhole_x_span(self) -> tuple[float, float]:
        """Where the keyhole centre line may lie: between the +X rail and the inner wall."""
        gap = self.params.manufacturing.printed_part_gap
        rail_outer = (
            self.board_x
            + self.board_half_width
            + self.params.manufacturing.board_gap
            + self.params.case.rib
        )
        reach = self.keyhole_boss_half + gap
        return (rail_outer + reach, self.inner_half - gap - self.keyhole_boss_half)

    @property
    def keyhole_x(self) -> float:
        lowest, highest = self._keyhole_x_span
        return (lowest + highest) / 2

    @property
    def keyhole_seat_ys(self) -> tuple[float, float]:
        """Where the two wall screws rest, front first: as far apart as the case allows.

        The front screw keeps keyhole_antenna_clearance from the antenna. The back
        pocket ends one printed gap before the back wall or its rounded corner.
        """
        base, case = self.params.base, self.params.case
        sleeve_radius = self.params.antenna.sleeve_diameter.value / 2
        front = (
            self.antenna_y + sleeve_radius + case.keyhole_antenna_clearance + base.keyhole_head / 2
        )
        gap = self.params.manufacturing.printed_part_gap
        into_corner = max(self.keyhole_x + self.keyhole_boss_half - self._corner_center, 0.0)
        clear_radius = self.inner_radius - gap
        if into_corner >= clear_radius:
            return (front, -inf)
        boss_back = self._corner_center + sqrt(clear_radius**2 - into_corner**2)
        return (front, boss_back - self.keyhole_boss_half - base.keyhole_travel)

    @property
    def keyhole_spacing(self) -> float:
        front, back = self.keyhole_seat_ys
        return back - front

    # ---- side rules --------------------------------------------------------------------

    @property
    def _corner_center(self) -> float:
        """Distance of each inner corner centre from the middle, along X and along Y."""
        return self.inner_half - self.inner_radius

    def _inside(self, point: Point2, clearance: float) -> bool:
        """Whether a circle of radius `clearance` around the point lies inside the walls."""
        return self._inside_rounded(point, clearance, self.inner_half, self.inner_radius)

    def _inside_rounded(self, point: Point2, clearance: float, half: float, radius: float) -> bool:
        """Whether a circle around the point lies inside a rounded square."""
        x, y = abs(point[0]), abs(point[1])
        if max(x, y) > half - clearance:
            return False
        corner = half - radius
        if min(x, y) <= corner:
            return True
        return hypot(x - corner, y - corner) <= radius - clearance

    def _side_rules(self) -> dict[str, bool]:
        """Whether the current side holds the hardware, by the names of SIDE_RULES."""
        params = self.params
        case, base, antenna = params.case, params.base, params.antenna
        board_gap = params.manufacturing.board_gap
        if self.inner_radius <= 0:
            return dict.fromkeys(SIDE_RULES, False)
        board_reach = self.board_half_width + board_gap
        board_corners = [(self.board_x + side * board_reach, self.pcb_back_y) for side in (-1, 1)]
        x, y, _ = self.antenna_origin
        sleeve_radius, cable_radius = (
            antenna.sleeve_diameter.value / 2,
            antenna.cable_diameter.value / 2,
        )
        tip_end = self.sleeve_end_x + antenna.tip_length.value
        antenna_corners = [(x, y - sleeve_radius), (tip_end, y - cable_radius)]
        cable_clearance = self._cable_reach + CABLE_SAMPLE_SLACK
        lowest_x, highest_x = self._keyhole_x_span
        boss_length = base.keyhole_travel + 2 * self.keyhole_boss_half
        return {
            "lane": y - case.antenna_offset >= -self.inner_half,
            "board": all(self._inside(corner, board_gap) for corner in board_corners)
            and abs(self.board_x) + board_reach + case.rib <= self.inner_half,
            "antenna": all(self._inside(corner, case.antenna_gap) for corner in antenna_corners),
            "cable": all(self._inside(point, cable_clearance) for point in self.cable_points),
            "keyholes": lowest_x <= highest_x and self.keyhole_spacing >= boss_length + case.rib,
            "screws": self._screw_sites() is not None,
        }

    # ---- fit rules ---------------------------------------------------------------------

    def _fit_rules(self) -> list[tuple[bool, str]]:
        params = self.params
        board, antenna, case = params.board, params.antenna, params.case
        cable_radius = antenna.cable_diameter.value / 2
        rail_from_axis = (
            self.board_half_width - board.usb_socket_pitch / 2 + params.manufacturing.board_gap
        )
        return [
            (
                board.antenna_plug_from_left_edge.value <= board.pcb_width.value / 2,
                "the antenna plug lies on the +X half of the board: the cable loop and "
                "the keyholes would have to change sides, which this layout does not do",
            ),
            (
                abs(self.cable_route.drop) <= antenna.sleeve_diameter.value / 2 - cable_radius,
                "the antenna cable would leave the sleeve outside its end face: "
                "the plug height and the sleeve diameter do not go together",
            ),
            (
                self.cable_z - cable_radius >= self.base_top_z + case.antenna_gap,
                "the antenna cable would lie on the base: raise the base clearance",
            ),
            (
                self.plug_bottom_z >= case.table_clearance,
                f"the USB plug body is {self.plug_bottom_z:.2f} mm above the table, "
                "less than table_clearance: raise base.thickness",
            ),
            (
                self.port_half_width <= rail_from_axis,
                "the port notch is wider than the gap to the board rail",
            ),
            (
                self.port_half_width + case.rib <= self.flat_half,
                "the port notch reaches a rounded corner of the back wall",
            ),
            (
                self.m2_head_top_z > 0 and self.m2_pilot_end_z < self.roof_inner_z,
                "M2 screw: the head is proud of the table or the pilot meets the roof. "
                "Change base.thickness or m2_length",
            ),
            (
                self.m2_engagement >= 2 * M2_MAJOR,
                "M2 screw reaches less than two diameters into the lid: lengthen m2_length",
            ),
        ]


def _segment_distance(point: Point2, start: Point2, end: Point2) -> float:
    dx, dy = end[0] - start[0], end[1] - start[1]
    length_sq = dx * dx + dy * dy
    if length_sq == 0:
        return hypot(point[0] - start[0], point[1] - start[1])
    along = ((point[0] - start[0]) * dx + (point[1] - start[1]) * dy) / length_sq
    along = min(1.0, max(0.0, along))
    nearest_x = start[0] + along * dx
    nearest_y = start[1] + along * dy
    return hypot(point[0] - nearest_x, point[1] - nearest_y)


def _rect_distance(
    point: Point2, x_span: tuple[float, float], y_span: tuple[float, float]
) -> float:
    """Distance to a rectangle. Negative when the point is inside."""
    dx = max(x_span[0] - point[0], 0.0, point[0] - x_span[1])
    dy = max(y_span[0] - point[1], 0.0, point[1] - y_span[1])
    if dx == 0 and dy == 0:
        inset = min(
            point[0] - x_span[0],
            x_span[1] - point[0],
            point[1] - y_span[0],
            y_span[1] - point[1],
        )
        return -inset
    return hypot(dx, dy)


def _largest_angle(limit: float, budget: float) -> float:
    """Largest angle a up to `limit` (radians) with a + sin(a) <= budget."""
    if limit + sin(limit) <= budget:
        return limit
    low, high = 0.0, limit
    # a + sin(a) rises with a, so halving the interval closes in on the root.
    for _ in range(_BISECTION_STEPS):
        middle = (low + high) / 2
        if middle + sin(middle) <= budget:
            low = middle
        else:
            high = middle
    return low
