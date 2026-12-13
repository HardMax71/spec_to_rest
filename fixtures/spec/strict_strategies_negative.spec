service StrictStrategiesNeg {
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

  predicate fitsCode(code: String, limit: Int) = len(code) >= 3 and len(code) <= limit
}
