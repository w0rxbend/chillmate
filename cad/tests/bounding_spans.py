"""Bounding-box checks shared by the tests. Each test file states its own tolerance."""

import pytest


def assert_spans(solid, x, y, z, *, tolerance):
    """The bounding box of `solid` spans `x`, `y` and `z`, each within `tolerance`."""
    for measured, expected in zip(_spans(solid), (x, y, z), strict=True):
        assert measured == pytest.approx(expected, abs=tolerance)


def _spans(solid):
    box = solid.bounding_box()
    return (box.min.X, box.max.X), (box.min.Y, box.max.Y), (box.min.Z, box.max.Z)
