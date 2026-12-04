"""Solid helpers shared by the reference solids and the printed parts."""

from collections.abc import Sequence
from typing import Literal

from build123d import Box, Cylinder, Part, Plane, Polygon, Pos, RectangleRounded, Sketch, extrude

from .layout import Point2

type Span = tuple[float, float]
type Axis3 = Literal["X", "Y", "Z"]

# Sketch frame for each extrusion axis: (x_dir, z_dir). Sketch coordinates map to
# (y, z) for an X extrusion, (x, z) for a Y extrusion and (x, y) for a Z extrusion.
_SKETCH_FRAMES: dict[Axis3, tuple[tuple[float, float, float], tuple[float, float, float]]] = {
    "X": ((0, 1, 0), (1, 0, 0)),
    "Y": ((1, 0, 0), (0, -1, 0)),
    "Z": ((1, 0, 0), (0, 0, 1)),
}

# Features reach this far into the wall they stand on, so a fuse never meets a bare contact face.
OVERLAP = 0.5
# Cutting tools reach this far past the material they remove, so no cut ends on a face.
OVERCUT = 1.0


def box(x: Span, y: Span, z: Span) -> Part:
    center = [(low + high) / 2 for low, high in (x, y, z)]
    return Pos(*center) * Box(x[1] - x[0], y[1] - y[0], z[1] - z[0])


def upright_cylinder(x: float, y: float, radius: float, z: Span) -> Part:
    """Cylinder on the vertical line through (x, y), over `z`."""
    low, high = z
    return Pos(x, y, (low + high) / 2) * Cylinder(radius, high - low)


def centered(center: float, size: float) -> Span:
    return (center - size / 2, center + size / 2)


def span_between(one_end: float, other_end: float) -> Span:
    """The two ends in order, low first."""
    return (min(one_end, other_end), max(one_end, other_end))


def extruded(axis: Axis3, sketch: Sketch, span: Span) -> Part:
    """Flat sketch extruded along one device axis over `span`.

    Sketch coordinates are (y, z) for X, (x, z) for Y and (x, y) for Z.
    """
    x_dir, z_dir = _SKETCH_FRAMES[axis]
    # The Y frame looks along -Y, so its sketch starts at the far end of the span.
    start = span[1] if axis == "Y" else span[0]
    origin = tuple(start * abs(component) for component in z_dir)
    plane = Plane(origin=origin, x_dir=x_dir, z_dir=z_dir)
    return extrude(plane * sketch, amount=span[1] - span[0], dir=z_dir)


def prism(axis: Axis3, points: Sequence[Point2], span: Span) -> Part:
    """Polygon extruded along one device axis over `span`; point order as in `extruded`."""
    return extruded(axis, Polygon(*points, align=None), span)


def rounded_slab(half: float, radius: float, z: Span) -> Part:
    """Square with rounded corners, centred on the Z axis, reaching `half` each way, over `z`."""
    return extruded("Z", RectangleRounded(2 * half, 2 * half, radius), z)


def fuse(label: str, solids: Sequence[Part]) -> Part:
    fused = solids[0] + list(solids[1:])
    fused.label = label
    return fused
