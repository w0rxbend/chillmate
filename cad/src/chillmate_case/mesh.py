"""Triangle meshes of the solids, and what the gates and the preview measure on them.

Two measurements live here because both are ray casts over triangles: a depth
image along one axis (what lies in front of what) and the wall thickness behind
each surface point.
"""

from dataclasses import dataclass
from math import ceil, floor, sqrt

import numpy as np
from build123d import Compound
from numpy.typing import NDArray
from OCP.BRepMesh import BRepMesh_IncrementalMesh  # type: ignore[import-untyped]

type Array = NDArray[np.float64]

# Chord error (mm) and angle (rad) of the analysis meshes.
LINEAR_DEFLECTION = 0.02
ANGULAR_DEFLECTION = 0.2
_RAYS_PER_BATCH = 256
# OCCT mesh flags: the deflection is absolute (not relative to edge length), meshed in parallel.
_RELATIVE_DEFLECTION = False
_MESH_IN_PARALLEL = True
# Twice the area (in pixels squared) below which a projected triangle has no inside.
_DEGENERATE_AREA = 1e-12
# Rays start this far along their direction, so they do not hit the face they leave.
_RAY_START = 1e-4


@dataclass(frozen=True)
class Mesh:
    """Triangles with outward normals. Vertices are not shared between faces of the solid."""

    vertices: Array
    triangles: NDArray[np.int64]

    @property
    def corners(self) -> Array:
        """Triangle corners, shape (triangles, 3, 3)."""
        return self.vertices[self.triangles]

    @property
    def normals(self) -> Array:
        """Unit normal of each triangle; a degenerate triangle gets a zero normal."""
        corners = self.corners
        cross = np.cross(corners[:, 1] - corners[:, 0], corners[:, 2] - corners[:, 0])
        length = np.linalg.norm(cross, axis=1, keepdims=True)
        return np.divide(cross, length, out=np.zeros_like(cross), where=length > 0)

    @property
    def areas(self) -> Array:
        corners = self.corners
        cross = np.cross(corners[:, 1] - corners[:, 0], corners[:, 2] - corners[:, 0])
        return np.linalg.norm(cross, axis=1) / 2


def premesh(shape: Compound, linear: float, angular: float) -> None:
    """Triangulate a shape in place with an absolute chord error.

    build123d 0.11 meshes with a deflection relative to the edge length, so the
    error grows on long curved parts. OCCT keeps an existing triangulation that
    is fine enough, so meshing first with the absolute form fixes later exports.
    """
    BRepMesh_IncrementalMesh(
        shape.wrapped, linear, _RELATIVE_DEFLECTION, angular, _MESH_IN_PARALLEL
    )


def tessellate_in_place(
    shape: Compound, linear: float = LINEAR_DEFLECTION, angular: float = ANGULAR_DEFLECTION
) -> Mesh:
    """Mesh of the shape. It re-meshes the shape first (see `premesh`), and so changes it.

    Located copies share the triangulation of their shape, so a finer mesh made
    earlier carries over to a later call on any of them.
    """
    premesh(shape, linear, angular)
    vertices, triangles = shape.tessellate(linear, angular)
    points = np.array([(vertex.X, vertex.Y, vertex.Z) for vertex in vertices], dtype=np.float64)
    return Mesh(points.reshape(-1, 3), np.array(triangles, dtype=np.int64).reshape(-1, 3))


def merged(meshes: list[Mesh]) -> Mesh:
    offsets = np.cumsum([0, *(len(mesh.vertices) for mesh in meshes[:-1])])
    return Mesh(
        np.concatenate([mesh.vertices for mesh in meshes]),
        np.concatenate(
            [mesh.triangles + offset for mesh, offset in zip(meshes, offsets, strict=True)]
        ),
    )


@dataclass(frozen=True)
class Grid:
    """Pixel grid of a depth image: `origin` is the (u, v) of its corner, `pixel` its pitch."""

    origin: tuple[float, float]
    pixel: float
    columns: int
    rows: int

    @classmethod
    def around(cls, points_uv: Array, pixel: float, margin: float = 0.0) -> "Grid":
        low = points_uv.min(axis=0) - margin
        high = points_uv.max(axis=0) + margin
        columns = ceil((high[0] - low[0]) / pixel)
        rows = ceil((high[1] - low[1]) / pixel)
        return cls((float(low[0]), float(low[1])), pixel, columns, rows)


@dataclass(frozen=True)
class DepthImage:
    """Nearest surface per pixel: its depth, its triangle (-1 for none) and where it was hit."""

    depth: Array
    triangle: NDArray[np.int64]
    weights: Array


def depth_image(points_uvw: Array, triangles: NDArray[np.int64], grid: Grid) -> DepthImage:
    """Orthographic depth image: per pixel centre the smallest w of any triangle over it.

    `weights` holds the barycentric weights of the second and third corner at the hit.
    """
    depth = np.full((grid.rows, grid.columns), np.inf)
    owner = np.full((grid.rows, grid.columns), -1, dtype=np.int64)
    weights = np.zeros((grid.rows, grid.columns, 2))
    in_pixels = (points_uvw[:, :2] - np.array(grid.origin)) / grid.pixel
    for index, corner_ids in enumerate(triangles):
        (ua, va), (ub, vb), (uc, vc) = in_pixels[corner_ids]
        wa, wb, wc = points_uvw[corner_ids, 2]
        doubled_area = (ub - ua) * (vc - va) - (uc - ua) * (vb - va)
        column_from = max(floor(min(ua, ub, uc)), 0)
        column_to = min(ceil(max(ua, ub, uc)), grid.columns)
        row_from = max(floor(min(va, vb, vc)), 0)
        row_to = min(ceil(max(va, vb, vc)), grid.rows)
        if abs(doubled_area) < _DEGENERATE_AREA or column_from >= column_to or row_from >= row_to:
            continue
        du = np.arange(column_from, column_to)[None, :] + 0.5 - ua
        dv = np.arange(row_from, row_to)[:, None] + 0.5 - va
        weight_b = (du * (vc - va) - (uc - ua) * dv) / doubled_area
        weight_c = ((ub - ua) * dv - du * (vb - va)) / doubled_area
        w = wa + weight_b * (wb - wa) + weight_c * (wc - wa)
        window = (slice(row_from, row_to), slice(column_from, column_to))
        inside = (weight_b >= 0) & (weight_c >= 0) & (weight_b + weight_c <= 1)
        nearer = inside & (w < depth[window])
        depth[window][nearer] = w[nearer]
        owner[window][nearer] = index
        weights[window][nearer] = np.stack([weight_b, weight_c], axis=-1)[nearer]
    return DepthImage(depth, owner, weights)


@dataclass(frozen=True)
class WallSample:
    """Thinnest wall found within reach (inf if none) and the surface point it was measured from."""

    thickness: float
    point: tuple[float, float, float]
    rays: int


def thinnest_wall(mesh: Mesh, spacing: float, reach: float) -> WallSample:
    """Smallest distance through the material between two opposed faces, up to `reach`.

    From surface points about `spacing` apart a ray runs into the material along
    the inward normal. Where it leaves through a face that points the opposite
    way (within 60 degrees) the two faces bound a wall, and the ray length is its
    thickness. A ray that leaves through a slanted face crosses a wedge, for
    example behind a chamfer, and is not counted.

    Blind spot: a thin region smaller than `spacing` that no sample falls on is
    not seen.
    """
    origins, outward = surface_samples(mesh, np.ones(len(mesh.triangles), dtype=np.bool_), spacing)
    distance, exit_triangle = cast_rays(origins, -outward, mesh, reach)
    opposed = np.einsum("ij,ij->i", mesh.normals[exit_triangle], outward) <= -0.5
    counted = np.where(opposed, distance, np.inf)
    thinnest = int(np.argmin(counted))
    x, y, z = origins[thinnest]
    return WallSample(float(counted[thinnest]), (float(x), float(y), float(z)), len(origins))


def surface_samples(mesh: Mesh, chosen: NDArray[np.bool_], spacing: float) -> tuple[Array, Array]:
    """Points about `spacing` apart on the chosen triangles, and the outward normal at each."""
    points, outward = [np.empty((0, 3))], [np.empty((0, 3))]
    triangles = zip(mesh.corners[chosen], mesh.normals[chosen], mesh.areas[chosen], strict=True)
    for corners, normal, area in triangles:
        if area <= 0:
            continue
        weights = _lattice(max(ceil(sqrt(area) / spacing), 1))
        on_triangle = corners[0] + weights @ (corners[1:] - corners[0])
        points.append(on_triangle)
        outward.append(np.broadcast_to(normal, on_triangle.shape))
    return np.concatenate(points), np.concatenate(outward)


def _lattice(splits: int) -> Array:
    """Barycentric weights of the centres of the splits**2 equal sub-triangles."""
    upright = [(i + 1 / 3, j + 1 / 3) for i in range(splits) for j in range(splits - i)]
    inverted = [(i + 2 / 3, j + 2 / 3) for i in range(splits - 1) for j in range(splits - 1 - i)]
    return np.array(upright + inverted) / splits


def cast_rays(
    origins: Array, directions: Array, mesh: Mesh, reach: float
) -> tuple[Array, NDArray[np.int64]]:
    """Distance and triangle of the first hit of each ray within `reach` (inf if none).

    Rays are handled in batches of neighbours, each against only the triangles
    near that batch; without this a part costs minutes.
    """
    corners = mesh.corners
    lowest, highest = corners.min(axis=1), corners.max(axis=1)
    longest_axis = int(np.argmax(mesh.vertices.max(axis=0) - mesh.vertices.min(axis=0)))
    distance = np.full(len(origins), np.inf)
    triangle = np.zeros(len(origins), dtype=np.int64)
    order = np.argsort(origins[:, longest_axis], kind="stable")
    for start in range(0, len(order), _RAYS_PER_BATCH):
        batch = order[start : start + _RAYS_PER_BATCH]
        ends = origins[batch] + reach * directions[batch]
        low = np.minimum(origins[batch], ends).min(axis=0)
        high = np.maximum(origins[batch], ends).max(axis=0)
        nearby = np.flatnonzero(np.all((highest >= low) & (lowest <= high), axis=1))
        if not nearby.size:
            continue
        hit_distance, hit = _first_hits(origins[batch], directions[batch], corners[nearby])
        within = hit_distance <= reach
        distance[batch] = np.where(within, hit_distance, np.inf)
        triangle[batch] = nearby[hit]
    return distance, triangle


def _first_hits(
    origins: Array, directions: Array, corners: Array
) -> tuple[Array, NDArray[np.int64]]:
    """Moller-Trumbore, every ray against every triangle: the first hit of each ray."""
    edge_b = corners[:, 1] - corners[:, 0]
    edge_c = corners[:, 2] - corners[:, 0]
    start = origins + _RAY_START * directions
    p = np.cross(directions[:, None, :], edge_c[None, :, :])
    determinant = np.einsum("tk,rtk->rt", edge_b, p)
    with np.errstate(divide="ignore", invalid="ignore"):
        inverse = 1.0 / determinant
        to_start = start[:, None, :] - corners[None, :, 0, :]
        u = np.einsum("rtk,rtk->rt", to_start, p) * inverse
        q = np.cross(to_start, edge_b[None, :, :])
        v = np.einsum("rk,rtk->rt", directions, q) * inverse
        distance = np.einsum("tk,rtk->rt", edge_c, q) * inverse
        # A ray parallel to a triangle divides by zero; the first test discards it.
        hit = (np.abs(determinant) > 1e-12) & (u >= 0) & (v >= 0) & (u + v <= 1) & (distance > 0)
    distance = np.where(hit, distance + _RAY_START, np.inf)
    nearest = np.argmin(distance, axis=1)
    return distance[np.arange(len(origins)), nearest], nearest
