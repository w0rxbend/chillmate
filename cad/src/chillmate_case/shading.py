"""Shaded PNG preview: a small software rasteriser over the triangle meshes.

White matte look under soft studio light, orthographic. No GPU, no image
library: the picture is a numpy array and the PNG is written with zlib.
"""

import struct
import zlib
from collections.abc import Sequence
from pathlib import Path

import numpy as np
from build123d import Compound
from numpy.typing import NDArray

from .mesh import Array, DepthImage, Grid, Mesh, depth_image, merged, tessellate_in_place

type Shade = tuple[float, float, float]

WHITE: Shade = (0.97, 0.97, 0.96)

# Finer than the analysis mesh, so a rounded edge shades without visible facets.
_LINEAR_DEFLECTION = 0.01
_ANGULAR_DEFLECTION = 0.05
_PIXELS_PER_MM = 4.0
_SUPERSAMPLING = 2
_MARGIN = 12.0
_BACKDROP_TOP = np.array([0.96, 0.96, 0.97])
_BACKDROP_BOTTOM = np.array([0.86, 0.86, 0.88])
# Lights in view coordinates (right, up, toward the viewer): (direction, strength).
_LIGHTS = (((-0.55, 0.75, 0.55), 0.46), ((0.8, 0.1, 0.45), 0.12))
_AMBIENT = 0.5
# Radius (mm) and strength of the soft shadow in creases of the form.
_CREASE_RADIUS = 2.0
_CREASE_GAIN = 0.05
_CREASE_LIMIT = 0.3
# Radius (mm) and strength of the soft shadow the device casts on the backdrop.
_CAST_RADIUS = 7.0
_CAST_STRENGTH = 0.28


def shaded_png(
    colored: Sequence[tuple[Compound, Shade]], path: Path, eye: tuple[float, float, float]
) -> Path:
    """Write a shaded picture of the colored solids seen from the direction `eye` (Z stays up).

    Returns `path`.
    """
    meshes = [
        tessellate_in_place(solid, _LINEAR_DEFLECTION, _ANGULAR_DEFLECTION) for solid, _ in colored
    ]
    mesh = merged(meshes)
    # One color per triangle, in the order of the merged mesh.
    albedo = np.repeat(
        np.array([color for _, color in colored]), [len(part.triangles) for part in meshes], axis=0
    )
    view = _view_axes(eye)
    in_view = mesh.vertices @ view.T
    # Screen rows grow downward, depth grows away from the viewer.
    on_screen = in_view * np.array([1.0, -1.0, -1.0])
    grid = Grid.around(on_screen[:, :2], 1 / (_PIXELS_PER_MM * _SUPERSAMPLING), _MARGIN)
    image = depth_image(on_screen, mesh.triangles, grid)
    covered = image.triangle >= 0
    light = _light(_pixel_normals(mesh, image) @ view.T) * _crease_shadow(image.depth, grid.pixel)
    backdrop = np.linspace(_BACKDROP_TOP, _BACKDROP_BOTTOM, grid.rows)[:, None, :]
    backdrop = backdrop * _cast_shadow(covered, grid.pixel)[..., None]
    picture = np.where(covered[..., None], light[..., None] * albedo[image.triangle], backdrop)
    _write_png(path, _downsample(picture))
    return path


def _view_axes(eye: tuple[float, float, float]) -> Array:
    """Rows: screen right, screen up and the direction toward the viewer."""
    toward = np.array(eye, dtype=np.float64)
    toward /= np.linalg.norm(toward)
    right = np.cross((0.0, 0.0, 1.0), toward)
    right /= np.linalg.norm(right)
    return np.array([right, np.cross(toward, right), toward])


def _pixel_normals(mesh: Mesh, image: DepthImage) -> Array:
    """Normal per pixel, blended across each face so curved faces shade smoothly."""
    weighted = np.cross(
        mesh.corners[:, 1] - mesh.corners[:, 0], mesh.corners[:, 2] - mesh.corners[:, 0]
    )
    # Vertices belong to one face of the solid each, so creases between faces stay sharp.
    at_vertex = np.zeros_like(mesh.vertices)
    for corner in range(3):
        np.add.at(at_vertex, mesh.triangles[:, corner], weighted)
    corners = at_vertex[mesh.triangles[image.triangle]]
    weight_b, weight_c = image.weights[..., 0:1], image.weights[..., 1:2]
    blended = (
        corners[..., 0, :] * (1 - weight_b - weight_c)
        + corners[..., 1, :] * weight_b
        + corners[..., 2, :] * weight_c
    )
    length = np.linalg.norm(blended, axis=-1, keepdims=True)
    return np.divide(blended, length, out=np.zeros_like(blended), where=length > 0)


def _light(normals_in_view: Array) -> Array:
    """Brightness per pixel: ambient plus wrapped diffuse light, as on matte plastic."""
    brightness = np.full(normals_in_view.shape[:-1], _AMBIENT)
    for direction, strength in _LIGHTS:
        toward_light = np.array(direction) / np.linalg.norm(direction)
        # Half-Lambert: the light wraps around the form instead of cutting to black.
        brightness += strength * ((normals_in_view @ toward_light) * 0.5 + 0.5) ** 2
    return np.asarray(np.minimum(brightness, 1.0), dtype=np.float64)


def _crease_shadow(depth: Array, pixel: float) -> Array:
    """Darkening factor where the surface lies deeper than its surroundings."""
    finite = np.isfinite(depth)
    filled = np.where(finite, depth, depth[finite].max())
    recess = filled - _box_blur(filled, max(round(_CREASE_RADIUS / pixel), 1))
    return 1.0 - np.clip(recess * _CREASE_GAIN, 0.0, _CREASE_LIMIT)


def _cast_shadow(covered: NDArray[np.bool_], pixel: float) -> Array:
    """Darkening factor of the backdrop: a blurred copy of the outline."""
    radius = max(round(_CAST_RADIUS / pixel), 1)
    spread = _box_blur(_box_blur(covered.astype(np.float64), radius), radius)
    return 1.0 - _CAST_STRENGTH * spread


def _box_blur(values: Array, radius: int) -> Array:
    blurred = values
    for axis in (0, 1):
        padded = np.pad(
            blurred, [(radius + 1, radius) if a == axis else (0, 0) for a in (0, 1)], mode="edge"
        )
        total = np.cumsum(padded, axis=axis)
        size = blurred.shape[axis]
        upper = np.take(total, np.arange(2 * radius + 1, 2 * radius + 1 + size), axis=axis)
        lower = np.take(total, np.arange(0, size), axis=axis)
        blurred = np.asarray((upper - lower) / (2 * radius + 1), dtype=np.float64)
    return blurred


def _downsample(picture: Array) -> NDArray[np.uint8]:
    rows = picture.shape[0] // _SUPERSAMPLING * _SUPERSAMPLING
    columns = picture.shape[1] // _SUPERSAMPLING * _SUPERSAMPLING
    blocks = picture[:rows, :columns].reshape(
        rows // _SUPERSAMPLING, _SUPERSAMPLING, columns // _SUPERSAMPLING, _SUPERSAMPLING, 3
    )
    return np.asarray(np.round(blocks.mean(axis=(1, 3)) * 255), dtype=np.uint8)


def _write_png(path: Path, pixels: NDArray[np.uint8]) -> None:
    """8-bit RGB PNG from the standard library: one filter byte per row, one IDAT chunk."""
    rows, columns, _ = pixels.shape
    raw = b"".join(b"\x00" + row.tobytes() for row in pixels)
    header = struct.pack(">IIBBBBB", columns, rows, 8, 2, 0, 0, 0)
    chunks = ((b"IHDR", header), (b"IDAT", zlib.compress(raw, 9)), (b"IEND", b""))
    body = b"".join(
        struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
        for tag, data in chunks
    )
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + body)
