"""Each gate passes on the nominal puck and fails on a deliberately broken one."""

from dataclasses import replace

import pytest
from build123d import Cylinder, Pos, Rot
from hub_builders import with_value

import chillmate_case.shell as shell_module
import chillmate_case.validation as validation_module
from chillmate_case._shapes import box
from chillmate_case.assembly import (
    PRINTED_PARTS,
    REFERENCE_SOLIDS,
    assembly,
    build_model,
    exploded,
)
from chillmate_case.parameters import HubParameters, ManufacturingParameters, hardware_dimensions
from chillmate_case.validation import (
    MODEL_GATES,
    GateFailure,
    check_build_volume,
    check_clearances,
    check_closed_shell,
    check_insertion,
    check_keyholes,
    check_port,
    check_printability,
    check_retention,
    check_solids,
    check_walls,
    run_gates,
    run_variant,
    single_move,
    size_range,
    validate,
)

# Nominal moves that must keep fitting. `validate` runs every tolerant dimension.
SAMPLED_MOVES = (
    ("board.pcb_length", -1),
    ("board.pcb_length", 1),
    ("antenna.sleeve_diameter", 1),
)


@pytest.fixture(scope="module")
def model():
    return build_model(HubParameters())


def sampled_single_moves(params):
    return {
        f"{name}_{direction:+d}": single_move(params, name, direction)
        for name, direction in SAMPLED_MOVES
    }


@pytest.fixture
def short_cable():
    """A cable that reaches at its nominal length and at its high end, not at its low end."""
    params = HubParameters()
    return replace(params, antenna=with_value(params.antenna, "cable_length", 65.0))


@pytest.fixture(scope="module")
def report():
    with pytest.MonkeyPatch.context() as patch:
        patch.setattr(validation_module, "single_moves", sampled_single_moves)
        return validate(HubParameters())


def with_printed(model, name, part):
    return replace(model, printed={**model.printed, name: part})


def with_reference(model, name, solid):
    return replace(model, references={**model.references, name: solid})


def test_assembly_holds_every_solid_once_under_its_name(model):
    names = [solid.label for solid in assembly(model).children]
    assert names == [*PRINTED_PARTS, *REFERENCE_SOLIDS]
    assert len(assembly(model).solids()) == len(names)


def test_exploded_arrangement_lifts_the_shell_and_drops_the_base(model):
    apart = {solid.label: solid for solid in exploded(model).children}
    assert set(apart) == set(model.solids)
    assert apart["shell"].volume == pytest.approx(model.printed["shell"].volume)
    assert apart["shell"].bounding_box().min.Z > model.printed["shell"].bounding_box().max.Z
    assert apart["base"].bounding_box().max.Z < model.printed["base"].bounding_box().min.Z


def test_every_gate_passes_on_the_nominal_model(model):
    results = run_gates(model)
    assert [entry["gate"] for entry in results] == [number for number, _, _ in MODEL_GATES]
    assert {entry["gate"]: entry.get("error") for entry in results if not entry["passed"]} == {}


def test_report_lists_every_gate_and_admits_what_is_unmeasured(report):
    dimensions = hardware_dimensions(HubParameters())
    gates = {entry["gate"]: entry for entry in report["gates"]}
    assert list(gates) == list(range(1, 12))
    assert all(gates[number]["passed"] for number in (*range(1, 9), 10, 11))
    # Every board dimension at its high end at once: the board meets the antenna.
    assert gates[9]["passed"] is False
    assert "board_high" in gates[9]["error"]
    assert report["valid"] is False
    assert report["unmeasured_hardware"] == list(dimensions)
    count = len(dimensions)
    assert f"{count} of {count} hardware dimensions are not measured" in report["scope"]
    assert report["size_mm"]["side"] == 80.5
    assert report["size_mm"]["height"]["total"] == pytest.approx(19.16)


def test_gate_9_passes_for_the_sampled_single_moves(report):
    singles = report["gates"][8]["measured"]["single_dimensions"]
    assert singles == {"moves": len(SAMPLED_MOVES), "failed": {}}


def test_single_move_names_a_shorter_cable_that_cannot_reach(short_cable):
    error = single_move(short_cable, "antenna.cable_length", -1)
    assert error is not None and "does not build" in error and "cable_length" in error
    assert single_move(short_cable, "antenna.cable_length", 1) is None


def test_gate_9_fails_when_one_single_move_fails(short_cable, monkeypatch):
    error = single_move(short_cable, "antenna.cable_length", -1)
    monkeypatch.setattr(validation_module, "tolerance_variants", lambda params: {})
    monkeypatch.setattr(validation_module, "run_gates", lambda model: [])
    monkeypatch.setattr(
        validation_module,
        "single_moves",
        lambda params: {"antenna.cable_length_-1": error},
    )
    sweep = validate(short_cable)["gates"][0]
    assert (sweep["gate"], sweep["passed"]) == (9, False)
    assert sweep["error"] == "fails at antenna.cable_length_-1"


def test_gate_9_rebuilds_both_ends_of_every_hardware_group(report):
    variants = report["gates"][8]["measured"]["groups"]
    groups, limits = ("board", "antenna", "usb_plug"), ("low", "high")
    assert set(variants) == {f"{group}_{limit}" for group in groups for limit in limits}
    board_high = variants["board_high"]
    assert board_high["passed"] is False
    assert "board/antenna: the solids intersect" in board_high["error"]
    assert "antenna:" in board_high["error"] and "lies behind fitted parts" in board_high["error"]
    others = (outcome for name, outcome in variants.items() if name != "board_high")
    assert all(outcome["passed"] for outcome in others)
    assert "side_mm" in variants["antenna_low"] and "height_mm" in variants["antenna_low"]


def test_gate_9_reports_a_cable_that_only_fits_above_its_low_end(short_cable):
    outcome = run_variant(short_cable, "antenna", -1)
    assert outcome["passed"] is False
    assert "does not build" in outcome["error"]
    assert "cable_length" in outcome["error"]


def test_size_range_counts_a_tolerance_limit_that_is_not_valid_as_not_building():
    params = HubParameters()
    thickness = replace(params.board.pcb_thickness, tolerance=2.0)
    loose = replace(params, board=replace(params.board, pcb_thickness=thickness))
    # pcb_thickness at its low end is negative: the whole-group move and the single move fail.
    assert size_range(loose)["do_not_build"] == 2


def test_gate_1_rejects_a_part_that_fell_into_two_solids(model):
    two_solids = box((0, 5), (0, 5), (0, 5)) + box((20, 25), (0, 5), (0, 5))
    with pytest.raises(GateFailure, match="shell: 2 solids"):
        check_solids(with_printed(model, "shell", two_solids))


def test_gate_2_rejects_a_board_closer_to_the_shell_than_the_board_gap(model):
    nearer = Pos(0, 0.3, 0) * model.references["board"]
    with pytest.raises(GateFailure, match=r"board/shell: gap"):
        check_clearances(with_reference(model, "board", nearer))


def test_gate_2_rejects_printed_parts_that_intersect(model):
    raised = Pos(0, 0, 1) * model.printed["base"]
    with pytest.raises(GateFailure, match="shell/base: the solids intersect"):
        check_clearances(with_printed(model, "base", raised))


def test_gate_2_rejects_a_fit_with_less_play_than_the_printed_gap(model):
    off_center = Pos(0.05, 0, 0) * model.printed["base"]
    with pytest.raises(GateFailure, match="shell/base: moved"):
        check_clearances(with_printed(model, "base", off_center))


def test_gate_3_rejects_a_bar_across_the_way_in(model):
    place = model.layout
    bar = box(
        (place.board_x - 20, place.board_x + 20),
        (place.pcb_front_y, place.pcb_back_y),
        (0.2, 1.5),
    )
    with pytest.raises(GateFailure, match="board: .* lies behind fitted parts"):
        check_insertion(with_printed(model, "shell", model.printed["shell"] + bar))


def test_gate_3_reports_the_base_is_clear_to_enter(model):
    assert check_insertion(model)["base"]["blocked_mm"] == 0


def test_gate_4_rejects_a_fin_thinner_than_the_minimum_wall(model):
    half = model.layout.side / 2
    # Sheet 1 mm thick in Y, standing off the side wall. Its two big faces oppose.
    fin = box((half - 4, half + 6), (-0.5, 0.5), (3, 15))
    with pytest.raises(GateFailure, match=r"shell: wall .* mm"):
        check_walls(with_printed(model, "shell", model.printed["shell"] + fin))


def test_gate_5_rejects_a_hole_in_the_roof(model):
    drill = Pos(0, 0, model.layout.height) * Cylinder(1.5, 8)
    opened = model.printed["shell"] - drill
    # One hole joins the inside to the air around the shell, so the pocket passes every side.
    with pytest.raises(GateFailure, match="open to the outside"):
        check_closed_shell(with_printed(model, "shell", opened))


def test_gate_5_rejects_a_hole_in_a_side_wall(model):
    drill = (
        Pos(model.layout.side / 2, 0, model.layout.height / 2) * Rot(0, 90, 0) * Cylinder(1.5, 12)
    )
    opened = model.printed["shell"] - drill
    with pytest.raises(GateFailure, match="open to the outside"):
        check_closed_shell(with_printed(model, "shell", opened))


def test_gate_6_rejects_an_extra_hole_in_the_base(model):
    extra = Pos(0, 0, 1) * Cylinder(2, 4)
    with pytest.raises(GateFailure, match="5 M2 holes"):
        check_keyholes(with_printed(model, "base", model.printed["base"] - extra))


def test_gate_6_rejects_a_keyhole_whose_head_pocket_is_filled(model):
    place, base = model.layout, model.params.base
    x, seat_y = place.keyhole_x, place.keyhole_seat_ys[0]
    plug = box(
        (x - 2, x + 2),
        (seat_y - 2, seat_y + 2),
        (base.thickness, base.thickness + base.keyhole_depth),
    )
    with pytest.raises(GateFailure, match="screw in the keyhole seat intersects base"):
        check_keyholes(with_printed(model, "base", model.printed["base"] + plug))


def test_gate_6_rejects_a_screw_that_meets_the_antenna(model):
    place = model.layout
    origin = place.antenna_origin
    # The reference solid is already placed. Shift its feed point onto the screw.
    shift = (place.keyhole_x - origin[0], place.keyhole_seat_ys[0] - origin[1], -origin[2])
    moved = Pos(*shift) * model.references["antenna"]
    with pytest.raises(GateFailure, match="antenna"):
        check_keyholes(with_reference(model, "antenna", moved))


def test_gate_7_rejects_a_plug_that_does_not_reach_the_socket(model):
    pulled = Pos(0, 3, 0) * model.references["usb_plug"]
    with pytest.raises(GateFailure, match="does not reach"):
        check_port(with_reference(model, "usb_plug", pulled))


def test_gate_8_rejects_a_shell_that_no_longer_lies_on_its_roof(model):
    half, height = model.layout.side / 2 + 1, model.layout.height
    roof = box((-half, half), (-half, half), (height - 0.3, height + 1))
    nub = box((-1, 1), (-1, 1), (height - 0.4, height + 1))
    shaved = model.printed["shell"] - roof + nub
    with pytest.raises(GateFailure, match="shell: only .* mm2 lie flat on the bed"):
        check_printability(with_printed(model, "shell", shaved))


def test_gate_8_rejects_a_ledge_that_is_not_held_at_both_ends(model):
    half = model.layout.side / 2
    ledge = box((half - 0.2, half + 8), (-3, 3), (6, 8))
    with pytest.raises(GateFailure, match="not held at both ends"):
        check_printability(with_printed(model, "shell", model.printed["shell"] + ledge))


def test_gate_10_rejects_a_part_wider_than_the_stated_printer(model):
    tight = replace(
        model.params,
        manufacturing=replace(model.params.manufacturing, build_width=30.0, build_depth=30.0),
    )
    with pytest.raises(GateFailure, match="shell: .* along"):
        check_build_volume(replace(model, params=tight))


def test_manufacturing_build_volume_still_accepts_the_a1_mini():
    assert ManufacturingParameters().build_width == 180.0


def test_gate_11_holds_the_base_the_board_and_the_antenna(model):
    measured = check_retention(model)
    assert set(measured["base"]) == {"+X", "-X", "+Y", "-Y", "+Z", "-Z"}
    assert measured["base"]["-Z"] == "m2_screw"
    assert set(measured["board"]) == {"+X", "-X", "+Y", "-Y", "+Z", "-Z"}
    assert set(measured["antenna"]) == {"+X", "-X", "+Y", "-Y", "+Z", "-Z"}


def test_gate_11_rejects_a_shell_that_lost_its_screw_bosses(monkeypatch):
    monkeypatch.setattr(shell_module, "_screw_bosses", lambda place: [])
    monkeypatch.setattr(shell_module, "_pilot_holes", lambda place: [])
    with pytest.raises(GateFailure, match="base: moved"):
        check_retention(build_model(HubParameters()))


def test_gate_11_rejects_a_shell_that_lost_its_rails(monkeypatch):
    monkeypatch.setattr(shell_module, "_rails", lambda place: [])
    with pytest.raises(GateFailure, match="board: moved"):
        check_retention(build_model(HubParameters()))


def test_a_failing_gate_makes_the_run_report_it_and_carry_on(model):
    drill = Pos(0, 0, model.layout.height) * Cylinder(1.5, 8)
    drilled = with_printed(model, "shell", model.printed["shell"] - drill)
    results = {entry["gate"]: entry for entry in run_gates(drilled)}
    assert results[5]["passed"] is False
    assert "open to the outside" in results[5]["error"]
    assert results[1]["passed"] is True
