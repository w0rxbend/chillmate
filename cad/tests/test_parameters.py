from dataclasses import FrozenInstanceError, replace
from math import inf, nan

import pytest

from chillmate_case.parameters import (
    AntennaParameters,
    BaseParameters,
    BoardParameters,
    CaseParameters,
    HubParameters,
    ManufacturingParameters,
    UsbPlugParameters,
    at_tolerance_limit,
    hardware_dimensions,
    with_one_at_limit,
)

OWNER_REQUESTS = {
    1: {"board.pcb_length", "board.pcb_width"},
    2: {"board.pcb_thickness"},
    3: {"board.component_height"},
    4: {"board.pin_length_below_pcb"},
    5: {"board.usb_span", "board.usb_socket_height", "board.usb_overhang"},
    6: {"antenna.sleeve_length", "antenna.sleeve_diameter"},
    7: {"antenna.tip_length"},
    8: {"antenna.cable_length", "antenna.cable_diameter"},
    9: {"board.antenna_plug_height"},
    10: {"board.antenna_plug_from_end", "board.antenna_plug_from_left_edge"},
    11: {"usb_plug.body_length", "usb_plug.body_width", "usb_plug.body_thickness"},
}


def with_value(group, name, value):
    return replace(group, **{name: replace(getattr(group, name), value=value)})


def test_no_nominal_dimension_claims_to_be_measured():
    for name, dimension in hardware_dimensions(HubParameters()).items():
        assert dimension.evidence != "measured", name
        assert dimension.source.strip(), name
        assert dimension.measure.strip(), name


def test_each_owner_request_maps_to_its_named_parameters():
    by_request = {}
    for name, dimension in hardware_dimensions(HubParameters()).items():
        if dimension.request is not None:
            by_request.setdefault(dimension.request, set()).add(name)
    assert by_request == OWNER_REQUESTS


def test_parameters_are_frozen():
    params = HubParameters()
    with pytest.raises(FrozenInstanceError):
        params.board.pcb_length.value = 60
    with pytest.raises(FrozenInstanceError):
        params.manufacturing.board_gap = 1


@pytest.mark.parametrize("value", [inf, -inf, nan, True, "57,2"])
def test_dimension_rejects_a_value_that_is_not_a_finite_number(value):
    with pytest.raises(ValueError, match="value must be a finite number"):
        replace(BoardParameters().pcb_length, value=value)


@pytest.mark.parametrize("value", [0, -1])
def test_board_rejects_a_size_that_is_not_positive_and_names_it(value):
    with pytest.raises(ValueError, match="pcb_length must be positive"):
        with_value(BoardParameters(), "pcb_length", value)


def test_signed_distances_may_be_negative_and_module_may_end_flush():
    board = with_value(BoardParameters(), "usb_overhang", -0.3)
    assert with_value(board, "antenna_plug_from_end", -2.0).antenna_plug_from_end.value == -2
    flush = with_value(board, "module_overhang", 0)
    assert flush.overall_length == flush.pcb_length.value
    with pytest.raises(ValueError, match="module_overhang"):
        with_value(BoardParameters(), "module_overhang", -1)


@pytest.mark.parametrize(
    "changes",
    [{"tolerance": -0.1}, {"tolerance": nan}, {"source": " "}, {"measure": ""}, {"evidence": "ok"}],
)
def test_dimension_rejects_missing_provenance_and_bad_tolerance(changes):
    with pytest.raises(ValueError):
        replace(BoardParameters().pcb_length, **changes)


@pytest.mark.parametrize(
    ("name", "value", "message"),
    [
        ("usb_span", 15.0, "usb_span"),
        ("usb_overhang", 8.0, "usb_overhang"),
        ("module_overhang", 26.0, "module_overhang"),
        ("antenna_plug_from_end", -7.0, "antenna plug"),
        ("antenna_plug_from_left_edge", 30.0, "antenna plug"),
    ],
)
def test_board_rejects_dimensions_that_contradict_each_other(name, value, message):
    with pytest.raises(ValueError, match=message):
        with_value(BoardParameters(), name, value)


def test_antenna_plug_beside_the_overhanging_module_is_rejected():
    board = BoardParameters()
    beside_module = replace(board.antenna_plug_from_left_edge, value=2.0)
    beyond_pcb = replace(board.antenna_plug_from_end, value=-3.0)
    with pytest.raises(ValueError, match="antenna plug"):
        replace(board, antenna_plug_from_left_edge=beside_module, antenna_plug_from_end=beyond_pcb)


def test_antenna_cable_may_not_bend_tighter_than_the_owner_limit():
    assert with_value(AntennaParameters(), "cable_bend_radius", 6.0).cable_bend_radius.value == 6
    with pytest.raises(ValueError, match="cable_bend_radius"):
        with_value(AntennaParameters(), "cable_bend_radius", 5.9)


def test_usb_cable_thicker_than_its_plug_is_rejected():
    with pytest.raises(ValueError, match="cable_diameter"):
        with_value(UsbPlugParameters(), "cable_diameter", 7.0)


@pytest.mark.parametrize(
    ("name", "value"),
    [
        ("nozzle_diameter", 0),
        ("printed_part_gap", 0.19),
        ("printed_part_gap", 0.31),
        ("board_gap", 0.29),
        ("board_gap", 0.51),
        ("minimum_wall", 1.5),
        ("maximum_overhang_deg", 46),
        ("maximum_bridge", 41),
        ("maximum_bridge", nan),
    ],
)
def test_print_rules_outside_the_owner_decisions_are_rejected(name, value):
    with pytest.raises(ValueError, match=name):
        ManufacturingParameters(**{name: value})


@pytest.mark.parametrize(
    ("name", "value"), [("printed_part_gap", 0.2), ("printed_part_gap", 0.3), ("board_gap", 0.5)]
)
def test_print_rules_accept_the_ends_of_the_owner_ranges(name, value):
    assert getattr(ManufacturingParameters(**{name: value}), name) == value


def test_shell_wall_thinner_than_the_minimum_wall_is_rejected():
    with pytest.raises(ValueError, match="shell_wall"):
        HubParameters(case=CaseParameters(shell_wall=1.5))


def test_derived_values_follow_their_dimensions():
    board = BoardParameters()
    assert board.usb_socket_pitch == pytest.approx(11.94)
    assert board.overall_length == pytest.approx(63.39)
    assert with_value(board, "usb_span", 21.0).usb_socket_pitch == pytest.approx(12.06)


@pytest.mark.parametrize(("direction", "expected"), [(-1, 56.95), (1, 57.35)])
def test_tolerance_limit_moves_every_dimension_by_its_tolerance(direction, expected):
    board = at_tolerance_limit(BoardParameters(), direction)
    assert board.pcb_length.value == pytest.approx(expected)
    assert board.pcb_length.evidence == "manufacturer"
    assert board.header_pitch.value == 2.54


def test_one_dimension_moves_alone_to_its_tolerance_limit():
    params = HubParameters()
    moved = with_one_at_limit(params, "board.header_row_spacing", 1)
    assert moved.board.header_row_spacing.value == pytest.approx(25.5)
    assert moved.board.header_row_spacing.evidence == "manufacturer"
    unmoved = replace(moved.board, header_row_spacing=params.board.header_row_spacing)
    assert unmoved == params.board
    assert (moved.antenna, moved.usb_plug) == (params.antenna, params.usb_plug)


def test_a_part_taller_than_the_stated_tallest_part_does_not_stop_the_build():
    # One caliper reading may land below another; the layout then uses the taller of the two.
    low = with_one_at_limit(HubParameters(), "board.component_height", -1)
    assert low.board.component_height.value < low.board.usb_socket_height.value


def test_no_guess_or_typical_value_is_tagged_as_manufacturer_data():
    dimensions = hardware_dimensions(HubParameters())
    assert dimensions["board.usb_overhang"].evidence == "guess"
    assert dimensions["board.antenna_plug_height"].evidence == "typical"
    assert dimensions["antenna.cable_bend_radius"].evidence == "typical"


def test_design_values_must_be_positive_and_name_the_field():
    with pytest.raises(ValueError, match="shell_wall must be positive"):
        CaseParameters(shell_wall=0)
    with pytest.raises(ValueError, match="thickness must be positive"):
        BaseParameters(thickness=-1)


def test_a_corner_ratio_of_one_half_leaves_no_flat_wall():
    with pytest.raises(ValueError, match="corner_ratio"):
        CaseParameters(corner_ratio=0.5)


def test_a_keyhole_slot_as_wide_as_the_head_is_rejected():
    with pytest.raises(ValueError, match="keyhole_slot"):
        BaseParameters(keyhole_slot=9.0)


@pytest.mark.parametrize(
    "thin",
    [
        {"case": CaseParameters(rib=1.2)},
        {"case": CaseParameters(roof=1.2)},
        {"base": BaseParameters(m2_boss=4.0)},
        {"base": BaseParameters(thickness=1.2)},
    ],
)
def test_every_printed_wall_respects_the_minimum_wall(thin):
    with pytest.raises(ValueError, match="minimum_wall"):
        HubParameters(**thin)


def test_a_countersink_that_cannot_hold_the_m2_head_is_rejected():
    with pytest.raises(ValueError, match="m2_pocket"):
        HubParameters(base=BaseParameters(m2_pocket=2.6))


def test_a_countersink_that_leaves_a_thin_floor_is_rejected():
    with pytest.raises(ValueError, match="countersink"):
        HubParameters(base=BaseParameters(thickness=2.2))
