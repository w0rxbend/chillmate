from dataclasses import replace
from math import hypot

import pytest

from chillmate_case._shapes import prism
from chillmate_case.assembly import PRINTED_PARTS, build_model
from chillmate_case.layout import Layout
from chillmate_case.parameters import (
    BackParameters,
    CaseParameters,
    HubParameters,
    StandParameters,
)
from chillmate_case.printing import print_oriented

# OCCT pads a bounding box by about 1e-7 mm; rounded edges add a little more.
BOX_TOLERANCE = 1e-4


@pytest.fixture(scope="module")
def model():
    return build_model(HubParameters())


def with_value(group, name, value):
    return replace(group, **{name: replace(getattr(group, name), value=value)})


def spans(solid):
    box = solid.bounding_box()
    return (box.min.X, box.max.X), (box.min.Y, box.max.Y), (box.min.Z, box.max.Z)


def assert_spans(solid, x, y, z):
    for measured, expected in zip(spans(solid), (x, y, z), strict=True):
        assert measured == pytest.approx(expected, abs=BOX_TOLERANCE)


@pytest.mark.parametrize("name", PRINTED_PARTS)
def test_printed_part_is_one_closed_labelled_solid(model, name):
    part = model.printed[name]
    assert len(part.solids()) == 1
    assert part.is_valid and part.is_manifold
    assert part.volume > 0
    assert part.label == name


@pytest.mark.parametrize(
    ("axis", "expected"),
    [
        ("X", ((10, 14), (0, 2), (0, 3))),
        ("Y", ((0, 2), (10, 14), (0, 3))),
        ("Z", ((0, 2), (0, 3), (10, 14))),
    ],
)
def test_prism_runs_along_its_axis_over_the_span(axis, expected):
    assert_spans(prism(axis, [(0, 0), (2, 0), (2, 3), (0, 3)], (10, 14)), *expected)


def test_body_fills_its_envelope_and_stands_on_the_stand_floor(model):
    case, floor = model.params.case, model.params.stand.floor
    assert_spans(
        model.printed["body"],
        x=(-case.width / 2, case.width / 2),
        y=(-case.depth / 2, case.depth / 2),
        z=(floor, floor + model.layout.height),
    )


def test_back_plate_is_flush_with_the_back_face_and_inside_the_seam(model):
    back, body = model.printed["back"].bounding_box(), model.printed["body"].bounding_box()
    gap = model.params.manufacturing.printed_part_gap
    assert back.max.Y == pytest.approx(body.max.Y, abs=BOX_TOLERANCE)
    assert back.max.X == pytest.approx(model.layout.window_half_width - gap, abs=BOX_TOLERANCE)
    assert back.max.Z < body.max.Z - model.params.case.top_radius


def test_stand_reaches_its_margin_beyond_the_body_on_every_side(model):
    case, stand = model.params.case, model.params.stand
    reach = stand.margin + model.params.manufacturing.printed_part_gap
    assert_spans(
        model.printed["stand"],
        x=(-case.width / 2 - reach, case.width / 2 + reach),
        y=(-case.depth / 2 - reach, case.depth / 2 + reach),
        z=(0, stand.floor + stand.pocket_depth),
    )


def test_height_is_the_sum_of_what_stands_in_the_body():
    params = HubParameters()
    place = Layout(params)
    hardware = (
        params.usb_plug.drop_below_mouth
        + params.board.overall_length
        + params.antenna.sleeve_length.value
        + params.antenna.tip_length.value
    )
    case_adds = (
        2 * params.manufacturing.board_gap
        + params.case.antenna_standoff
        + params.back.seat_width
        + params.case.seam_margin
        + params.case.top_radius
    )
    assert place.height == pytest.approx(hardware + case_adds)


def test_a_longer_usb_plug_raises_the_board_and_the_body_by_the_same_amount():
    params = HubParameters()
    longer = replace(params, usb_plug=with_value(params.usb_plug, "body_length", 30.0))
    assert Layout(longer).board_z - Layout(params).board_z == pytest.approx(5.0)
    assert Layout(longer).height - Layout(params).height == pytest.approx(5.0)


def test_antenna_stands_above_the_board_on_the_centre_line(model):
    place = model.layout
    x, _, sleeve_z = place.antenna_origin
    assert x == 0
    assert sleeve_z - place.board_top_z == pytest.approx(model.params.case.antenna_standoff)


def test_keyhole_screws_stay_below_the_antenna_keepout():
    params = HubParameters()
    place = Layout(params)
    upper, lower = place.keyhole_seat_zs
    head_top = upper + params.back.keyhole_head / 2
    assert head_top == pytest.approx(place.sleeve_z - params.back.antenna_keepout)
    assert upper - lower == pytest.approx(params.back.keyhole_spacing)


def test_plug_stops_at_the_pcb_edge_when_the_socket_sits_far_back():
    params = HubParameters()
    recessed = replace(params, board=with_value(params.board, "usb_overhang", -0.4))
    place = Layout(recessed)
    assert place.plug_origin_z - place.board_z == pytest.approx(params.usb_plug.mouth_gap.value)


def test_envelope_behind_the_board_follows_the_tallest_part_whichever_it_is():
    params = HubParameters()
    low_reading = replace(params, board=with_value(params.board, "component_height", 3.0))
    tall_module = replace(params, board=with_value(params.board, "module_height", 4.0))
    assert Layout(low_reading).component_top_y == pytest.approx(Layout(params).component_top_y)
    raised = Layout(tall_module).component_top_y - Layout(params).component_top_y
    assert raised == pytest.approx(4.0 - params.board.usb_socket_height.value)


def test_pins_that_reach_into_a_front_corner_keep_the_board_gap_to_the_arc():
    params = HubParameters()
    wide = replace(params, board=with_value(params.board, "header_row_spacing", 25.5))
    place, case, gap = Layout(wide), params.case, params.manufacturing.board_gap
    inner_radius = case.front_radius - case.shell_wall
    arc_center = (case.width / 2 - case.front_radius, place.front_inner_y + inner_radius)
    tip_y = place.pin_face_y - wide.board.pin_length_below_pcb.value
    from_center = hypot(place.board_half_width - arc_center[0], tip_y - arc_center[1])
    assert place.board_half_width > arc_center[0]
    assert inner_radius - from_center == pytest.approx(gap)


def test_snap_strains_stay_below_one_percent_and_follow_the_beam_formula():
    params = HubParameters()
    place = Layout(params)
    barb = params.back.hook_undercut + params.manufacturing.printed_part_gap
    lever = params.back.hook_length - params.back.hook_root_gusset - barb - 0.6
    assert place.hook_strain == pytest.approx(1.5 * barb * params.back.hook_thickness / lever**2)
    finger = params.case.antenna_offset + place.clip_lip_y
    assert place.clip_strain == pytest.approx(
        1.5 * params.case.clip_snap * params.case.rib / finger**2
    )
    assert max(place.hook_strain, place.clip_strain) < 0.01


@pytest.mark.parametrize(
    ("changes", "message"),
    [
        ({"case": CaseParameters(width=46.0)}, "plate seats"),
        ({"case": CaseParameters(depth=24.0)}, "keyhole pockets"),
        ({"case": CaseParameters(antenna_offset=2.0)}, "front wall"),
        ({"back": BackParameters(keyhole_spacing=110.0)}, "keyhole_spacing"),
        ({"back": BackParameters(hook_length=8.0)}, "hook strain"),
        ({"back": BackParameters(hook_length=2.0)}, "hook strain"),
        ({"case": CaseParameters(clip_snap=0.4)}, "clip strain"),
    ],
)
def test_layout_names_the_design_value_that_no_longer_fits(changes, message):
    with pytest.raises(ValueError, match=message):
        Layout(replace(HubParameters(), **changes))


def test_printed_parts_lie_on_the_bed_in_their_print_orientation(model):
    case, back, stand = model.params.case, model.params.back, model.params.stand
    heights = {
        "body": model.layout.height,
        "back": case.shell_wall + back.hook_length,
        "stand": stand.floor + stand.pocket_depth,
    }
    for name in PRINTED_PARTS:
        on_bed = print_oriented(name, model.printed[name])
        box = on_bed.bounding_box()
        assert box.min.Z == pytest.approx(0, abs=BOX_TOLERANCE), name
        assert box.max.Z == pytest.approx(heights[name], abs=BOX_TOLERANCE), name
        assert on_bed.volume == pytest.approx(model.printed[name].volume, rel=1e-9), name


def test_stand_design_values_are_checked():
    with pytest.raises(ValueError, match="top_radius"):
        StandParameters(top_radius=20.0)
