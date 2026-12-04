import hashlib
import json
import re
import struct

import pytest
from build123d import import_step

import chillmate_case.export as export_module
import chillmate_case.validation as validation_module
from chillmate_case.assembly import PRINTED_PARTS, REFERENCE_SOLIDS, build_model
from chillmate_case.cli import EXPORT_FOLDER, PREVIEW_FOLDER, REPORT_FILE, main
from chillmate_case.drawing import write_previews
from chillmate_case.export import ASSEMBLY_NAME, MANIFEST, export_model
from chillmate_case.measurements import MEASUREMENTS_FILE
from chillmate_case.parameters import HubParameters, hardware_dimensions

PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


@pytest.fixture(scope="module")
def model():
    return build_model(HubParameters())


@pytest.fixture(scope="module")
def exported(model, tmp_path_factory):
    output = tmp_path_factory.mktemp("export") / "dist"
    files = export_model(model, output, {"parameters_hash": "abc"})
    return output, files


@pytest.fixture(scope="module")
def previews(model, tmp_path_factory):
    files = write_previews(model, tmp_path_factory.mktemp("previews"))
    return {path.name: path for path in files}


@pytest.fixture
def project(tmp_path):
    path = tmp_path / MEASUREMENTS_FILE
    path.parent.mkdir(parents=True)
    path.write_text("schema_version: 1\nunits: mm\nmeasurements:\n", encoding="utf-8")
    return tmp_path


def test_export_writes_step_for_assembly_and_parts_and_stl_for_printed_parts_only(exported):
    output, files = exported
    expected = {f"step/{name}.step" for name in (ASSEMBLY_NAME, *PRINTED_PARTS)}
    expected |= {f"stl/{name}.stl" for name in PRINTED_PARTS}
    expected.add(MANIFEST)
    assert {path.relative_to(output).as_posix() for path in files} == expected


@pytest.mark.parametrize("name", PRINTED_PARTS)
def test_part_step_reopens_as_the_same_single_solid_in_millimetres(exported, model, name):
    path = exported[0] / "step" / f"{name}.step"
    reopened = import_step(path)
    assert "MILLI" in path.read_text(encoding="utf-8", errors="replace")
    assert len(reopened.solids()) == 1
    assert reopened.solids()[0].is_valid
    assert reopened.volume == pytest.approx(model.printed[name].volume, rel=1e-6)


def test_assembly_step_holds_printed_parts_and_reference_solids_in_place(exported, model):
    reopened = import_step(exported[0] / "step" / f"{ASSEMBLY_NAME}.step")
    assert len(reopened.solids()) == len(PRINTED_PARTS) + len(REFERENCE_SOLIDS)
    assert reopened.volume == pytest.approx(
        sum(solid.volume for solid in model.solids.values()), rel=1e-6
    )
    assert reopened.bounding_box().min.Z == pytest.approx(0, abs=1e-4)


@pytest.mark.parametrize("name", PRINTED_PARTS)
def test_stl_is_binary_and_lies_on_the_bed(exported, name):
    data = (exported[0] / "stl" / f"{name}.stl").read_bytes()
    (count,) = struct.unpack_from("<I", data, 80)
    assert len(data) == 84 + 50 * count
    heights = [
        struct.unpack_from("<f", data, 84 + 50 * index + 12 + 12 * corner + 8)[0]
        for index in range(count)
        for corner in range(3)
    ]
    assert min(heights) == pytest.approx(0, abs=1e-4)


def test_manifest_states_units_hashes_and_print_orientation(exported):
    output, _ = exported
    manifest = json.loads((output / MANIFEST).read_text(encoding="utf-8"))
    assert manifest["units"] == "mm"
    assert manifest["metadata"]["parameters_hash"] == "abc"
    assert len(manifest["metadata"]["source_sha256"]) == 64
    assert set(manifest["printed_parts"]) == set(PRINTED_PARTS)
    assert manifest["printed_parts"]["shell"]["rotation_deg_xyz"] == [180, 0, 0]
    assert manifest["printed_parts"]["base"]["rotation_deg_xyz"] == [0, 0, 0]
    assert manifest["reference_solids"]["names"] == list(REFERENCE_SOLIDS)
    assert len(manifest["artifacts"]) == 2 * len(PRINTED_PARTS) + 1
    for artifact in manifest["artifacts"]:
        data = (output / artifact["path"]).read_bytes()
        assert artifact["bytes"] == len(data)
        assert artifact["sha256"] == hashlib.sha256(data).hexdigest()


def without_session_counter(step_text):
    # OCCT numbers assembly occurrences per process, so a second export in one run differs here.
    return re.sub(r"(NEXT_ASSEMBLY_USAGE_OCCURRENCE)\('\d+'", r"\1('n'", step_text)


def test_second_export_repeats_the_first(model, exported, tmp_path):
    again = tmp_path / "dist"
    export_model(model, again, {"parameters_hash": "abc"})
    for name in PRINTED_PARTS:
        first = (exported[0] / "stl" / f"{name}.stl").read_bytes()
        assert (again / "stl" / f"{name}.stl").read_bytes() == first
    for name in (ASSEMBLY_NAME, *PRINTED_PARTS):
        first_step = (exported[0] / "step" / f"{name}.step").read_text(encoding="utf-8")
        second_step = (again / "step" / f"{name}.step").read_text(encoding="utf-8")
        assert without_session_counter(second_step) == without_session_counter(first_step)


def test_failed_export_keeps_the_previous_files(model, tmp_path, monkeypatch):
    output = tmp_path / "dist"
    export_model(model, output, {})
    stale = output / "stl" / "old.stl"
    stale.write_bytes(b"left by an earlier version")
    unrelated = output / "notes.txt"
    unrelated.write_text("mine", encoding="utf-8")
    before = (output / MANIFEST).read_bytes()

    def no_stl(*args, **kwargs):
        raise RuntimeError("disk full")

    monkeypatch.setattr(export_module, "export_stl", no_stl)
    with pytest.raises(RuntimeError, match="disk full"):
        export_model(model, output, {})
    assert (output / MANIFEST).read_bytes() == before
    assert stale.exists() and unrelated.exists()
    assert not list(tmp_path.glob(".chillmate-export-*"))


def test_export_removes_a_staging_folder_left_by_a_hard_stop(model, tmp_path):
    abandoned = tmp_path / ".chillmate-export-left" / "step"
    abandoned.mkdir(parents=True)
    (abandoned / "body.step").write_text("half written", encoding="utf-8")
    export_model(model, tmp_path / "dist", {})
    assert not list(tmp_path.glob(".chillmate-export-*"))


@pytest.mark.parametrize("text", ['{"units": "mm"}', "[1, 2]", "not json"])
def test_export_names_a_previous_manifest_it_cannot_read(model, tmp_path, text):
    output = tmp_path / "dist"
    output.mkdir()
    (output / MANIFEST).write_text(text, encoding="utf-8")
    with pytest.raises(ValueError, match="manifest.json: not a manifest of an earlier export"):
        export_model(model, output, {})
    assert (output / MANIFEST).read_text(encoding="utf-8") == text


@pytest.mark.parametrize("path", ["", ".", None])
def test_export_rejects_a_previous_manifest_with_an_empty_artifact_path(model, tmp_path, path):
    output = tmp_path / "dist"
    output.mkdir()
    text = json.dumps({"artifacts": [{"path": path}]})
    (output / MANIFEST).write_text(text, encoding="utf-8")
    with pytest.raises(ValueError, match="manifest.json: unsafe artifact path"):
        export_model(model, output, {})
    assert (output / MANIFEST).read_text(encoding="utf-8") == text


def test_reexport_removes_only_files_named_by_the_previous_manifest(model, tmp_path):
    output = tmp_path / "dist"
    export_model(model, output, {})
    manifest = json.loads((output / MANIFEST).read_text(encoding="utf-8"))
    manifest["artifacts"].append({"path": "stl/retired.stl", "bytes": 1, "sha256": "0"})
    (output / MANIFEST).write_text(json.dumps(manifest), encoding="utf-8")
    (output / "stl" / "retired.stl").write_bytes(b"x")
    (output / "notes.txt").write_text("mine", encoding="utf-8")
    export_model(model, output, {})
    assert not (output / "stl" / "retired.stl").exists()
    assert (output / "notes.txt").exists()


def test_previews_are_millimetre_drawings_and_real_pictures(previews):
    files = previews
    drawings = {f"view_{name}.svg" for name in ("front", "back", "side", "top", "isometric")}
    drawings |= {"view_exploded.svg", "section_middle.svg", "section_loop.svg"}
    pictures = {"preview_front.png", "preview_back.png", "preview_open.png"}
    assert set(files) == drawings | pictures
    for name in drawings:
        text = files[name].read_text(encoding="utf-8")
        assert 'mm" height="' in text and "<path" in text, name
    for name in ("section_middle.svg", "section_loop.svg"):
        assert "fill=" in files[name].read_text(encoding="utf-8"), name
    for name in pictures:
        data = files[name].read_bytes()
        width, height = struct.unpack_from(">II", data, 16)
        assert data.startswith(PNG_SIGNATURE) and min(width, height) > 40, name


def test_front_view_shows_the_device_in_true_size(model, previews):
    text = previews["view_front.svg"].read_text(encoding="utf-8")
    width, height = re.search(r'<svg width="([\d.]+)mm" height="([\d.]+)mm"', text).groups()
    # The paper adds a 5 mm margin on every side and half a line weight around the outline.
    paper = 2 * 5 + 0.25
    shell = model.printed["shell"].bounding_box()
    assert float(width) == pytest.approx(shell.size.X + paper, abs=0.01)
    assert float(height) == pytest.approx(shell.max.Z + paper, abs=0.01)


def passing_report(params):
    return {"valid": True, "unmeasured_hardware": ["board.pcb_length"], "gates": []}


def failing_report(params):
    return {"valid": False, "unmeasured_hardware": [], "gates": [{"gate": 5, "passed": False}]}


def test_cli_validate_writes_the_report_and_fails_when_a_gate_fails(project, capsys, monkeypatch):
    monkeypatch.setattr(validation_module, "validate", failing_report)
    assert main(["--root", str(project), "validate"]) == 1
    printed = json.loads(capsys.readouterr().out)
    saved = json.loads((project / REPORT_FILE).read_text(encoding="utf-8"))
    assert printed == saved
    assert saved["valid"] is False and len(saved["parameters_hash"]) == 64


def test_cli_export_refuses_to_write_files_for_a_model_that_fails_a_gate(
    project, capsys, monkeypatch
):
    monkeypatch.setattr(validation_module, "validate", failing_report)
    assert main(["--root", str(project), "export"]) == 1
    assert json.loads(capsys.readouterr().out)["valid"] is False
    assert not (project / EXPORT_FOLDER).exists()


def test_cli_export_writes_into_dist_after_a_passing_validation(project, capsys, monkeypatch):
    monkeypatch.setattr(validation_module, "validate", passing_report)
    assert main(["--root", str(project), "export"]) == 0
    result = json.loads(capsys.readouterr().out)
    manifest = json.loads((project / EXPORT_FOLDER / MANIFEST).read_text(encoding="utf-8"))
    assert len(result["files"]) == len(manifest["artifacts"]) + 1
    assert manifest["metadata"]["unmeasured_hardware"] == ["board.pcb_length"]
    open_count = len(hardware_dimensions(HubParameters()))
    assert (
        f"{open_count} hardware dimensions are not measured" in manifest["metadata"]["validation"]
    )
    assert manifest["metadata"]["parameters"]["case"]["port_socket"] == "com"
    assert manifest["metadata"]["parameters"]["case"]["shell_wall"] == 3.0


def test_cli_preview_writes_into_the_preview_folder(project, capsys):
    assert main(["--root", str(project), "preview"]) == 0
    files = json.loads(capsys.readouterr().out)["files"]
    assert len(files) == 11
    assert (project / PREVIEW_FOLDER / "preview_front.png").exists()
