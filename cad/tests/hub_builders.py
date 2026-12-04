"""Parameter builders shared by the tests."""

from dataclasses import replace


def with_value(group, name, value):
    """Copy of a parameter group with the dimension `name` at `value`."""
    return replace(group, **{name: replace(getattr(group, name), value=value)})
