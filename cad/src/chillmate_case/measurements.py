"""Owner's caliper readings: a hand-edited YAML file that overrides nominal dimensions."""

from collections.abc import Hashable
from dataclasses import asdict, dataclass, replace
from math import inf
from pathlib import Path
from typing import Any

import yaml

from ._validation import finite, nonnegative
from .parameters import HARDWARE_GROUPS, Dimension, HubParameters, hardware_dimensions

MEASUREMENTS_FILE = Path("refs/measurements.yaml")
SCHEMA_VERSION = 1
_DOCUMENT_KEYS = frozenset({"schema_version", "units", "measurements"})
_READING_KEYS = frozenset({"value", "tolerance", "source"})
# Band (mm) of a reading that states none: a careful caliper reading on a hard part. The band
# of the nominal value is a guess about unknown hardware and says nothing about a reading.
READING_TOLERANCE = 0.1


@dataclass(frozen=True)
class Reading:
    """One reading in mm with the +/- band the owner trusts."""

    value: float
    source: str
    tolerance: float = READING_TOLERANCE


class _UniqueKeyLoader(yaml.SafeLoader):
    """YAML keeps the last of two equal keys without a word; a reading entered twice is an error."""

    def construct_mapping(self, node: yaml.MappingNode, deep: bool = False) -> dict[Hashable, Any]:
        keys = [self.construct_object(key, deep=deep) for key, _ in node.value]
        twice = sorted({str(key) for key in keys if keys.count(key) > 1})
        if twice:
            raise yaml.constructor.ConstructorError(
                None, None, f"duplicate key {', '.join(twice)}", node.start_mark
            )
        return super().construct_mapping(node, deep)


def load_parameters(root: Path) -> HubParameters:
    """Nominal parameters with every reading from the project's measurements file applied."""
    return apply_readings(HubParameters(), read_measurements(root / MEASUREMENTS_FILE))


def read_measurements(path: Path) -> dict[str, Reading]:
    """Parse the measurements file. An entry without a value is not measured yet."""
    try:
        document = yaml.load(path.read_text(encoding="utf-8"), Loader=_UniqueKeyLoader)
    except yaml.YAMLError as error:
        raise ValueError(f"{path}: not valid YAML: {error}") from error
    if not isinstance(document, dict) or not document.keys() <= _DOCUMENT_KEYS:
        raise ValueError(f"{path}: expected only {', '.join(sorted(_DOCUMENT_KEYS))}")
    if document.get("schema_version") != SCHEMA_VERSION or document.get("units") != "mm":
        raise ValueError(f"{path}: expected schema_version {SCHEMA_VERSION} and units mm")
    entries = document.get("measurements")
    if entries is None:
        return {}
    if not isinstance(entries, dict):
        raise ValueError(f"{path}: measurements must map parameter names to readings")
    readings = {str(name): _reading(str(name), entry) for name, entry in entries.items()}
    return {name: reading for name, reading in readings.items() if reading is not None}


def _reading(name: str, entry: object) -> Reading | None:
    if entry is None:
        return None
    if not isinstance(entry, dict) or not entry.keys() <= _READING_KEYS:
        raise ValueError(f"{name}: expected only {', '.join(sorted(_READING_KEYS))}")
    value, tolerance, source = entry.get("value"), entry.get("tolerance"), entry.get("source")
    if value is None:
        return None
    finite(f"{name}.value", value)
    if not isinstance(source, str) or not source.strip():
        raise ValueError(f'{name}.source must say how it was measured, for example "calipers"')
    if tolerance is None:
        return Reading(value, source.strip())
    nonnegative(f"{name}.tolerance", tolerance)
    return Reading(value, source.strip(), tolerance)


def apply_readings(params: HubParameters, readings: dict[str, Reading]) -> HubParameters:
    """Replace the named hardware dimensions by readings and tag them as measured."""
    nominal = hardware_dimensions(params)
    unknown = sorted(readings.keys() - nominal.keys())
    if unknown:
        raise ValueError(f"unknown measurement names: {', '.join(unknown)}")
    measured: dict[str, dict[str, Dimension]] = {group: {} for group in HARDWARE_GROUPS}
    for name, reading in readings.items():
        group, dimension_name = name.split(".")
        measured[group][dimension_name] = replace(
            nominal[name],
            value=reading.value,
            tolerance=reading.tolerance,
            evidence="measured",
            source=reading.source,
        )
    # One replace per group: cross-field rules see all readings of a group together.
    groups = {
        group: replace(getattr(params, group), **changes) for group, changes in measured.items()
    }
    return replace(params, **groups)


def unmeasured(params: HubParameters) -> list[dict[str, object]]:
    """Hardware dimensions without a reading; the owner's eleven requests come first."""
    still_open = [
        (name, dimension)
        for name, dimension in hardware_dimensions(params).items()
        if dimension.evidence != "measured"
    ]
    still_open.sort(key=lambda entry: entry[1].request or inf)
    return [{"parameter": name, **asdict(dimension)} for name, dimension in still_open]
