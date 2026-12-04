"""Command-line entry point: one JSON document on stdout, one line on stderr for an error."""

import argparse
import json
import sys
from dataclasses import asdict
from hashlib import sha256
from pathlib import Path
from typing import TYPE_CHECKING

from chillmate_case.measurements import MEASUREMENTS_FILE, load_parameters, unmeasured
from chillmate_case.parameters import HubParameters

if TYPE_CHECKING:
    from chillmate_case.validation import Report

REPORT_FILE = Path("artifacts/reports/validation.json")
EXPORT_FOLDER = Path("dist")
PREVIEW_FOLDER = Path("artifacts/previews")


def main(argv: list[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    try:
        params = load_parameters(args.root)
        result, passed = _run(args, params)
    except (ValueError, OSError, RuntimeError) as error:
        print(f"chillmate-case: {error}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2, allow_nan=False))
    return 0 if passed else 1


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="chillmate-case")
    parser.add_argument(
        "--root", type=Path, default=Path.cwd(), help=f"Directory that holds {MEASUREMENTS_FILE}"
    )
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("parameters", help="Print the full parameter tree as JSON")
    commands.add_parser(
        "unmeasured", help="List the hardware dimensions that still need a caliper reading"
    )
    commands.add_parser("validate", help=f"Run every gate and write {REPORT_FILE}")
    export = commands.add_parser("export", help="Validate, then write STEP, STL and a manifest")
    export.add_argument("--output", type=Path, help=f"Target folder, default {EXPORT_FOLDER}")
    preview = commands.add_parser("preview", help="Write the drawings and pictures for a review")
    preview.add_argument("--output", type=Path, help=f"Target folder, default {PREVIEW_FOLDER}")
    return parser


def _run(args: argparse.Namespace, params: HubParameters) -> tuple[object, bool]:
    """Result to print and whether the command succeeded."""
    if args.command == "parameters":
        return asdict(params), True
    if args.command == "unmeasured":
        return unmeasured(params), True
    # The CAD kernel takes seconds to import; the two commands above do not need it.
    if args.command == "preview":
        from chillmate_case.assembly import build_model
        from chillmate_case.drawing import write_previews

        files = write_previews(build_model(params), args.output or args.root / PREVIEW_FOLDER)
        return {"files": [str(path) for path in files]}, True
    report = _validated(args.root, params)
    if args.command == "validate" or not report["valid"]:
        return report, report["valid"]
    return _exported(args.output or args.root / EXPORT_FOLDER, params, report), True


def _validated(root: Path, params: HubParameters) -> "Report":
    from chillmate_case.validation import validate

    report = validate(params)
    report["parameters_hash"] = _parameters_hash(params)
    path = root / REPORT_FILE
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(report, indent=2, allow_nan=False) + "\n", encoding="utf-8")
    return report


def _exported(output: Path, params: HubParameters, report: "Report") -> dict[str, object]:
    from chillmate_case.assembly import build_model
    from chillmate_case.export import export_model

    still_open = len(unmeasured(params))
    metadata = {
        "validation": f"all gates passed; {still_open} hardware dimensions are not measured",
        "unmeasured_hardware": report["unmeasured_hardware"],
        "parameters_hash": report["parameters_hash"],
        "parameters": asdict(params),
    }
    files = export_model(build_model(params), output, metadata)
    return {"files": [str(path) for path in files], "validation": report}


def _parameters_hash(params: HubParameters) -> str:
    canonical = json.dumps(asdict(params), sort_keys=True, separators=(",", ":"), allow_nan=False)
    return sha256(canonical.encode()).hexdigest()


if __name__ == "__main__":
    raise SystemExit(main())
