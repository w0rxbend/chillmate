from dataclasses import replace

import pytest

from chillmate_case._shapes import prism
from chillmate_case.assembly import PRINTED_PARTS, build_model
from chillmate_case.layout import BARB_CREST, Layout
from chillmate_case.parameters import BaseParameters, HubParameters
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


def test_shell_fills_its_square_and_stands_on_the_table(model):
    half, height = model.layout.side / 2, model.layout.height
    assert_spans(model.printed["shell"], (-half, half), (-half, half), (0, height))


def test_base_closes_the_bottom_and_stays_inside_the_shell(model):
    base = model.printed["base"].bounding_box()
    shell = model.printed["shell"].bounding_box()
    assert base.min.Z == pytest.approx(0, abs=BOX_TOLERANCE)
    assert base.max.Z < shell.max.Z
    assert base.max.X < shell.max.X
    assert base.max.Y <= shell.max.Y


def test_height_is_the_stack_from_the_base_to_the_roof():
    params = HubParameters()
    place = Layout(params)
    board, gap, case = params.board, params.manufacturing.board_gap, params.case
    stack = (
        params.base.thickness
        + gap
        + place.tallest_component
        + board.pcb_thickness.value
        + board.pin_length_below_pcb.value
        + gap
        + case.roof
    )
    assert place.height == pytest.approx(stack)
    assert place.side == 80.5


def test_longer_header_pins_raise_the_roof_by_the_same_amount():
    params = HubParameters()
    longer = replace(params, board=with_value(params.board, "pin_length_below_pcb", 9.5))
    assert Layout(longer).height - Layout(params).height == pytest.approx(1.0)
    same_plug = replace(params, usb_plug=with_value(params.usb_plug, "body_length", 30.0))
    assert Layout(same_plug).height == pytest.approx(Layout(params).height)


def test_antenna_lies_along_the_front_inside_the_shell(model):
    place = model.layout
    _, antenna_y, antenna_z = place.antenna_origin
    # +Y runs front to back, so the antenna axis sits in front of the PCB.
    assert antenna_y < place.pcb_front_y
    assert place.base_top_z < antenna_z < place.height


def test_two_keyholes_sit_on_the_base_with_the_derived_spacing():
    place = Layout(HubParameters())
    front, back = place.keyhole_seat_ys
    assert place.keyhole_spacing == pytest.approx(back - front)
    assert place.keyhole_spacing > 0


def test_plug_stops_at_the_pcb_edge_when_the_socket_sits_far_back():
    params = HubParameters()
    recessed = replace(params, board=with_value(params.board, "usb_overhang", -0.4))
    place = Layout(recessed)
    assert place.plug_origin[1] - place.pcb_back_y == pytest.approx(
        -params.usb_plug.mouth_gap.value
    )


def test_the_roof_follows_the_tallest_part_whichever_it_is():
    params = HubParameters()
    low_reading = replace(params, board=with_value(params.board, "component_height", 1.0))
    tall_module = replace(params, board=with_value(params.board, "module_height", 5.0))
    nominal = Layout(params).tallest_component
    assert Layout(low_reading).tallest_component == pytest.approx(nominal)
    assert Layout(tall_module).height - Layout(params).height == pytest.approx(5.0 - nominal)


def test_hook_strain_follows_the_beam_formula_and_stays_under_the_limit():
    params = HubParameters()
    place = Layout(params)
    base = params.base
    lever = place.hook_length - base.hook_root_gusset - place.barb_height - BARB_CREST
    expected = 1.5 * place.barb_height * base.hook_thickness / lever**2
    assert place.hook_strain == pytest.approx(expected)
    assert place.hook_strain < params.manufacturing.maximum_snap_strain


@pytest.mark.parametrize(
    ("changes", "message"),
    [
        ({"base": BaseParameters(hook_undercut=0.6)}, "hook strain"),
        ({"antenna_cable_length": 40.0}, "cable_length"),
    ],
)
def test_layout_names_the_value_that_no_longer_fits(changes, message):
    params = HubParameters()
    if "antenna_cable_length" in changes:
        short = with_value(params.antenna, "cable_length", changes["antenna_cable_length"])
        params = replace(params, antenna=short)
    else:
        params = replace(params, **changes)
    with pytest.raises(ValueError, match=message):
        Layout(params)


def test_printed_parts_lie_on_the_bed_in_their_print_orientation(model):
    for name in PRINTED_PARTS:
        on_bed = print_oriented(name, model.printed[name])
        box = on_bed.bounding_box()
        assert box.min.Z == pytest.approx(0, abs=BOX_TOLERANCE), name
        assert on_bed.volume == pytest.approx(model.printed[name].volume, rel=1e-9), name
    shell_on_bed = print_oriented("shell", model.printed["shell"])
    assert shell_on_bed.bounding_box().max.Z == pytest.approx(
        model.layout.height, abs=BOX_TOLERANCE
    )
