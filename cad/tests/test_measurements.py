import json
from pathlib import Path

import pytest

from chillmate_case.cli import main
from chillmate_case.measurements import (
    MEASUREMENTS_FILE,
    READING_TOLERANCE,
    Reading,
    apply_readings,
    load_parameters,
    read_measurements,
    unmeasured,
)
from chillmate_case.parameters import HubParameters, hardware_dimensions

PROJECT = Path(__file__).resolve().parents[1]
HEADER = "schema_version: 1\nunits: mm\nmeasurements:\n"


def project_with(tmp_path, text):
    path = tmp_path / MEASUREMENTS_FILE
    path.parent.mkdir(parents=True)
    path.write_text(text, encoding="utf-8")
    return tmp_path


def requested_names():
    dimensions = hardware_dimensions(HubParameters())
    return {name for name, dimension in dimensions.items() if dimension.request is not None}


def test_reading_replaces_the_nominal_value_and_marks_it_measured(tmp_path):
    root = project_with(
        tmp_path, HEADER + "  board.pcb_length: {value: 57.3, source: 'calipers, 3 readings'}\n"
    )
    params = load_parameters(root)
    assert params.board.pcb_length.value == 57.3
    assert params.board.pcb_length.evidence == "measured"
    assert params.board.pcb_length.source == "calipers, 3 readings"
    assert params.board.pcb_width == HubParameters().board.pcb_width


def test_reading_without_a_band_gets_the_caliper_band_not_the_band_of_the_guess(tmp_path):
    root = project_with(
        tmp_path, HEADER + "  usb_plug.body_length: {value: 20.0, source: calipers}\n"
    )
    assert HubParameters().usb_plug.body_length.tolerance == 10.0
    assert load_parameters(root).usb_plug.body_length.tolerance == READING_TOLERANCE


def test_reading_may_state_its_own_tolerance(tmp_path):
    root = project_with(
        tmp_path,
        HEADER + "  antenna.sleeve_length: {value: 29.4, tolerance: 0.2, source: calipers}\n",
    )
    assert load_parameters(root).antenna.sleeve_length.tolerance == 0.2


def test_entries_without_a_value_leave_the_nominal_parameters(tmp_path):
    text = HEADER + "  board.pcb_length:\n    value:\n    source:\n  board.pcb_width:\n"
    assert load_parameters(project_with(tmp_path, text)) == HubParameters()


@pytest.mark.parametrize("text", ["schema_version: 1\nunits: mm\n", HEADER, HEADER + "  # none\n"])
def test_file_without_any_entry_is_valid(tmp_path, text):
    assert load_parameters(project_with(tmp_path, text)) == HubParameters()


def test_shipped_file_loads_and_lists_every_requested_measurement():
    load_parameters(PROJECT)
    text = (PROJECT / MEASUREMENTS_FILE).read_text(encoding="utf-8")
    assert all(f"  {name}:" in text for name in requested_names())


def test_readme_table_names_every_requested_parameter():
    readme = (PROJECT / "README.md").read_text(encoding="utf-8")
    assert all(f"`{name}`" in readme for name in requested_names())


@pytest.mark.parametrize(
    ("entry", "message"),
    [
        ("board.pcb_lenght: {value: 57.3, source: calipers}", "board.pcb_lenght"),
        ("manufacturing.board_gap: {value: 0.4, source: calipers}", "manufacturing.board_gap"),
        ("board.pcb_length: {value: '57,3', source: calipers}", "board.pcb_length.value"),
        ("board.pcb_length: {value: yes, source: calipers}", "board.pcb_length.value"),
        ("board.pcb_length: {value: .nan, source: calipers}", "board.pcb_length.value"),
        ("board.pcb_length: {value: -57.3, source: calipers}", "pcb_length must be positive"),
        ("board.pcb_length: {value: 57.3}", "board.pcb_length.source"),
        ("board.pcb_length: {value: 57.3, source: 2026}", "board.pcb_length.source"),
        ("board.pcb_length: {value: 57.3, tolerance: -1, source: c}", "tolerance"),
        ("board.pcb_length: {vlaue: 57.3, source: calipers}", "board.pcb_length"),
        ("board.pcb_length: 57.3", "board.pcb_length"),
    ],
)
def test_bad_entry_is_rejected_and_named(tmp_path, entry, message):
    with pytest.raises(ValueError, match=message):
        load_parameters(project_with(tmp_path, HEADER + f"  {entry}\n"))


@pytest.mark.parametrize(
    "text",
    [
        "schema_version: 2\nunits: mm\n",
        "schema_version: 1\nunits: inch\n",
        "schema_version: 1\nunits: mm\nmeasurments: {}\n",
        "schema_version: 1\nunits: mm\nmeasurements: [1, 2]\n",
        "- just\n- a list\n",
        "schema_version: [1\n",
        HEADER
        + "  board.pcb_thickness: {value: 1.2, source: c}\n"
        + "  board.pcb_thickness: {value: 1.9, source: c}\n",
    ],
)
def test_malformed_file_is_rejected(tmp_path, text):
    with pytest.raises(ValueError, match="measurements.yaml"):
        read_measurements(project_with(tmp_path, text) / MEASUREMENTS_FILE)


def test_readings_of_one_group_are_checked_together():
    # Alone, the wider socket would no longer fit twice into the nominal span.
    in_file_order = {
        "board.usb_socket_width": Reading(10.6, "calipers"),
        "board.usb_span": Reading(22.0, "calipers"),
    }
    board = apply_readings(HubParameters(), in_file_order).board
    assert (board.usb_socket_width.value, board.usb_span.value) == (10.6, 22.0)
    with pytest.raises(ValueError, match="usb_span"):
        apply_readings(HubParameters(), {"board.usb_socket_width": Reading(10.6, "calipers")})


def test_unmeasured_lists_every_hardware_dimension_with_the_requests_first():
    still_open = unmeasured(HubParameters())
    assert len(still_open) == len(hardware_dimensions(HubParameters()))
    requests = [entry["request"] for entry in still_open]
    numbered = [request for request in requests if request is not None]
    assert numbered == sorted(numbered) and requests[: len(numbered)] == numbered
    assert still_open[0]["parameter"] == "board.pcb_length"
    assert still_open[0]["measure"].startswith("Bare PCB")


def test_measured_dimension_leaves_the_unmeasured_list():
    params = apply_readings(HubParameters(), {"board.pcb_length": Reading(57.3, "calipers")})
    assert "board.pcb_length" not in {entry["parameter"] for entry in unmeasured(params)}
    assert len(unmeasured(params)) == len(unmeasured(HubParameters())) - 1


def test_cli_prints_the_parameter_tree_with_readings_applied(tmp_path, capsys):
    root = project_with(
        tmp_path, HEADER + "  board.pcb_thickness: {value: 1.2, source: calipers}\n"
    )
    assert main(["--root", str(root), "parameters"]) == 0
    tree = json.loads(capsys.readouterr().out)
    assert tree["board"]["pcb_thickness"]["value"] == 1.2
    assert tree["board"]["pcb_thickness"]["evidence"] == "measured"
    assert set(tree) == {"board", "antenna", "usb_plug", "manufacturing", "case", "base"}


def test_cli_lists_unmeasured_dimensions_with_instructions(tmp_path, capsys):
    root = project_with(
        tmp_path, HEADER + "  board.pcb_thickness: {value: 1.2, source: calipers}\n"
    )
    assert main(["--root", str(root), "unmeasured"]) == 0
    still_open = json.loads(capsys.readouterr().out)
    assert "board.pcb_thickness" not in {entry["parameter"] for entry in still_open}
    assert all(entry["measure"] and entry["evidence"] != "measured" for entry in still_open)


@pytest.mark.parametrize("command", ["parameters", "unmeasured"])
def test_cli_fails_with_one_line_when_the_file_is_missing(tmp_path, capsys, command):
    assert main(["--root", str(tmp_path), command]) == 1
    missing = capsys.readouterr()
    assert missing.out == "" and missing.err.startswith("chillmate-case: ")


@pytest.mark.parametrize("command", ["parameters", "unmeasured"])
def test_cli_fails_with_one_line_when_the_file_is_bad(tmp_path, capsys, command):
    root = project_with(tmp_path, HEADER + "  board.pcb_length: {value: 0, source: calipers}\n")
    assert main(["--root", str(root), command]) == 1
    assert "pcb_length must be positive" in capsys.readouterr().err
