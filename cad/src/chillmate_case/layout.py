"""Where everything sits: positions derived from the parameters, never stored twice.

Device frame: origin in the middle of the footprint on the plane the device
stands on, +X right as seen from the front, +Y front to back, +Z up. The back
wall carries the port. The side of the square footprint is derived: the layout
takes the smallest side for which every side rule holds.
"""

from dataclasses import dataclass, field
from functools import cached_property
from math import acos, ceil, cos, hypot, inf, pi, sin, sqrt

from .parameters import SOCKET_SIDES, HubParameters

type Point2 = tuple[float, float]
type Point3 = tuple[float, float, float]

# Flat length of a hook barb and of its catch between their two 45 degree flanks.
BARB_CREST = 0.6
# Each catch is this much longer than its hook at both ends.
CATCH_MARGIN = 1.0
# The head pocket is this much wider than the entry hole, so the two never meet at a tangent.
KEYHOLE_EASE = 0.6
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
    "hooks": "hooks and catches on the flat part of the side walls",
}


@dataclass(frozen=True)
class CableRoute:
    """Flat path of the antenna cable from the sleeve to the plug, every bend at `radius`.

    Seen from above, starting at the feed end of the sleeve and heading away from
    it: `lead` straight on, a quarter turn to the right, `wall_leg` toward the
    back, a half turn to the right, `board_leg` toward the front, `return_angle`
    (radians) more to the right, then a left turn of half a circle plus
    `return_angle` that ends on the antenna plug. The path lies `drop` below the
    sleeve axis.
    """

    radius: float
    lead: float
    wall_leg: float
    board_leg: float
    return_angle: float
    drop: float

    @property
    def moves(self) -> tuple[tuple[float, float], ...]:
        """Each move: a straight length, then a turn in radians (positive to the left)."""
        return (
            (self.lead, -pi / 2),
            (self.wall_leg, -pi),
            (self.board_leg, -self.return_angle),
            (0.0, pi + self.return_angle),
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
        beside_wall = self.cable_exit[0] - 2 * route.radius * (1 + cos(route.return_angle))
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

    # ---- hooks and catches -------------------------------------------------------------

    @property
    def barb_height(self) -> float:
        return self.params.base.hook_undercut + self.params.manufacturing.printed_part_gap

    @property
    def hook_face_x(self) -> float:
        """Outer face of a hook arm on the +X side: one printed gap inside the catch crest."""
        return self.inner_half - self.barb_height - self.params.manufacturing.printed_part_gap

    @property
    def hook_inner_x(self) -> float:
        """Where the root gusset of a hook on the +X side ends."""
        base = self.params.base
        return self.hook_face_x - base.hook_thickness - base.hook_root_gusset

    @property
    def hook_tip_z(self) -> float:
        return self.roof_inner_z - self.params.base.hook_tip_gap

    @property
    def hook_length(self) -> float:
        return self.hook_tip_z - self.base_top_z

    @property
    def barb_end_z(self) -> float:
        """Lower end of the barb, where its rear flank meets the arm."""
        return self.hook_tip_z - 2 * self.barb_height - BARB_CREST

    @property
    def catch_z(self) -> float:
        """Upper end of the catch crest: one printed gap between its flank and the barb's."""
        return self.barb_end_z - self.params.manufacturing.printed_part_gap * (sqrt(2) - 1)

    @property
    def hook_strain(self) -> float:
        """Peak strain at the root of a hook while its barb passes the catch (beam formula).

        Worst case: the base sits off centre by the printed gap, so one side bends
        by the whole barb. The lever runs from the top of the root gusset to the
        near end of the barb crest.
        """
        base = self.params.base
        lever = self.hook_length - base.hook_root_gusset - self.barb_height - BARB_CREST
        if lever <= 0:
            # A hook no longer than its gusset and barb cannot bend at all.
            return inf
        return 1.5 * self.barb_height * base.hook_thickness / lever**2

    @property
    def hook_y(self) -> float:
        """How far from the middle the hooks stand: at the ends of the flat part of a wall."""
        return self.flat_half - self.params.base.hook_width / 2 - CATCH_MARGIN

    @property
    def hook_places(self) -> tuple[tuple[int, float], ...]:
        """Wall (+1 for +X, -1 for -X) and Y of each hook.

        The antenna cable lies along the front half of the -X wall, so that wall
        carries one hook only.
        """
        return ((1, -self.hook_y), (1, self.hook_y), (-1, self.hook_y))

    # ---- keyholes ----------------------------------------------------------------------

    @property
    def keyhole_pocket_half(self) -> float:
        return self.params.base.keyhole_head / 2 + KEYHOLE_EASE

    @property
    def keyhole_boss_half(self) -> float:
        return self.keyhole_pocket_half + self.params.case.rib

    @property
    def _keyhole_x_span(self) -> tuple[float, float]:
        """Where the keyhole centre line may lie: between the +X rail and the +X hooks."""
        gap = self.params.manufacturing.printed_part_gap
        rail_outer = (
            self.board_x
            + self.board_half_width
            + self.params.manufacturing.board_gap
            + self.params.case.rib
        )
        reach = self.keyhole_boss_half + gap
        return (rail_outer + reach, self.hook_inner_x - reach)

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
        x, y = abs(point[0]), abs(point[1])
        if max(x, y) > self.inner_half - clearance:
            return False
        if min(x, y) <= self._corner_center:
            return True
        from_center = hypot(x - self._corner_center, y - self._corner_center)
        return from_center <= self.inner_radius - clearance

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
            "cable": all(
                self._inside(point, cable_clearance) and not self._at_cable_side_hook(point)
                for point in self.cable_points
            ),
            "keyholes": lowest_x <= highest_x and self.keyhole_spacing >= boss_length + case.rib,
            "hooks": self.hook_y >= base.hook_width / 2 + CATCH_MARGIN + case.rib,
        }

    def _at_cable_side_hook(self, point: Point2) -> bool:
        """Whether a cable point lies where the hook on the -X wall stands."""
        beside_hook = -self.hook_inner_x + self._cable_reach
        along_wall = self.params.base.hook_width / 2 + CATCH_MARGIN + self._cable_reach
        return point[0] < beside_hook and abs(point[1] - self.hook_y) < along_wall

    # ---- fit rules ---------------------------------------------------------------------

    def _fit_rules(self) -> list[tuple[bool, str]]:
        params = self.params
        board, antenna, case = params.board, params.antenna, params.case
        strain_limit = params.manufacturing.maximum_snap_strain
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
                self.hook_strain <= strain_limit,
                f"hook strain {self.hook_strain:.4f} exceeds maximum_snap_strain: "
                "reduce hook_undercut, hook_tip_gap or hook_root_gusset",
            ),
        ]


def _largest_angle(limit: float, budget: float) -> float:
    """Largest angle a up to `limit` (radians) with a + sin(a) <= budget."""
    if limit + sin(limit) <= budget:
        return limit
    low, high = 0.0, limit
    # a + sin(a) rises with a, so halving the interval closes in on the root.
    for _ in range(60):
        middle = (low + high) / 2
        if middle + sin(middle) <= budget:
            low = middle
        else:
            high = middle
    return low
