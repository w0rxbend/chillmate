from dataclasses import replace
from math import pi, sqrt

import pytest

from chillmate_case.parameters import (
    AntennaParameters,
    BoardParameters,
    UsbPlugParameters,
    at_tolerance_limit,
)
from chillmate_case.references import build_antenna, build_board, build_usb_plug

# OCCT pads a bounding box by about 1e-7 mm.
BOX_TOLERANCE = 1e-5
TOLERANCE_LIMITS = pytest.mark.parametrize("limit", [None, -1, 1], ids=["nominal", "low", "high"])


def at_limit(group, limit):
    return group if limit is None else at_tolerance_limit(group, limit)


def with_value(group, name, value):
    return replace(group, **{name: replace(getattr(group, name), value=value)})


def spans(solid):
    box = solid.bounding_box()
    return (box.min.X, box.max.X), (box.min.Y, box.max.Y), (box.min.Z, box.max.Z)


def assert_spans(solid, x, y, z):
    for measured, expected in zip(spans(solid), (x, y, z), strict=True):
        assert measured == pytest.approx(expected, abs=BOX_TOLERANCE)


@TOLERANCE_LIMITS
@pytest.mark.parametrize(
    ("label", "build", "group"),
    [
        ("board", build_board, BoardParameters()),
        ("antenna", build_antenna, AntennaParameters()),
        ("usb_plug", build_usb_plug, UsbPlugParameters()),
    ],
)
def test_reference_is_one_closed_labelled_solid(label, build, group, limit):
    solid = build(at_limit(group, limit))
    assert len(solid.solids()) == 1
    assert solid.is_valid and solid.is_manifold
    assert solid.volume > 0
    assert solid.label == label


@TOLERANCE_LIMITS
def test_board_box_follows_its_parameters(limit):
    board = at_limit(BoardParameters(), limit)
    half_width = max(
        board.pcb_width.value / 2,
        (board.header_row_spacing.value + board.header_pitch.value) / 2,
    )
    plug_end = (
        board.pcb_length.value - board.antenna_plug_from_end.value + board.antenna_plug_length.value
    )
    assert_spans(
        build_board(board),
        x=(-half_width, half_width),
        y=(
            -board.pcb_thickness.value - board.pin_length_below_pcb.value,
            max(
                board.component_height.value,
                board.usb_socket_height.value,
                board.module_height.value,
                board.antenna_plug_height.value,
            ),
        ),
        z=(min(0, -board.usb_overhang.value), max(board.overall_length, plug_end)),
    )


def test_board_with_a_flush_module_ends_at_the_pcb_edge():
    board = with_value(BoardParameters(), "module_overhang", 0)
    board = with_value(board, "antenna_plug_from_end", 10.0)
    solid = build_board(board)
    assert len(solid.solids()) == 1
    assert solid.bounding_box().max.Z == pytest.approx(board.pcb_length.value, abs=BOX_TOLERANCE)


def test_antenna_plug_measured_from_the_left_edge_lands_at_positive_x():
    board = with_value(BoardParameters(), "antenna_plug_height", 5.0)
    board = with_value(board, "antenna_plug_from_left_edge", 4.0)
    solid = build_board(board)
    plug_x = board.pcb_width.value / 2 - 4.0
    plug_z = board.pcb_length.value - board.antenna_plug_from_end.value
    above_other_parts = board.component_height.value + 1.0
    assert solid.is_inside((plug_x, above_other_parts, plug_z))
    assert not solid.is_inside((-plug_x, above_other_parts, plug_z))


def test_usb_sockets_sit_one_pitch_apart_at_the_usb_end():
    board = with_value(BoardParameters(), "usb_socket_height", 3.26)
    board = with_value(board, "usb_overhang", 1.0)
    solid = build_board(board)
    below_pcb_edge = -0.5
    for side in (-1, 1):
        assert solid.is_inside((side * board.usb_socket_pitch / 2, 1.0, below_pcb_edge))
    assert not solid.is_inside((0, 1.0, below_pcb_edge))


@TOLERANCE_LIMITS
def test_antenna_box_follows_its_parameters(limit):
    antenna = at_limit(AntennaParameters(), limit)
    radius, cable = antenna.cable_bend_radius.value, antenna.cable_diameter.value
    leg = (antenna.cable_length.value - 5 * pi * radius / 3) / 2
    reach = radius + cable / 2
    thickest = max(antenna.sleeve_diameter.value, cable) / 2
    assert_spans(
        build_antenna(antenna),
        x=(-reach, reach),
        y=(-thickest, thickest),
        z=(
            -(sqrt(3) * radius + leg + reach),
            antenna.sleeve_length.value + antenna.tip_length.value,
        ),
    )


def test_stowed_cable_is_exactly_as_long_as_the_cable():
    antenna = AntennaParameters()
    cable_area = pi * antenna.cable_diameter.value**2 / 4
    sleeve_area = pi * antenna.sleeve_diameter.value**2 / 4
    expected = (
        cable_area * (antenna.cable_length.value + antenna.tip_length.value)
        + sleeve_area * antenna.sleeve_length.value
    )
    assert build_antenna(antenna).volume == pytest.approx(expected, rel=1e-6)


def test_cable_too_short_for_the_loop_is_rejected():
    with pytest.raises(ValueError, match="cable_length"):
        build_antenna(with_value(AntennaParameters(), "cable_length", 30.0))


@TOLERANCE_LIMITS
def test_usb_plug_box_follows_its_parameters(limit):
    plug = at_limit(UsbPlugParameters(), limit)
    half_width, half_thickness = plug.body_width.value / 2, plug.body_thickness.value / 2
    solid = build_usb_plug(plug)
    assert_spans(
        solid,
        x=(-half_width, half_width),
        y=(-half_thickness, plug.cable_bend_radius.value + plug.cable_diameter.value / 2),
        z=(-plug.drop_below_mouth, -plug.mouth_gap.value),
    )
