#pragma once

#include <unity.h>

#include <optional>

// Unwraps an optional the test expects to hold a value. An empty one fails
// the test here, so the caller never dereferences it.
template <typename Value>
const Value& valueOf(const std::optional<Value>& actual) {
  TEST_ASSERT_TRUE_MESSAGE(actual.has_value(), "expected a value, got none");
  return *actual;
}
