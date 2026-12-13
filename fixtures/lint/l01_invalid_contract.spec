service Shop {
  operation Pay {
    input: price: String, cost: Int
    output: result: Bool
    requires: price < cost
    ensures: result = cost
  }
}
