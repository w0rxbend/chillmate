"""Preview images for the design review: line drawings, two sections and shaded pictures.

The line drawings are true to scale in millimetres. They show the device as it
stands on a shelf, with the USB cable in the native USB socket.
"""

from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

from build123d import Box, Color, Compound, Edge, ExportSVG, Face, Part, Plane, Pos, Unit, Vector

from .assembly import PRINTED_PARTS, Model, assembly, exploded
from .shading import WHITE, shaded_png
from .shading import Color as Shade

type Direction = tuple[float, float, float]

# Line drawings: direction toward the viewer and the direction that points up on paper.
VIEWS: dict[str, tuple[Direction, Direction]] = {
    "front": ((0, -1, 0), (0, 0, 1)),
    "back": ((0, 1, 0), (0, 0, 1)),
    "side": ((1, 0, 0), (0, 0, 1)),
    "top": ((0, 0, 1), (0, 1, 0)),
    "isometric": ((-0.62, -1, 0.42), (0, 0, 1)),
}
EXPLODED_VIEW: tuple[Direction, Direction] = ((1, 0.55, 0.4), (0, 0, 1))
# Shaded pictures: direction toward the viewer.
PICTURES: dict[str, Direction] = {"front": (-0.62, -1, 0.42), "back": (0.75, 1, 0.35)}
_CAMERA_DISTANCE = 1000.0
_LINE_WEIGHT = 0.25
_HARDWARE_SHADE: Shade = (0.5, 0.66, 0.86)
_CUT_FILL = {"printed": Color(0.8, 0.8, 0.8), "hardware": Color(*_HARDWARE_SHADE)}


def write_previews(model: Model, folder: Path) -> list[Path]:
    """Write every preview image into `folder` and return the files."""
    folder.mkdir(parents=True, exist_ok=True)
    device = assembly(model)
    written = []
    for name, view in VIEWS.items():
        written.append(_line_drawing(device, view, folder / f"view_{name}.svg"))
    written.append(_line_drawing(exploded(model), EXPLODED_VIEW, folder / "view_exploded.svg"))
    for name, section in _sections(model).items():
        written.append(_section_drawing(model, section, folder / f"section_{name}.svg"))
    closed = [(model.printed[name], WHITE) for name in PRINTED_PARTS]
    for name, eye in PICTURES.items():
        shaded_png(closed, folder / f"preview_{name}.png", eye)
        written.append(folder / f"preview_{name}.png")
    # Back plate off: the hardware in its place, as it looks before the case is closed.
    without_back = [(model.printed["body"], WHITE), (model.printed["stand"], WHITE)]
    without_back += [(solid, _HARDWARE_SHADE) for solid in model.references.values()]
    shaded_png(without_back, folder / "preview_open.png", PICTURES["back"])
    written.append(folder / "preview_open.png")
    return written


def _camera(shape: Compound, view: tuple[Direction, Direction]) -> tuple[Vector, Vector, Vector]:
    """Camera position, paper-up direction and the point looked at."""
    toward_viewer, up = view
    look_at = shape.bounding_box().center()
    return look_at + Vector(*toward_viewer).normalized() * _CAMERA_DISTANCE, Vector(*up), look_at


def _line_drawing(shape: Compound, view: tuple[Direction, Direction], path: Path) -> Path:
    """Visible edges only, hidden lines removed."""
    position, up, look_at = _camera(shape, view)
    visible, _hidden = shape.project_to_viewport(position, up, look_at)
    drawing = ExportSVG(unit=Unit.MM, margin=5, line_weight=_LINE_WEIGHT)
    drawing.add_layer("visible", line_weight=_LINE_WEIGHT)
    drawing.add_shape(_in_stable_order(visible), "visible")
    drawing.write(str(path))
    return path


def _in_stable_order[Drawn: Edge | Face](shapes: Sequence[Drawn]) -> list[Drawn]:
    """The projection hands out its edges in an order that changes from run to run."""
    return sorted(shapes, key=_place_on_paper)


def _place_on_paper(shape: Edge | Face) -> tuple[float, ...]:
    bounds = shape.bounding_box()
    return tuple(round(value, 6) for value in (*bounds.min, *bounds.max, *shape.center()))


@dataclass(frozen=True)
class Section:
    """A flat cut through `at`. The half toward `kept` is drawn, seen from the other side."""

    at: Vector
    kept: Direction


def _sections(model: Model) -> dict[str, Section]:
    """Middle: the half with the USB cable. Loop: antenna and stowed cable, seen from the front."""
    on_antenna_axis = Vector(*model.to_device(model.layout.antenna_origin))
    return {
        "middle": Section(Vector(0, 0, 0), (1, 0, 0)),
        "loop": Section(on_antenna_axis, (0, 1, 0)),
    }


def _section_drawing(model: Model, section: Section, path: Path) -> Path:
    """Cut faces filled, the kept half drawn behind them."""
    reach = assembly(model).bounding_box().diagonal
    into_kept = Vector(*section.kept)
    kept_side = Pos(section.at + into_kept * reach) * Box(2 * reach, 2 * reach, 2 * reach)
    halves = {name: solid & kept_side for name, solid in model.solids.items()}
    kept = Compound(children=[half for half in halves.values() if half.solids()])
    position, up, look_at = _camera(kept, (tuple(-into_kept), (0, 0, 1)))
    toward_viewer = (position - look_at).normalized()
    paper = Plane(origin=position, x_dir=up.cross(toward_viewer), z_dir=toward_viewer)
    visible, _hidden = kept.project_to_viewport(position, up, look_at)
    drawing = ExportSVG(unit=Unit.MM, margin=5, line_weight=_LINE_WEIGHT)
    for group, color in _CUT_FILL.items():
        drawing.add_layer(group, fill_color=color, line_weight=_LINE_WEIGHT)
    drawing.add_layer("visible", line_weight=_LINE_WEIGHT / 2)
    drawing.add_shape(_in_stable_order(visible), "visible")
    for name, half in halves.items():
        group = "printed" if name in PRINTED_PARTS else "hardware"
        drawing.add_shape(_in_stable_order(_on_paper(_cut_faces(half, section), paper)), group)
    drawing.write(str(path))
    return path


def _cut_faces(half: Part, section: Section) -> list[Face]:
    """Faces of a halved solid that lie in the cutting plane."""
    normal = Vector(*section.kept)
    return [
        face
        for face in half.faces()
        if abs((face.center() - section.at).dot(normal)) < 1e-6
        and abs(abs(face.normal_at().dot(normal)) - 1) < 1e-6
    ]


def _on_paper(faces: Sequence[Face], paper: Plane) -> list[Face]:
    """Faces moved into the drawing plane, where the projected edges already are."""
    flat = [paper.to_local_coords(face) for face in faces]
    return [Pos(0, 0, -face.center().Z) * face for face in flat]
