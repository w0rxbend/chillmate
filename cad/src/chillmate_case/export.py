"""STEP and STL export with a manifest; a failed run leaves the previous export intact."""

import hashlib
import json
import platform
import shutil
import tempfile
from collections.abc import Mapping
from copy import deepcopy
from importlib.metadata import version
from pathlib import Path

from build123d import Compound, Part, Unit, export_step, export_stl

from . import __version__
from .assembly import PRINTED_PARTS, REFERENCE_SOLIDS, Model, assembly
from .mesh import premesh
from .printing import PRINT_SETUPS, print_oriented

ASSEMBLY_NAME = "chillmate-hub"
MANIFEST = "manifest.json"
# One fixed timestamp makes the STEP files reproducible.
STEP_TIMESTAMP = "2000-01-01T00:00:00"
# Chord error (mm) and angle (rad) of the STL meshes.
STL_LINEAR_DEFLECTION = 0.02
STL_ANGULAR_DEFLECTION = 0.1
_FOLDERS = ("step", "stl")
_STAGING_PREFIX = ".chillmate-export-"


def export_model(model: Model, output: Path, metadata: Mapping[str, object]) -> list[Path]:
    """Write STEP for the assembly and each printed part, and STL in print orientation.

    Everything is written to a staging folder first and then moved into place.
    """
    output.parent.mkdir(parents=True, exist_ok=True)
    # A hard stop of an earlier export leaves its staging folder behind.
    for abandoned in output.parent.glob(f"{_STAGING_PREFIX}*"):
        shutil.rmtree(abandoned)
    with tempfile.TemporaryDirectory(prefix=_STAGING_PREFIX, dir=output.parent) as staging:
        stage = Path(staging)
        (stage / "step").mkdir()
        (stage / "stl").mkdir()
        _write_step(assembly(model), stage / "step" / f"{ASSEMBLY_NAME}.step")
        printed = _write_printed_parts(model, stage)
        manifest = _manifest(stage, printed, metadata)
        (stage / MANIFEST).write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
        return _publish(stage, output)


def _write_printed_parts(model: Model, stage: Path) -> dict[str, object]:
    """STEP and STL of each printed part; returns the print record of each one."""
    printed: dict[str, object] = {}
    for name in PRINTED_PARTS:
        _write_step(_detached(name, model.printed[name]), stage / "step" / f"{name}.step")
        on_bed = print_oriented(name, model.printed[name])
        _write_stl(on_bed, stage / "stl" / f"{name}.stl")
        printed[name] = _print_record(name, on_bed)
    return printed


def _manifest(
    stage: Path, printed: dict[str, object], metadata: Mapping[str, object]
) -> dict[str, object]:
    """The manifest of the files staged so far. The key order is the order in manifest.json."""
    return {
        "schema_version": 1,
        "units": "mm",
        "frames": {
            "step": "device frame: +X right seen from the front, +Y front to back, +Z up, "
            "Z = 0 on the plane the device stands on",
            "stl": "print orientation: bed face on Z = 0, centred in X and Y",
        },
        "mesh": {
            "linear_deflection_mm": STL_LINEAR_DEFLECTION,
            "angular_deflection_rad": STL_ANGULAR_DEFLECTION,
            "stl_binary": True,
        },
        "printed_parts": printed,
        "reference_solids": {
            "names": list(REFERENCE_SOLIDS),
            "note": "hardware envelopes, only inside the assembly STEP, never printed",
        },
        "metadata": {**_provenance(), **metadata},
        "artifacts": [_artifact(stage, path) for path in _files(stage)],
    }


def _detached(name: str, part: Part) -> Part:
    """Copy without an assembly parent, so a solo STEP holds the part alone."""
    alone = deepcopy(part)
    alone.parent = None
    alone.label = name
    return alone


def _write_step(shape: Compound, path: Path) -> None:
    if not export_step(shape, path, unit=Unit.MM, timestamp=STEP_TIMESTAMP):
        raise RuntimeError(f"STEP export failed: {path.name}")


def _write_stl(shape: Part, path: Path) -> None:
    premesh(shape, STL_LINEAR_DEFLECTION, STL_ANGULAR_DEFLECTION)
    written = export_stl(
        shape, path, tolerance=STL_LINEAR_DEFLECTION, angular_tolerance=STL_ANGULAR_DEFLECTION
    )
    if not written:
        raise RuntimeError(f"STL export failed: {path.name}")


def _print_record(name: str, on_bed: Part) -> dict[str, object]:
    size = on_bed.bounding_box().size
    return {
        "bed_face": PRINT_SETUPS[name].bed_face,
        "rotation_deg_xyz": list(PRINT_SETUPS[name].rotation_deg),
        "printed_size_mm": [round(size.X, 2), round(size.Y, 2), round(size.Z, 2)],
        "volume_mm3": round(on_bed.volume, 1),
    }


def _provenance() -> dict[str, str]:
    return {
        "project_version": __version__,
        "source_sha256": _source_hash(),
        "python_version": platform.python_version(),
        "build123d_version": version("build123d"),
    }


def _source_hash() -> str:
    """Hash of the model code: it holds design values that are not in the parameter tree."""
    digest = hashlib.sha256()
    for path in sorted(Path(__file__).parent.glob("*.py")):
        digest.update(path.name.encode())
        digest.update(path.read_bytes())
    return digest.hexdigest()


def _files(folder: Path) -> list[Path]:
    return sorted(path for path in folder.rglob("*") if path.is_file())


def _artifact(stage: Path, path: Path) -> dict[str, object]:
    return {
        "path": path.relative_to(stage).as_posix(),
        "bytes": path.stat().st_size,
        "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
    }


def _publish(stage: Path, output: Path) -> list[Path]:
    """Move the staged files into place; remove only files our previous manifest names."""
    stale = _previous_artifacts(output)
    output.mkdir(parents=True, exist_ok=True)
    published = []
    for source in _files(stage):
        target = output / source.relative_to(stage)
        target.parent.mkdir(parents=True, exist_ok=True)
        source.replace(target)
        published.append(target)
    for old in stale:
        if old not in published:
            old.unlink(missing_ok=True)
    return published


def _previous_artifacts(output: Path) -> list[Path]:
    previous = output / MANIFEST
    if not previous.exists():
        return []
    try:
        artifacts = json.loads(previous.read_text(encoding="utf-8"))["artifacts"]
        named = [artifact["path"] for artifact in artifacts]
    except (json.JSONDecodeError, KeyError, TypeError) as error:
        raise ValueError(f"{previous}: not a manifest of an earlier export: {error!r}") from error
    return [output / _safe_artifact_path(previous, name) for name in named]


def _safe_artifact_path(previous: Path, name: object) -> Path:
    """Relative path inside one of our folders, or ValueError: the old manifest is untrusted."""
    if not isinstance(name, str) or not _inside_our_folders(Path(name)):
        raise ValueError(f"{previous}: unsafe artifact path {name!r}")
    return Path(name)


def _inside_our_folders(path: Path) -> bool:
    parts = path.parts
    return bool(parts) and not path.is_absolute() and ".." not in parts and parts[0] in _FOLDERS
