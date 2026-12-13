service Desk {
  state { waiting: Bool }
  predicate initial() = waiting
  predicate served() = not waiting

  operation Serve {
    requires: waiting
    ensures: waiting' = false
  }
  operation Delay {
    input: minutes: Int
    requires: waiting and minutes > 0
    ensures: waiting' = waiting
  }
  temporal progress: eventually(not waiting)
  temporal staysOpen: always(waiting)
}
