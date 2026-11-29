"""Each gate passes on the nominal model and fails on a deliberately broken one."""

from dataclasses import replace

import pytest
from build123d import Box, Cylinder, Pos, Rot

import chillmate_case.back as back_module
import chillmate_case.body as body_module
import chillmate_case.validation as validation_module
from chillmate_case._shapes import box
from chillmate_case.assembly import (
    PRINTED_PARTS,
    REFERENCE_SOLIDS,
    assembly,
    build_model,
    exploded,
)
from chillmate_case.parameters import (
    BackParameters,
    HubParameters,
    StandParameters,
    hardware_dimensions,
)
from chillmate_case.validation import (
    MODEL_GATES,
    GateFailure,
    check_cable_bay,
    check_clearances,
    check_closed_shell,
    check_insertion,
    check_keyholes,
    check_printability,
    check_retention,
    check_solids,
    check_stability,
    check_walls,
    run_gates,
    run_variant,
    single_move,
    validate,
)

# The three single moves that failed before the fix, each with the gap or the rule it broke.
ONCE_FAILING_MOVES = (
    ("board.component_height", -1),
    ("board.header_row_spacing", 1),
    ("usb_plug.cable_diameter", -1),
)


@pytest.fixture(scope="module")
def model():
    return build_model(HubParameters())


def sampled_single_moves(params):
    return {
        f"{name}_{direction:+d}": single_move(params, name, direction)
        for name, direction in ONCE_FAILING_MOVES
    }


@pytest.fixture(scope="module")
def report():
    # All 66 single moves take three minutes; `chillmate-case validate` runs them.
    with pytest.MonkeyPatch.context() as patch:
        patch.setattr(validation_module, "single_moves", sampled_single_moves)
        return validate(HubParameters())


def with_printed(model, name, part):
    return replace(model, printed={**model.printed, name: part})


def with_reference(model, name, solid):
    return replace(model, references={**model.references, name: solid})


def in_device(model, x, y, case_z):
    return (x, y, case_z + model.params.stand.floor)


def board_middle_z(model):
    place, board = model.layout, model.params.board
    return in_device(model, 0, 0, place.board_z + board.pcb_length.value / 2)[2]


def bare_tip_middle_z(model):
    """Device Z beside the bare antenna tip: above both clips, below the ceiling."""
    place, antenna = model.layout, model.params.antenna
    return in_device(model, 0, 0, place.antenna_top_z - antenna.tip_length.value / 2)[2]


def test_assembly_holds_every_solid_once_under_its_name(model):
    names = [solid.label for solid in assembly(model).children]
    assert names == [*PRINTED_PARTS, *REFERENCE_SOLIDS]
    assert len(assembly(model).solids()) == len(names)


def test_exploded_arrangement_keeps_the_solids_and_separates_them(model):
    apart = {solid.label: solid for solid in exploded(model).children}
    assert set(apart) == set(model.solids)
    assert apart["back"].volume == pytest.approx(model.printed["back"].volume)
    assert apart["back"].bounding_box().min.Y > model.printed["body"].bounding_box().max.Y
    assert apart["stand"].bounding_box().max.Z < model.printed["body"].bounding_box().min.Z


def test_every_gate_passes_on_the_nominal_model(model):
    results = run_gates(model)
    assert [entry["gate"] for entry in results] == [number for number, _, _ in MODEL_GATES]
    assert {entry["gate"]: entry.get("error") for entry in results if not entry["passed"]} == {}


def test_report_is_valid_lists_all_eleven_checks_and_admits_what_is_unmeasured(report):
    assert report["valid"] is True
    assert [entry["gate"] for entry in report["gates"]] == list(range(1, 12))
    assert report["unmeasured_hardware"] == list(hardware_dimensions(HubParameters()))
    assert "37 of 37 hardware dimensions are not measured" in report["scope"]
    assert report["height_budget_mm"]["body_total"] == pytest.approx(213.7)


def test_gate_9_passes_for_the_single_moves_that_once_failed(report):
    singles = report["gates"][8]["measured"]["single_dimensions"]
    assert singles == {"moves": len(ONCE_FAILING_MOVES), "failed": {}}


def test_gate_9_fails_when_one_dimension_alone_breaks_the_fit(monkeypatch):
    # With a wider seat the nominal board still passes between the seats, a wide PCB does not.
    tight = replace(HubParameters(), back=BackParameters(seat_width=1.6))
    error = single_move(tight, "board.pcb_width", 1)
    assert "does not build" in error and "plate seats" in error
    assert single_move(tight, "board.pcb_width", -1) is None
    monkeypatch.setattr(validation_module, "tolerance_variants", lambda params: {})
    monkeypatch.setattr(validation_module, "run_gates", lambda model: [])
    monkeypatch.setattr(
        validation_module, "single_moves", lambda params: {"board.pcb_width_high": error}
    )
    sweep = validate(tight)["gates"][0]
    assert (sweep["gate"], sweep["passed"]) == (9, False)
    assert sweep["error"] == "fails at board.pcb_width_high"


def test_gate_9_rebuilds_and_passes_at_both_ends_of_every_hardware_group(report):
    variants = report["gates"][8]["measured"]["groups"]
    groups, limits = ("board", "antenna", "usb_plug"), ("low", "high")
    assert set(variants) == {f"{group}_{limit}" for group in groups for limit in limits}
    assert all(outcome["passed"] for outcome in variants.values()), variants
    assert variants["usb_plug_low"]["body_height_mm"] < variants["usb_plug_high"]["body_height_mm"]


def test_gate_9_reports_a_design_that_only_fits_the_nominal_board():
    # With a wider seat the nominal board still passes between the seats, a wide one does not.
    tight = replace(HubParameters(), back=BackParameters(seat_width=1.6))
    outcome = run_variant(tight, "board", 1)
    assert outcome["passed"] is False
    assert "does not build" in outcome["error"]
    assert "plate seats" in outcome["error"]


def test_gate_1_rejects_a_part_that_fell_into_two_solids(model):
    two_solids = box((0, 5), (0, 5), (0, 5)) + box((20, 25), (0, 5), (0, 5))
    with pytest.raises(GateFailure, match="stand: 2 solids"):
        check_solids(with_printed(model, "stand", two_solids))


def test_gate_2_rejects_a_board_closer_to_the_wall_than_the_board_gap(model):
    nearer = Pos(0, -0.2, 0) * model.references["board"]
    with pytest.raises(GateFailure, match=r"board/body: gap 0\.2000 mm, required 0\.4000"):
        check_clearances(with_reference(model, "board", nearer))


def test_gate_2_rejects_printed_parts_that_intersect(model):
    shifted = Pos(0.3, 0, 0) * model.printed["back"]
    with pytest.raises(GateFailure, match="body/back: the solids intersect"):
        check_clearances(with_printed(model, "back", shifted))


def test_gate_2_rejects_a_fit_with_less_play_than_the_printed_gap(model):
    # 0.05 mm off centre leaves 0.20 mm on one side: no overlap, but not the stated play.
    off_center = Pos(0.05, 0, 0) * model.printed["stand"]
    with pytest.raises(GateFailure, match="body/stand: moved"):
        check_clearances(with_printed(model, "stand", off_center))


def test_gate_3_rejects_a_bar_across_the_way_in(model):
    middle = board_middle_z(model)
    bar = box((-20, 20), (13, 15), (middle - 2, middle + 2))
    with pytest.raises(GateFailure, match="board: .* lies behind fitted parts"):
        check_insertion(with_printed(model, "body", model.printed["body"] + bar))


def test_gate_3_rejects_a_clip_that_closes_further_than_its_snap(model):
    place, antenna = model.layout, model.params.antenna
    _, axis_y, sleeve_z = in_device(model, *place.antenna_origin)
    middle = sleeve_z + antenna.sleeve_length.value / 2
    behind_sleeve = box((-3, 3), (axis_y + 3, axis_y + 5), (middle - 2, middle + 2))
    with pytest.raises(GateFailure, match="antenna: .* lies behind fitted parts"):
        check_insertion(with_printed(model, "body", model.printed["body"] + behind_sleeve))


def test_gate_3_reports_the_strain_of_both_snap_fits(model):
    measured = check_insertion(model)
    limit = measured["maximum_snap_strain"]
    assert 0 < measured["antenna"]["snap_strain"] < limit
    assert 0 < measured["back"]["snap_strain"] < limit
    assert measured["antenna"]["blocked_mm"] >= model.params.case.clip_snap


def test_gate_4_rejects_a_fin_thinner_than_the_minimum_wall(model):
    place, middle = model.layout, bare_tip_middle_z(model)
    fin = box(
        (-0.5, 0.5), (place.front_inner_y - 0.5, place.front_inner_y + 5), (middle - 8, middle + 8)
    )
    with pytest.raises(GateFailure, match=r"body: wall 1\.000 mm"):
        check_walls(with_printed(model, "body", model.printed["body"] + fin))


@pytest.mark.parametrize(
    "drill",
    [
        Pos(0, -15, 100) * Rot(90, 0, 0) * Cylinder(1.5, 12),
        Pos(24, 6, 100) * Rot(0, 90, 0) * Cylinder(1.5, 12),
    ],
    ids=["front", "side"],
)
def test_gate_5_rejects_a_hole_in_the_front_or_a_side(model, drill):
    with pytest.raises(GateFailure, match="open to the front, a side or the top"):
        check_closed_shell(with_printed(model, "body", model.printed["body"] - drill))


def test_gate_6_rejects_a_keyhole_in_the_antenna_zone(model):
    raised = Pos(0, 0, 30) * model.printed["back"]
    with pytest.raises(GateFailure, match="antenna zone starts at"):
        check_keyholes(with_printed(model, "back", raised))


def test_gate_6_rejects_a_keyhole_whose_head_pocket_is_filled(model):
    place = model.layout
    _, _, seat_z = in_device(model, 0, 0, place.keyhole_seat_zs[0])
    plug = box((-3, 3), (place.back_inner_y - 3, place.back_inner_y - 1), (seat_z - 3, seat_z + 3))
    with pytest.raises(GateFailure, match="screw in the keyhole seat intersects back"):
        check_keyholes(with_printed(model, "back", model.printed["back"] + plug))


def test_gate_6_rejects_a_slot_as_wide_as_the_screw_head(model):
    place, back = model.layout, model.params.back
    _, _, seat_z = in_device(model, 0, 0, place.keyhole_seat_zs[0])
    wide_slot = box(
        (-back.keyhole_head / 2, back.keyhole_head / 2),
        (place.back_inner_y - 0.1, model.params.case.depth / 2 + 1),
        (seat_z - back.keyhole_travel, seat_z + back.keyhole_slot / 2),
    )
    with pytest.raises(GateFailure, match="nothing holds the screw head"):
        check_keyholes(with_printed(model, "back", model.printed["back"] - wide_slot))


def test_gate_6_rejects_a_third_opening_in_the_back_face(model):
    extra = Pos(0, model.params.case.depth / 2, 30) * Rot(90, 0, 0) * Cylinder(2, 10)
    with pytest.raises(GateFailure, match="3 openings"):
        check_keyholes(with_printed(model, "back", model.printed["back"] - extra))


def test_gate_7_rejects_a_bay_that_serves_only_one_socket(model):
    place = model.layout
    # A block where the strain relief of a plug in the COM socket hangs.
    x, y, z = in_device(model, *place.usb_plug_origin(-1)[:2], place.relief_bottom_z)
    in_the_other_bay = box((x - 4, x + 4), (y - 2, y + 2), (z + 5, z + 10))
    with pytest.raises(GateFailure, match="usb_plug@com/body"):
        check_cable_bay(with_printed(model, "body", model.printed["body"] + in_the_other_bay))


def test_gate_8_rejects_a_shelf_that_hangs_in_the_air(model):
    place, middle = model.layout, bare_tip_middle_z(model)
    shelf = box((-5, 5), (place.front_inner_y - 0.5, place.front_inner_y + 8), (middle, middle + 2))
    with pytest.raises(GateFailure, match="body: a level face spans inf mm"):
        check_printability(with_printed(model, "body", model.printed["body"] + shelf))


def test_gate_8_rejects_an_overhang_steeper_than_the_limit(model):
    place, middle = model.layout, bare_tip_middle_z(model)
    leaning = Pos(0, place.front_inner_y + 4, middle) * Rot(-60, 0, 0) * Box(10, 2, 12)
    with pytest.raises(GateFailure, match="body: .* mm2 overhang by more than 45"):
        check_printability(with_printed(model, "body", model.printed["body"] + leaning))


def test_gate_8_rejects_a_part_without_a_flat_face_on_the_bed(model):
    ball_foot = (
        model.printed["stand"]
        - box((-60, 60), (-60, 60), (-1, 0.3))
        + box((-1, 1), (-1, 1), (0, 0.5))
    )
    with pytest.raises(GateFailure, match="stand: only .* mm2 lie flat on the bed"):
        check_printability(with_printed(model, "stand", ball_foot))


def test_stand_check_rejects_a_foot_that_is_too_small():
    small_foot = replace(HubParameters(), stand=StandParameters(margin=3.0, top_radius=2.0))
    with pytest.raises(GateFailure, match="the device tips to the"):
        check_stability(build_model(small_foot))


def test_stand_check_rejects_a_pocket_too_shallow_to_hold_the_loose_body():
    # The 6 mm pocket of the first design: the body turns out of it without touching.
    shallow = replace(HubParameters(), stand=StandParameters(pocket_depth=6.0))
    with pytest.raises(GateFailure, match="the tower leaves the stand"):
        check_stability(build_model(shallow))


def test_stand_check_lets_the_body_lean_in_the_pocket_before_the_device_tips(model):
    measured = check_stability(model)
    needed = model.params.stand.minimum_tip_angle_deg
    for side in ("front", "back", "left", "right"):
        assert 0 < measured[side]["tower_lean_deg"] < 5, side
        assert measured[side]["tip_angle_deg"] >= needed, side


def test_gate_11_finds_a_holder_in_every_held_direction(model):
    measured = check_retention(model)
    assert measured["back"]["+Y"] == "body"
    assert measured["board"]["+Y"] == "back"
    assert set(measured["board"].values()) == {"body", "back"}
    assert set(measured["antenna"]) == {"+X", "-X", "+Y", "-Y", "-Z"}
    assert set(measured["body"].values()) == {"stand"}


def no_clips(place):
    return []


def one_hook_instead(place):
    return back_module._hooks(place)[0]


@pytest.mark.parametrize(
    ("module", "feature", "stand_in", "message"),
    [
        (body_module, "_catch", body_module._guide, r"back: moved 0\.8 mm toward \+Y"),
        (back_module, "_retainer", one_hook_instead, r"board: moved 0\.8 mm toward \+Y"),
        (body_module, "_rail", body_module._guide, r"board: moved 0\.8 mm toward \+X"),
        (body_module, "_top_stop", body_module._guide, r"board: moved 0\.8 mm toward \+Z"),
        (body_module, "_bottom_stop", body_module._guide, r"board: moved 0\.8 mm toward -Z"),
        (body_module, "_sleeve_clips", no_clips, r"antenna: moved 0\.8 mm toward \+Y"),
    ],
    ids=["catches", "retainers", "rails", "top stops", "bottom stops", "clips"],
)
def test_gate_11_rejects_a_model_that_lost_what_holds_a_part(
    monkeypatch, module, feature, stand_in, message
):
    # The feature is replaced by a copy of a harmless one, so the part still builds.
    monkeypatch.setattr(module, feature, stand_in)
    with pytest.raises(GateFailure, match=message):
        check_retention(build_model(HubParameters()))


def test_a_failing_gate_makes_the_run_report_it_and_carry_on(model):
    drilled = model.printed["body"] - Pos(0, -15, 100) * Rot(90, 0, 0) * Cylinder(1.5, 12)
    results = {entry["gate"]: entry for entry in run_gates(with_printed(model, "body", drilled))}
    assert results[5]["passed"] is False
    assert "open to the front" in results[5]["error"]
    assert results[6]["passed"] is True
