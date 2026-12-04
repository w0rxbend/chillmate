"""Print orientation of each printed part: which face lies on the bed."""

from dataclasses import dataclass

from build123d import Part, Pos, Rot


@dataclass(frozen=True)
class PrintSetup:
    """How a part goes on the bed. `rotation_deg` (about X, Y, Z) turns the bed face down."""

    bed_face: str
    rotation_deg: tuple[float, float, float]


PRINT_SETUPS = {
    "shell": PrintSetup("roof; the shell lies upside down, open side up", (180, 0, 0)),
    "base": PrintSetup("outer face; countersunk M2 holes and keyhole pockets point up", (0, 0, 0)),
}


def print_oriented(name: str, part: Part) -> Part:
    """Copy of the part as it lies on the bed: bed face on Z = 0, centred in X and Y."""
    turned = Rot(*PRINT_SETUPS[name].rotation_deg) * part
    bounds = turned.bounding_box()
    on_bed = Pos(-bounds.center().X, -bounds.center().Y, -bounds.min.Z) * turned
    on_bed.label = name
    return on_bed
