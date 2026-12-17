"""Immutable millimetre parameters; every hardware dimension carries its evidence.

Nothing here is measured on the owner's hardware. A caliper reading enters
through refs/measurements.yaml (see measurements.py), never by editing a
default below without also editing its evidence and source.
"""

from dataclasses import dataclass, field, fields, replace
from math import inf, sqrt
from typing import TYPE_CHECKING, Literal, get_args

from ._validation import finite, nonnegative, positive

if TYPE_CHECKING:
    from _typeshed import DataclassInstance

EvidenceTag = Literal[
    "measured", "manufacturer", "standard", "typical", "estimated_from_photo", "guess"
]

YD_DRAWING = (
    "https://github.com/vcc-gnd/YD-ESP32-S3/blob/main/"
    "5-public-YD-ESP32-S3-Hardware%20info/ESP32-S3-Metric.pdf"
)
YD_PCBDOC = (
    "https://github.com/vcc-gnd/YD-ESP32-S3/blob/main/"
    "5-public-YD-ESP32-S3-Hardware%20info/ESP32-S3-size-pcb-ad.PcbDoc"
)
USB_SOCKET_SHEET = "https://www.lcsc.com/datasheet/C720629.pdf (XUNPU TYPEC-304-BCP16)"
HEADER_LISTING = "https://www.lcsc.com/product-detail/C2337.html (2.54 mm pin header)"
MODULE_SHEET = (
    "https://www.espressif.com/sites/default/files/documentation/"
    "esp32-s3-wroom-1_wroom-1u_datasheet_en.pdf (v1.8)"
)
UFL_CATALOG = "https://www.farnell.com/datasheets/2795353.pdf (Hirose U.FL catalog 2018, page 4)"
ANTENNA_DRAWINGS = "https://fccid.io/pdf.php?id=6390712 and https://fccid.io/pdf.php?id=7480219"
ANTENNA_PHOTO = "owner's photo of the antenna on a 10 mm grid mat"
COAX_SHEET = "https://www.farnell.com/datasheets/2921254.pdf (Multicomp Pro MINI-1.13)"
CABLE_BEND_GUIDE = (
    "https://www.core77.com/posts/66282/"
    "Strain-Relief-Design-Tips-for-Durability-and-Aesthetic-Appeal"
)
USB_SPEC = (
    "https://www.usb.org/sites/default/files/USB%20Type-C%20Spec%20R2.0%20-%20August%202019.pdf"
)

# Owner's design guidance: the stowed antenna cable never bends tighter than this.
MINIMUM_ANTENNA_BEND_RADIUS = 6.0
# A hair of slack on the minimum wall rules: 3.0 - 0.8 - 0.6 is not exactly 1.6 in binary.
_WALL_SLACK_MM = 1e-9

Socket = Literal["com", "usb"]
# Side of each USB-C socket on the board's own X axis (see references.build_board):
# the native "USB" socket sits at +X, the UART "COM" socket at -X.
SOCKET_SIDES: dict[Socket, int] = {"usb": 1, "com": -1}


@dataclass(frozen=True)
class Dimension:
    """One hardware dimension in mm: nominal value, +/- tolerance and where it comes from.

    For a guess the tolerance is a working band, not a bound. `measure` tells
    the owner how to take the reading. `request` is the number of the owner's
    measurement request (1 to 11) the dimension belongs to.
    """

    value: float
    tolerance: float
    evidence: EvidenceTag
    source: str
    measure: str
    request: int | None = None

    def __post_init__(self) -> None:
        finite("value", self.value)
        nonnegative("tolerance", self.tolerance)
        if self.evidence not in get_args(EvidenceTag):
            raise ValueError(f"unknown evidence tag {self.evidence!r}")
        if not self.source.strip() or not self.measure.strip():
            raise ValueError("a dimension requires a source and a measuring instruction")

    @property
    def is_measured(self) -> bool:
        """True once a caliper reading replaced the default."""
        return self.evidence == "measured"


def _require_positive(group: "DataclassInstance", exempt: frozenset[str] = frozenset()) -> None:
    for item in fields(group):
        if item.name not in exempt:
            dimension: Dimension = getattr(group, item.name)
            positive(item.name, dimension.value)


def _require_positive_numbers(
    group: "DataclassInstance", exempt: frozenset[str] = frozenset()
) -> None:
    for item in fields(group):
        if item.name not in exempt:
            positive(item.name, getattr(group, item.name))


@dataclass(frozen=True)
class BoardParameters:
    """VCC-GND YD-ESP32-S3 ("YD-ESP32-23 2022-V1.3") with its pin headers soldered on.

    The component face is the PCB face with the module and the USB-C sockets;
    heights are measured from it. The header pins leave the opposite face.
    """

    pcb_length: Dimension = Dimension(
        57.15,
        0.2,
        "manufacturer",
        source=f"{YD_DRAWING}; 2250 mil, tolerance is a fabrication guess",
        measure="Bare PCB, short edge to short edge. Leave out the module end that sticks out.",
        request=1,
    )
    pcb_width: Dimension = Dimension(
        27.94,
        0.2,
        "manufacturer",
        source=f"{YD_DRAWING}; 1100 mil, tolerance is a fabrication guess",
        measure="Bare PCB, long edge to long edge.",
        request=1,
    )
    pcb_thickness: Dimension = Dimension(
        1.6,
        0.4,
        "guess",
        source=(
            "No public value. 1.6 mm is the common default; "
            f"{USB_SOCKET_SHEET} recommends 1.0 to 1.2 mm"
        ),
        measure="Jaws on a bare PCB edge, clear of parts and solder.",
        request=2,
    )
    component_height: Dimension = Dimension(
        3.26,
        0.15,
        "manufacturer",
        source=f"{USB_SOCKET_SHEET}; the USB-C sockets are the tallest documented part",
        measure=(
            "Jaws across the PCB and the tallest part on the component face, "
            "then subtract the PCB thickness."
        ),
        request=3,
    )
    pin_length_below_pcb: Dimension = Dimension(
        8.5,
        0.5,
        "typical",
        source=f"{HEADER_LISTING}; derived: 2.5 mm plastic strip plus 6.0 mm pin",
        measure=(
            "Depth rod on the pin-side PCB face between the rows, down to the pin tips. "
            "The plastic strip is included."
        ),
        request=4,
    )
    header_row_spacing: Dimension = Dimension(
        25.4,
        0.1,
        "manufacturer",
        source=f"{YD_DRAWING}; 1000 mil between the two rows, centred on the board",
        measure="Outside across both pin rows, minus one pin width.",
    )
    header_end_pin_offset: Dimension = Dimension(
        1.905,
        0.1,
        "manufacturer",
        source=f"{YD_DRAWING}; 75 mil, same at both ends",
        measure="From a short PCB edge to the centre of the nearest pin.",
    )
    header_pitch: Dimension = Dimension(
        2.54,
        0.0,
        "manufacturer",
        source=f"{YD_DRAWING}; 2 x 22 pins on a 2.54 mm grid, span 53.34 mm",
        measure="Outside across ten pins of one row, minus one pin width, divided by nine.",
    )
    usb_span: Dimension = Dimension(
        20.88,
        0.3,
        "manufacturer",
        source=(
            f"{YD_PCBDOC} and {USB_SOCKET_SHEET}; derived: 11.94 mm socket spacing "
            "plus 8.94 mm socket width"
        ),
        measure="Outside of one USB-C shell to the outside of the other.",
        request=5,
    )
    usb_socket_width: Dimension = Dimension(
        8.94,
        0.15,
        "manufacturer",
        source=USB_SOCKET_SHEET,
        measure="Outside width of one USB-C shell.",
    )
    usb_socket_depth: Dimension = Dimension(
        7.35,
        0.15,
        "manufacturer",
        source=USB_SOCKET_SHEET,
        measure="One USB-C shell from its mouth to its rear end.",
    )
    usb_socket_height: Dimension = Dimension(
        3.26,
        0.15,
        "manufacturer",
        source=USB_SOCKET_SHEET,
        measure=(
            "Jaws across the PCB and the top of a USB-C shell, then subtract the PCB thickness."
        ),
        request=5,
    )
    usb_socket_axis_height: Dimension = Dimension(
        1.68,
        0.15,
        "manufacturer",
        source=(
            f"{USB_SOCKET_SHEET}; derived from 3.26 total, 0.30 shell, 2.56 opening "
            "and about 0.10 standoff"
        ),
        measure="From the component face of the PCB to the middle of the socket opening.",
    )
    usb_overhang: Dimension = Dimension(
        0.0,
        0.4,
        "guess",
        source=(
            f"{YD_DRAWING} and {USB_SOCKET_SHEET}; derived, not dimensioned. "
            "The manufacturer's photo suggests about 0.3 mm"
        ),
        measure=(
            "How far the USB-C mouth sticks out past the PCB edge. "
            "Negative if it sits back from the edge."
        ),
        request=5,
    )
    module_width: Dimension = Dimension(
        18.0,
        0.2,
        "manufacturer",
        source=f"{MODULE_SHEET}; valid only for a genuine ESP32-S3-WROOM-1",
        measure="Module across the board, over its own PCB (not the metal can).",
    )
    module_length: Dimension = Dimension(
        25.5,
        0.2,
        "manufacturer",
        source=f"{MODULE_SHEET}; valid only for a genuine ESP32-S3-WROOM-1",
        measure="Module along the board, the end with the PCB antenna included.",
    )
    module_height: Dimension = Dimension(
        3.1,
        0.15,
        "manufacturer",
        source=f"{MODULE_SHEET}; shield can above the board, solder joint adds up to 0.1 mm",
        measure=(
            "Jaws across the PCB and the metal can of the module, then subtract the PCB thickness."
        ),
    )
    module_overhang: Dimension = Dimension(
        6.24,
        0.3,
        "manufacturer",
        source=f"{YD_DRAWING}; derived: 63.39 mm overall minus 57.15 mm PCB",
        measure=(
            "How far the module sticks out past the PCB edge opposite the USB end. "
            "0 if it ends flush."
        ),
    )
    module_pcb_thickness: Dimension = Dimension(
        0.8,
        0.1,
        "manufacturer",
        source=f"{MODULE_SHEET}; the module's own PCB",
        measure="Thickness of the module where it sticks out past the board.",
    )
    antenna_plug_height: Dimension = Dimension(
        3.2,
        0.2,
        "typical",
        source=(
            f"{UFL_CATALOG} and {MODULE_SHEET}; derived: 2.4 mm mated height on top of "
            "the 0.8 mm module PCB. Assumes the socket sits on the module"
        ),
        measure=(
            "Antenna plug seated: jaws across the PCB and the top of the plug, "
            "then subtract the PCB thickness."
        ),
        request=9,
    )
    antenna_plug_from_end: Dimension = Dimension(
        2.46,
        5.0,
        "guess",
        source=(
            "No public drawing shows a socket on this module. Placeholder borrowed from "
            f"the WROOM-1U in {MODULE_SHEET}: 2.46 mm from the module end"
        ),
        measure=(
            "From the PCB edge opposite the USB end to the centre of the antenna plug. "
            "Negative if the plug sits beyond that edge, on the overhanging module."
        ),
        request=10,
    )
    antenna_plug_from_left_edge: Dimension = Dimension(
        7.97,
        2.5,
        "guess",
        source=(
            "No public drawing shows a socket on this module. Placeholder borrowed from "
            f"the WROOM-1U in {MODULE_SHEET}: 3.0 mm inside the long module edge"
        ),
        measure=(
            "Component face up, USB sockets toward you: from the left long PCB edge "
            "to the centre of the antenna plug."
        ),
        request=10,
    )
    antenna_plug_width: Dimension = Dimension(
        3.0,
        0.2,
        "manufacturer",
        source=f"{UFL_CATALOG}; tolerance is a guess",
        measure="Antenna plug body, across the cable direction.",
    )
    antenna_plug_length: Dimension = Dimension(
        4.0,
        0.3,
        "manufacturer",
        source=UFL_CATALOG,
        measure="From the centre of the round plug head to the end of the crimp.",
    )

    def __post_init__(self) -> None:
        # The two signed distances may be negative; the module may end flush (0).
        _require_positive(
            self, exempt=frozenset({"usb_overhang", "antenna_plug_from_end", "module_overhang"})
        )
        nonnegative("module_overhang", self.module_overhang.value)
        if self.usb_span.value < 2 * self.usb_socket_width.value:
            raise ValueError("usb_span must cover two sockets of usb_socket_width")
        if self.module_overhang.value >= self.module_length.value:
            raise ValueError("module_overhang must be shorter than module_length")
        if self.usb_overhang.value >= self.usb_socket_depth.value:
            raise ValueError("usb_overhang must be smaller than usb_socket_depth")
        if not (self._antenna_plug_is_on_pcb or self.antenna_plug_is_on_module):
            raise ValueError("the antenna plug centre must lie on the PCB or on the module")

    @property
    def _antenna_plug_off_center(self) -> float:
        return abs(self.pcb_width.value / 2 - self.antenna_plug_from_left_edge.value)

    @property
    def _antenna_plug_is_on_pcb(self) -> bool:
        return (
            self._antenna_plug_off_center <= self.pcb_width.value / 2
            and 0 <= self.antenna_plug_from_end.value <= self.pcb_length.value
        )

    @property
    def antenna_plug_is_on_module(self) -> bool:
        """The plug centre lies on the module: across its width and along its on-board length."""
        module_on_board = self.module_length.value - self.module_overhang.value
        return (
            self._antenna_plug_off_center <= self.module_width.value / 2
            and -self.module_overhang.value <= self.antenna_plug_from_end.value <= module_on_board
        )

    @property
    def usb_socket_pitch(self) -> float:
        """Centre-to-centre distance of the two USB-C sockets."""
        return self.usb_span.value - self.usb_socket_width.value

    @property
    def overall_length(self) -> float:
        """Board length including the module end that sticks out past the PCB."""
        return self.pcb_length.value + self.module_overhang.value


@dataclass(frozen=True)
class AntennaParameters:
    """Internal 2.4 GHz sleeve dipole on a u.FL pigtail. The real part is not identified."""

    sleeve_length: Dimension = Dimension(
        30.0,
        5.0,
        "estimated_from_photo",
        source=f"{ANTENNA_PHOTO}; similar antennas in {ANTENNA_DRAWINGS} have 23 and 29 mm",
        measure="Stiff sleeve, end to end.",
        request=6,
    )
    sleeve_diameter: Dimension = Dimension(
        4.0,
        0.6,
        "typical",
        source=f"{ANTENNA_DRAWINGS}; 3.5 mm bare tube and 4.4 mm with heat-shrink",
        measure="Sleeve at its thickest point, heat-shrink included.",
        request=6,
    )
    tip_length: Dimension = Dimension(
        25.0,
        3.0,
        "estimated_from_photo",
        source=f"{ANTENNA_PHOTO}; similar antennas in {ANTENNA_DRAWINGS} have 24.5 and 26 mm",
        measure="Bare tip, from the end of the sleeve to the end of the wire.",
        request=7,
    )
    cable_length: Dimension = Dimension(
        80.0,
        10.0,
        "estimated_from_photo",
        source=f"{ANTENNA_PHOTO}; drawings of similar antennas show 70 to 120 mm",
        measure="Cable laid straight, from the centre of the plug to the start of the sleeve.",
        request=8,
    )
    cable_diameter: Dimension = Dimension(
        1.13,
        0.25,
        "typical",
        source=(
            f"{COAX_SHEET}; 1.13 mm is the usual u.FL pigtail cable, "
            "one of the antenna drawings uses 1.37 mm"
        ),
        measure="Thin coax, across the jacket.",
        request=8,
    )
    cable_bend_radius: Dimension = Dimension(
        6.8,
        0.0,
        "typical",
        source=(
            "https://www.samtec.com/products/mh113-01bj1-01bj1-5000 and "
            "https://www.i-pex.com/product/micro-coaxial_twinax/bend-flex-and-twist-rqmnts "
            f"(6 x cable diameter). {COAX_SHEET} allows 4.5 mm; the real cable is not identified"
        ),
        measure=(
            "Not a caliper reading. Take the minimum static bend radius from the "
            "datasheet once the antenna is identified."
        ),
    )

    def __post_init__(self) -> None:
        _require_positive(self)
        if self.cable_bend_radius.value < MINIMUM_ANTENNA_BEND_RADIUS:
            raise ValueError(f"cable_bend_radius must be at least {MINIMUM_ANTENNA_BEND_RADIUS} mm")


@dataclass(frozen=True)
class UsbPlugParameters:
    """USB-C cable end: a straight plug that sticks out of the back wall.

    Only the plug body passes the wall. The strain relief and the cable stay
    outside; the reference solid draws them, the case does not depend on them.
    """

    body_length: Dimension = Dimension(
        25.0,
        10.0,
        "guess",
        source=f"No datasheet. {USB_SPEC} Figure 3-3 gives 35 mm as a reference length",
        measure="Plug body, from the face around the metal tongue to the strain relief.",
        request=11,
    )
    body_width: Dimension = Dimension(
        12.35,
        0.0,
        "standard",
        source=f"{USB_SPEC} Figure 3-3; maximum, not nominal",
        measure="Plug body across its wide side.",
        request=11,
    )
    body_thickness: Dimension = Dimension(
        6.5,
        0.0,
        "standard",
        source=f"{USB_SPEC} Figure 3-3; maximum, not nominal",
        measure="Plug body across its thin side.",
        request=11,
    )
    mouth_gap: Dimension = Dimension(
        0.31,
        0.2,
        "standard",
        source=(
            f"{USB_SPEC} Figures 3-3 and 3-80; derived: 6.51 mm minimum exposed tongue "
            "minus 6.20 mm socket depth"
        ),
        measure="Plug fully seated: gap between the socket mouth and the plug body.",
    )
    strain_relief_length: Dimension = Dimension(
        15.0,
        7.0,
        "guess",
        source=f"No dimensioned source. The sketch in {USB_SPEC} Figure 3-3 scales to about 21 mm",
        measure="Flexible strain relief, from the plug body to the bare cable.",
    )
    cable_diameter: Dimension = Dimension(
        4.0,
        1.0,
        "typical",
        source=(
            f"No tabulated value. {CABLE_BEND_GUIDE} speaks of 3 to 4.5 mm charging cables; "
            f"{USB_SPEC} Section 3.3.3 says 2 to 4 mm is typical for USB 2.0 Type-C"
        ),
        measure="USB cable, across the jacket.",
    )

    def __post_init__(self) -> None:
        _require_positive(self)
        if self.cable_diameter.value > self.body_thickness.value:
            raise ValueError("cable_diameter must not exceed body_thickness")


# Owner decisions: each print rule must stay inside its range (mm; degrees for the overhang).
# The build volume is the owner's Bambu Lab A1 mini; a smaller printer may be stated.
_PRINT_RULE_RANGES = {
    "printed_part_gap": (0.2, 0.3),
    "board_gap": (0.3, 0.5),
    "minimum_wall": (1.6, inf),
    "maximum_overhang_deg": (0.0, 45.0),
    "maximum_bridge": (0.0, 40.0),
    "build_width": (0.0, 180.0),
    "build_depth": (0.0, 180.0),
    "build_height": (0.0, 180.0),
}


@dataclass(frozen=True)
class ManufacturingParameters:
    """FDM print rules set by the owner: 0.4 mm nozzle, PLA or PETG.

    A gap is the distance between two facing surfaces, per side. It is not a
    total addition to a dimension, as clearances are in Tigerbeetle V2.
    """

    nozzle_diameter: float = 0.4
    printed_part_gap: float = 0.25
    board_gap: float = 0.4
    minimum_wall: float = 1.6
    maximum_overhang_deg: float = 45.0
    maximum_bridge: float = 40.0
    build_width: float = 180.0
    build_depth: float = 180.0
    build_height: float = 180.0
    # Bed kept free around a part on every side, for a brim.
    brim_margin: float = 5.0

    def __post_init__(self) -> None:
        _require_positive_numbers(self)
        for name, (lowest, highest) in _PRINT_RULE_RANGES.items():
            if not lowest <= getattr(self, name) <= highest:
                raise ValueError(f"{name} must stay between {lowest} and {highest}")


@dataclass(frozen=True)
class CaseParameters:
    """Design values of the shell and of what it holds. Chosen, not measured.

    The shell is a square box with vertical walls and a flat roof. Its side is
    not a parameter: the layout derives the smallest side that holds the hardware.
    """

    # The socket the one port serves; the board is shifted so its axis is at X = 0.
    port_socket: Socket = "com"
    # Wall above the seat of the base. Below the seat the rim is thinner by base.seat_width.
    shell_wall: float = 3.0
    roof: float = 2.2
    # Plan corner radius as a share of the side.
    corner_ratio: float = 0.21
    # The roof prints on the bed, so its edge takes a chamfer, never a fillet.
    top_chamfer: float = 0.8
    # Chamfer on the bottom edge of the shell and on the bed edge of the base.
    bed_chamfer: float = 0.6
    rib: float = 1.6
    # From the antenna axis to the front wall, at the least.
    antenna_offset: float = 3.2
    # Distance between the antenna and every printed part.
    antenna_gap: float = 0.2
    # Length of each sleeve end that lies in a cradle.
    cradle_grip: float = 3.0
    # Free space around the USB plug body where it passes the back wall and the base.
    port_margin: float = 1.0
    # The plug body stays this far above the plane the device stands on.
    table_clearance: float = 0.5
    # No screw metal closer than this to the antenna.
    keyhole_antenna_clearance: float = 15.0

    def __post_init__(self) -> None:
        if self.port_socket not in SOCKET_SIDES:
            raise ValueError(f"port_socket must be one of {', '.join(SOCKET_SIDES)}")
        _require_positive_numbers(self, exempt=frozenset({"port_socket"}))
        if self.corner_ratio >= 0.5:
            raise ValueError("corner_ratio must be smaller than 0.5")
        if self.top_chamfer >= min(self.roof, self.shell_wall):
            raise ValueError("top_chamfer must be smaller than roof and shell_wall")


# ISO 10642 M2 countersunk head, actual maximums, and the coarse pitch.
M2_MAJOR = 2.0
M2_HEAD_DIAMETER = 4.09
M2_HEAD_HEIGHT = 1.35
M2_PITCH = 0.4


@dataclass(frozen=True)
class BaseParameters:
    """Design values of the base plate: seat, M2 lid screws and keyholes. Chosen, not measured.

    The lid screws are M2 x `m2_length` countersunk (ISO 10642). The hole is the ISO 273
    medium clearance. The pilot is the M2 tap drill: the screw forms the thread in the plastic.
    The keyholes take a wall screw with a head up to `keyhole_head` - 1 mm across and a
    shank up to `keyhole_slot` - 0.5 mm; the owner picks screws to match.
    """

    # 2.8 mm so a 90 degree M2 countersink leaves minimum_wall above the cone.
    thickness: float = 2.8
    # Width of the step in the shell wall that the plate rests on.
    seat_width: float = 0.8
    # 45 degree relief under the plate edge at the port, for a fingernail.
    nail_relief: float = 1.0
    keyhole_head: float = 9.0
    keyhole_slot: float = 4.5
    # Distance the device slides down onto the screws.
    keyhole_travel: float = 8.0
    # Depth of the closed pocket above the plate that takes the screw head.
    keyhole_depth: float = 4.0
    # ISO 273 medium clearance, tap drill, boss diameter, countersink mouth, screw length.
    m2_clearance: float = 2.4
    m2_pilot: float = 1.6
    m2_boss: float = 6.0
    m2_pocket: float = 5.4
    m2_length: float = 8.0

    def cone_depth(self) -> float:
        """Depth of the 90 degree countersink. The mouth is this much wider than the hole."""
        return (self.m2_pocket - self.m2_clearance) / 2

    def __post_init__(self) -> None:
        _require_positive_numbers(self)
        if self.keyhole_slot >= self.keyhole_head:
            raise ValueError("keyhole_slot must be narrower than keyhole_head")
        if self.nail_relief >= self.thickness:
            raise ValueError("nail_relief must be smaller than thickness")
        if self.m2_clearance <= M2_MAJOR:
            raise ValueError("m2_clearance must be wider than the M2 major diameter")
        if self.m2_pilot >= M2_MAJOR:
            raise ValueError("m2_pilot must be narrower than the M2 major diameter")
        if self.m2_pocket <= self.m2_clearance:
            raise ValueError("m2_pocket must be wider than m2_clearance")


@dataclass(frozen=True)
class HubParameters:
    """Everything the model is generated from."""

    board: BoardParameters = field(default_factory=BoardParameters)
    antenna: AntennaParameters = field(default_factory=AntennaParameters)
    usb_plug: UsbPlugParameters = field(default_factory=UsbPlugParameters)
    manufacturing: ManufacturingParameters = field(default_factory=ManufacturingParameters)
    case: CaseParameters = field(default_factory=CaseParameters)
    base: BaseParameters = field(default_factory=BaseParameters)

    def __post_init__(self) -> None:
        case, base = self.case, self.base
        walls = {
            # The rim beside the base is thinnest at its lower edge, where the chamfer cuts it.
            "shell_wall minus seat_width and bed_chamfer": (
                case.shell_wall - base.seat_width - case.bed_chamfer
            ),
            "roof": case.roof,
            "rib": case.rib,
            "M2 boss wall": (base.m2_boss - base.m2_pilot) / 2,
            "thickness": base.thickness,
        }
        for name, thickness in walls.items():
            if thickness < self.manufacturing.minimum_wall - _WALL_SLACK_MM:
                raise ValueError(f"{name} must not be thinner than minimum_wall")
        if case.bed_chamfer >= base.thickness:
            raise ValueError("bed_chamfer must be smaller than the base thickness")
        depth = base.cone_depth()
        if depth < M2_HEAD_HEIGHT:
            raise ValueError("m2_pocket leaves the M2 head proud of the countersink")
        # The mesh counts the cone against the plate top: the gap is the normal, not the vertical.
        if (base.thickness - depth) * sqrt(2) < self.manufacturing.minimum_wall - _WALL_SLACK_MM:
            raise ValueError("countersink leaves less than minimum_wall above the cone")


HARDWARE_GROUPS = ("board", "antenna", "usb_plug")


def hardware_dimensions(params: HubParameters) -> dict[str, Dimension]:
    """Every hardware dimension under its `group.field` name, in declaration order."""
    return {
        f"{group}.{item.name}": getattr(getattr(params, group), item.name)
        for group in HARDWARE_GROUPS
        for item in fields(getattr(params, group))
    }


def at_tolerance_limit[Group: "DataclassInstance"](
    group: Group, direction: Literal[-1, 1]
) -> Group:
    """Hardware group with every dimension moved to one end of its tolerance band."""
    moved = {item.name: _at_limit(getattr(group, item.name), direction) for item in fields(group)}
    return replace(group, **moved)


def with_one_at_limit(params: HubParameters, name: str, direction: Literal[-1, 1]) -> HubParameters:
    """Parameters with the one hardware dimension `group.field` at one end of its tolerance band."""
    group_name, field_name = name.split(".")
    group = getattr(params, group_name)
    moved = _at_limit(getattr(group, field_name), direction)
    return replace(params, **{group_name: replace(group, **{field_name: moved})})


def _at_limit(dimension: Dimension, direction: Literal[-1, 1]) -> Dimension:
    return replace(dimension, value=dimension.value + direction * dimension.tolerance)
