"""Places the printed parts and the reference solids in the device frame.

Device frame: +X right as seen from the front, +Y from front to back, +Z up,
Z = 0 on the plane the device stands on. The back wall carries the port.
"""

from copy import deepcopy
from dataclasses import dataclass

from build123d import Compound, Location, Part, Pos, Rot

from .base import build_base
from .layout import Layout, Point3
from .parameters import HubParameters
from .references import build_antenna, build_board, build_usb_plug
from .shell import build_shell

PRINTED_PARTS = ("shell", "base")
REFERENCE_SOLIDS = ("board", "antenna", "usb_plug")
# Turns the board from its own frame: component face down, USB end toward +Y. Its X axis
# then points to -X.
BOARD_FACE_DOWN = Rot(0, 180, 0) * Rot(90, 0, 0)
# Offsets of the exploded arrangement: the shell lifts off, the base drops away, the plug
# leaves to the back.
EXPLODED_OFFSETS: dict[str, Point3] = {
    "shell": (0, 0, 35),
    "board": (0, 0, 0),
    "antenna": (0, 0, -12),
    "base": (0, 0, -35),
    "usb_plug": (0, 30, 0),
}


@dataclass(frozen=True)
class Model:
    """Every solid of the device, placed in the device frame."""

    params: HubParameters
    layout: Layout
    printed: dict[str, Part]
    references: dict[str, Part]

    @property
    def solids(self) -> dict[str, Part]:
        return {**self.printed, **self.references}


def build_model(params: HubParameters) -> Model:
    place = Layout(params)
    printed = {
        "shell": _placed("shell", build_shell(params), Pos()),
        "base": _placed("base", build_base(params), Pos()),
    }
    references = {
        "board": _placed(
            "board", build_board(params.board), Pos(*place.board_origin) * BOARD_FACE_DOWN
        ),
        "antenna": _placed(
            "antenna",
            build_antenna(params.antenna, place.cable_route),
            Pos(*place.antenna_origin),
        ),
        "usb_plug": _placed("usb_plug", build_usb_plug(params.usb_plug), Pos(*place.plug_origin)),
    }
    return Model(params, place, printed, references)


def assembly(model: Model) -> Compound:
    return _compound("chillmate-hub", model.solids)


def exploded(model: Model) -> Compound:
    """The same solids pulled apart along the directions they are assembled in."""
    moved = {
        name: _placed(name, solid, Pos(*EXPLODED_OFFSETS[name]))
        for name, solid in model.solids.items()
    }
    return _compound("chillmate-hub-exploded", moved)


def _placed(label: str, solid: Part, location: Location) -> Part:
    placed = location * solid
    placed.label = label
    return placed


def _compound(label: str, solids: dict[str, Part]) -> Compound:
    # Deep copies: the STEP writer merges placements that share one shape.
    return Compound(children=[deepcopy(solid) for solid in solids.values()], label=label)
