"""Reference solids of the hardware the case is built around. Never exported for printing.

Each builder documents the datum at its origin and what it leaves out. The
antenna and the USB plug use frames parallel to the device frame (+X right as
seen from the front, +Y front to back, +Z up). The board keeps the frame of its
drawing; the assembly turns it component face down.
"""

from math import degrees

from build123d import (
    Align,
    Circle,
    Cylinder,
    Edge,
    JernArc,
    Line,
    Part,
    Plane,
    Pos,
    Rot,
    Vector,
    Wire,
    sweep,
)

from ._shapes import OVERCUT, box, centered, fuse
from .layout import CableRoute
from .parameters import AntennaParameters, BoardParameters, UsbPlugParameters

_FROM_ONE_END = (Align.CENTER, Align.CENTER, Align.MIN)
# Turns a cylinder that rises along Z so that it runs along +X or along +Y.
_ALONG_X = Rot(0, 90, 0)
_ALONG_Y = Rot(-90, 0, 0)
# Length of USB cable drawn behind the strain relief. It lies outside the case.
USB_CABLE_STUB = 15.0
# A straight stretch of the antenna cable shorter than this is left out of the path.
_SHORTEST_EDGE = 1e-6


def build_board(board: BoardParameters) -> Part:
    """Board in its own frame; the assembly lays it component face down, USB end to the back.

    Datum: origin in the middle of the USB-end PCB edge, on the component face.
    X runs across the board, Y through it (parts at +Y, header pins at -Y), Z
    along it from the USB end to the module end. X is mirrored against a drawing
    of the component face: the native "USB" socket sits at +X, the UART "COM"
    socket at -X.

    Envelopes, not detail: each header row is one slab one pitch wide that holds
    the plastic strip and all pins. Everything else on the component face is one
    slab component_height tall over the whole PCB. The module is a block up to
    the PCB edge plus its thin overhanging end. The antenna plug is a box with
    the cable leaving toward +Z. A plug on the module sits on bare module PCB
    outside the shield can, so across the module, from the back of the plug to
    the PCB edge, the board is only that PCB: no can and no slab in the cable's way.
    """
    envelope = fuse("board", [*_pcb_with_headers(board), *_usb_sockets(board), *_module(board)])
    lane = _socket_lane(board)
    if lane is not None:
        envelope -= lane
    return fuse("board", [envelope, _antenna_plug(board)])


def build_antenna(antenna: AntennaParameters, route: CableRoute) -> Part:
    """Sleeve dipole lying level, its cable routed to the antenna plug.

    Datum: origin at the feed end of the sleeve, on the antenna axis. Sleeve and
    tip run along +X. The cable leaves the feed end toward -X and follows
    `route` in a level plane `route.drop` below the axis (see layout.CableRoute).

    Simplified: the path is flat and made of straight lines and arcs of the bend
    radius. The cable leaves the sleeve below its centre instead of rising to
    it. The tip is drawn as thick as the cable, its real diameter is unknown.
    """
    cable = antenna.cable_diameter.value
    sleeve_length = antenna.sleeve_length.value
    sleeve = _ALONG_X * Cylinder(
        antenna.sleeve_diameter.value / 2, sleeve_length, align=_FROM_ONE_END
    )
    tip = Pos(sleeve_length, 0, 0) * (
        _ALONG_X * Cylinder(cable / 2, antenna.tip_length.value, align=_FROM_ONE_END)
    )
    return fuse("antenna", [sleeve, tip, _tube(_cable_path(route), cable)])


def build_usb_plug(plug: UsbPlugParameters) -> Part:
    """Straight USB-C cable end seated in a socket; it sticks out of the back wall.

    Datum: origin in the middle of the socket mouth. The plug runs along +Y,
    wide side along X, thin side along Z: body, strain relief, then a short
    piece of cable.

    Simplified: the strain relief is a cylinder as thick as the plug body. The
    metal tongue between the socket mouth and the plug body is not drawn. Only
    the plug body passes the case wall; relief and cable are drawn for scale.
    """
    thickness = plug.body_thickness.value
    body_start = plug.mouth_gap.value
    relief_start = body_start + plug.body_length.value
    cable_start = relief_start + plug.strain_relief_length.value
    body = box(
        centered(0, plug.body_width.value), (body_start, relief_start), centered(0, thickness)
    )
    relief = Pos(0, relief_start, 0) * (
        _ALONG_Y * Cylinder(thickness / 2, plug.strain_relief_length.value, align=_FROM_ONE_END)
    )
    cable = Pos(0, cable_start, 0) * (
        _ALONG_Y * Cylinder(plug.cable_diameter.value / 2, USB_CABLE_STUB, align=_FROM_ONE_END)
    )
    return fuse("usb_plug", [body, relief, cable])


def _pcb_with_headers(board: BoardParameters) -> list[Part]:
    length = board.pcb_length.value
    across = centered(0, board.pcb_width.value)
    pin_face = -board.pcb_thickness.value
    row_inset = board.header_end_pin_offset.value - board.header_pitch.value / 2
    rows = [
        box(
            centered(side * board.header_row_spacing.value / 2, board.header_pitch.value),
            (pin_face - board.pin_length_below_pcb.value, pin_face),
            (row_inset, length - row_inset),
        )
        for side in (-1, 1)
    ]
    pcb = box(across, (pin_face, 0), (0, length))
    components = box(across, (0, board.component_height.value), (0, length))
    return [pcb, components, *rows]


def _usb_sockets(board: BoardParameters) -> list[Part]:
    mouth = -board.usb_overhang.value
    return [
        box(
            centered(side * board.usb_socket_pitch / 2, board.usb_socket_width.value),
            (0, board.usb_socket_height.value),
            (mouth, mouth + board.usb_socket_depth.value),
        )
        for side in (-1, 1)
    ]


def _module(board: BoardParameters) -> list[Part]:
    across = centered(0, board.module_width.value)
    pcb_end = board.pcb_length.value
    module_start = board.overall_length - board.module_length.value
    blocks = [box(across, (0, board.module_height.value), (module_start, pcb_end))]
    if board.module_overhang.value > 0:
        overhang_top = board.module_pcb_thickness.value
        blocks.append(box(across, (0, overhang_top), (pcb_end, board.overall_length)))
    return blocks


def _socket_lane(board: BoardParameters) -> Part | None:
    """What to cut above the module PCB, across the module, from the plug back to the PCB edge.

    None if the plug is not on the module or starts past the PCB edge, where the
    module is thin already. The cut starts no nearer the USB end than the module.
    """
    pcb_end = board.pcb_length.value
    plug_back = pcb_end - board.antenna_plug_from_end.value - board.antenna_plug_width.value / 2
    start = max(plug_back, board.overall_length - board.module_length.value)
    if not board.antenna_plug_is_on_module or start >= pcb_end:
        return None
    top = max(board.component_height.value, board.module_height.value) + OVERCUT
    return box(
        centered(0, board.module_width.value),
        (board.module_pcb_thickness.value, top),
        (start, pcb_end + OVERCUT),
    )


def _antenna_plug(board: BoardParameters) -> Part:
    width = board.antenna_plug_width.value
    # The owner measures from the left edge of the component face; that edge is at +X here.
    center_x = board.pcb_width.value / 2 - board.antenna_plug_from_left_edge.value
    center_z = board.pcb_length.value - board.antenna_plug_from_end.value
    return box(
        centered(center_x, width),
        (0, board.antenna_plug_height.value),
        (center_z - width / 2, center_z + board.antenna_plug_length.value),
    )


def _cable_path(route: CableRoute) -> Wire:
    """The route as lines and arcs, from the feed end of the sleeve toward -X."""
    position, heading = Vector(0, 0), Vector(-1, 0)
    edges: list[Edge] = []
    for straight, turn in route.moves:
        if straight > _SHORTEST_EDGE:
            line = Line(position, position + heading * straight)
            edges.append(line)
            position = line @ 1
        arc = JernArc(position, heading, route.radius, degrees(turn))
        edges.append(arc)
        position, heading = arc @ 1, arc % 1
    return Pos(0, 0, -route.drop) * Wire(edges)


def _tube(path: Edge | Wire, diameter: float) -> Part:
    section = Plane(origin=path @ 0, z_dir=path % 0) * Circle(diameter / 2)
    return sweep(section, path=path)
