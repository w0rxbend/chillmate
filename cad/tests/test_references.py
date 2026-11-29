from dataclasses import replace
from math import pi

import pytest

from chillmate_case.layout import Layout
from chillmate_case.parameters import (
    AntennaParameters,
    BoardParameters,
    HubParameters,
    UsbPlugParameters,
    at_tolerance_limit,
)
from chillmate_case.references import USB_CABLE_STUB, build_antenna, build_board, build_usb_plug

# OCCT pads a bounding box by about 1e-7 mm.
BOX_TOLERANCE = 1e-5
TOLERANCE_LIMITS = pytest.mark.parametrize("limit", [None, -1, 1], ids=["nominal", "low", "high"])


def at_limit(group, limit):
    return group if limit is None else at_tolerance_limit(group, limit)


def with_value(group, name, value):
    return replace(group, **{name: replace(getattr(group, name), value=value)})


def build_routed_antenna(antenna):
    """The antenna solid follows the cable route of a hub that uses this antenna."""
    params = replace(HubParameters(), antenna=antenna)
    return build_antenna(antenna, Layout(params).cable_route)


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
        ("antenna", build_routed_antenna, AntennaParameters()),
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
    solid = build_routed_antenna(antenna)
    tip_end = antenna.sleeve_length.value + antenna.tip_length.value
    # Sleeve and tip run along +X from the feed point. The cable leaves toward -X.
    assert solid.is_inside((antenna.sleeve_length.value / 2, 0, 0))
    assert solid.is_inside((antenna.sleeve_length.value + antenna.tip_length.value / 2, 0, 0))
    assert solid.bounding_box().max.X == pytest.approx(tip_end, abs=BOX_TOLERANCE)


def test_routed_cable_is_as_long_as_the_cable():
    antenna = AntennaParameters()
    route = Layout(HubParameters()).cable_route
    cable_area = pi * antenna.cable_diameter.value**2 / 4
    sleeve_area = pi * antenna.sleeve_diameter.value**2 / 4
    separate = (
        cable_area * (route.length + antenna.tip_length.value)
        + sleeve_area * antenna.sleeve_length.value
    )
    solid = build_antenna(antenna, route)
    assert route.length == pytest.approx(antenna.cable_length.value)
    # The fuse drops the overlap where the cable meets the sleeve.
    assert sleeve_area * antenna.sleeve_length.value < solid.volume <= separate * 1.001


def test_cable_too_short_for_the_loop_is_rejected():
    params = HubParameters()
    short = replace(params, antenna=with_value(params.antenna, "cable_length", 30.0))
    with pytest.raises(ValueError, match="cable_length"):
        Layout(short)


@TOLERANCE_LIMITS
def test_usb_plug_box_follows_its_parameters(limit):
    plug = at_limit(UsbPlugParameters(), limit)
    half_width, half_thickness = plug.body_width.value / 2, plug.body_thickness.value / 2
    # Body, strain relief, then the drawn cable stub, all along +Y from the socket mouth.
    end = (
        plug.mouth_gap.value
        + plug.body_length.value
        + plug.strain_relief_length.value
        + USB_CABLE_STUB
    )
    assert_spans(
        build_usb_plug(plug),
        x=(-half_width, half_width),
        y=(plug.mouth_gap.value, end),
        z=(-half_thickness, half_thickness),
    )
