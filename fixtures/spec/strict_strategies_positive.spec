service StrictStrategiesPos {
  type CustomCode = String where fitsCode(value, 8)

  state {
    counter: Int
  }

  operation Increment {
    requires:
      true

    ensures:
      counter' = counter + 1
  }

  invariant counterNonNegative:
    counter >= 0

  conventions {
    CustomCode.strategy = "tests.strategies_user:custom_code"
  }

  predicate fitsCode(code: String, limit: Int) = len(code) >= 3 and len(code) <= limit
}
