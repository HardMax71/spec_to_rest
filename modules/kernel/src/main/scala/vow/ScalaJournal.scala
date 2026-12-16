package vow

private[vow] object ScalaJournal:
  def emit(policy: JournalPolicy, names: ScalaTarget.Names): List[String] =
    val total  = ScalaTarget.fieldName(policy.total)
    val left   = ScalaTarget.fieldName(policy.left)
    val key    = names.typeName(policy.key)
    val amount = names.typeName(policy.total.kind)
    val ports  = policy.ports.keys.toList.sorted.mkString(", ")
    val roles =
      List(policy.amender, policy.corrector, policy.reverser).map("Authority." + _).mkString(", ")
    val engine =
      JournalSource.code.linesIterator.map(line => if line.isEmpty then "" else "  " + line).toList
    val read = policy.pending.map: state =>
      s"        case saved: State.${state.name} =>\n          Some(JournalRules.Balance(saved.$total, saved.$left))"
    val write = policy.pending.map: state =>
      s"          case saved: State.${state.name} =>\n            Some(saved.copy($total = quantity, $left = remaining))"
    List("", "  enum Authority derives CanEqual:", s"    case $ports", "") ++ engine ++ List(
      "",
      s"  object Journal extends JournalRules[State, Event, Request, $key, $amount, Authority](",
      s"      $roles",
      "  ):",
      "    protected def receive(",
      "        previous: Option[State],",
      "        event: Event",
      "    ): Either[String, JournalRules.Delivery[State, Request]] =",
      "      decide(previous, event) match",
      "        case Decision.Commit(next, requests) =>",
      "          Right(JournalRules.Delivery(next, requests))",
      "        case Decision.Reject(reason) => Left(reason)",
      "",
      "    protected def balance(state: State): Option[JournalRules.Balance] =",
      "      state match"
    ) ++ read ++ List(
      "        case _ => None",
      "",
      "    protected def revise(state: State, updated: JournalRules.Balance): Option[State] =",
      "      for",
      s"        quantity <- $amount(updated.total)",
      s"        remaining <- $amount(updated.remaining)",
      "        revised <- state match"
    ) ++ write ++ List(
      "          case _ => None",
      "      yield revised"
    )

  def migration(policy: JournalPolicy, names: ScalaTarget.Names, requests: Boolean): List[String] =
    val id     = names.typeName(policy.key)
    val amount = names.typeName(policy.total.kind)
    val mappings = policy.ports.keys.toList.sorted.map: port =>
      s"      case Previous.Authority.$port => Current.Authority.$port"
    val same = if requests then
      "old.requests.map(request) == last.requests.map(Some(_))"
    else "old.requests.isEmpty && last.requests.isEmpty"
    List(
      "",
      "  private def authority(value: Previous.Authority): Current.Authority =",
      "    value match"
    ) ++ mappings ++ List(
      "",
      "  def post(input: Previous.Journal.Input): Option[Current.Journal.Input] =",
      "    import Previous.JournalRules.Command",
      "    if !compatible then None",
      s"    else Current.$id(input.id).flatMap: key =>",
      "      val revision = input.expected",
      "      input.command match",
      "        case Command.Receive(source) => event(source).map(Current.Journal.event(key, revision, _))",
      "        case Command.Amend(by, total) =>",
      s"          Current.$amount(total).map(Current.Journal.amend(key, revision, authority(by), _))",
      "        case Command.Correct(by, receipt, quantity) =>",
      "          for",
      s"            prior <- Current.$id(receipt)",
      s"            actual <- Current.$amount(quantity)",
      "          yield Current.Journal.correct(key, revision, authority(by), prior, actual)",
      "        case Command.Reverse(by, receipt) =>",
      s"          Current.$id(receipt).map(Current.Journal.reverse(key, revision, authority(by), _))",
      "",
      "  def journal(previous: Previous.Journal.Book): Option[Current.Journal.Book] =",
      "    if !compatible then None",
      "    else previous.entries.foldLeft(Option(Current.Journal.empty)): (result, old) =>",
      "      for",
      "        book <- result",
      "        input <- post(old.post)",
      "        updated <- book.append(input).toOption",
      "        last <- updated.entries.lastOption",
      "        expected <- state(old.state)",
      s"        if last.state == expected && $same",
      "      yield updated"
    )
