service Transfers {
  entity Branch {}
  state {
    first: Branch
    middle: Branch
    last: Branch
    island: Branch
    routes: Branch -> set Branch
  }

  fact distinctBranches:
    first != middle and first != last and first != island and
    middle != last and middle != island and last != island
  fact firstLeg: routes[first] = {middle}
  fact secondLeg: routes[middle] = {last}
  fact endOfLine: #routes[last] = 0
  fact isolated: #routes[island] = 0

  invariant connected: last in closure(routes, first)
}
