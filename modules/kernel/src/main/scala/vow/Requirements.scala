package vow

private[vow] object Requirements:
  private def capacities(flow: Flow): List[String] =
    flow.capacities.map: c =>
      val holders = c.holders.toList.sorted.map((actor, state) => s"$actor.$state").mkString(" | ")
      s"capacity ${c.name} ${c.size} when $holders"

  private def duties(plan: Plan): List[String] =
    plan.commitments.map(_.describe) ++ plan.journal.map(_.describe) ++
      plan.commitments.flatMap(_.deadline).map(d =>
        s"Supply trusted readings on ${d.clock.name} and preserve the original deadline."
      ).distinct ++ Option.when(plan.journal.isDefined)(
        "Authenticate the author and retain original entries for corrections and reversals."
      )

  private def render(
      name: String,
      resources: List[String],
      obligations: List[String],
      outputs: List[String]
  ): String =
    def section(title: String, lines: List[String]): List[String] =
      if lines.isEmpty then Nil else "" :: title :: lines.sorted.map("  " + _)
    val writes = List(
      "Check the case revision and active model before committing.",
      "Record the command identity, its input and the new state together.",
      "On a lost reply, reconcile the same identity before retrying."
    ) ++ Option.when(resources.nonEmpty)(
      "Reserve or release shared capacity in the same commit, across all competing cases."
    ) ++ Option.when(outputs.nonEmpty)(
      "Include the ordered requests in the commit. Deliver only confirmed work."
    )
    val delivery = Option.when(outputs.nonEmpty)(
      "Keep a stable identity across retries. The recipient must deduplicate or reconcile."
    )
    val lines = List(
      s"HOST REQUIREMENTS | $name",
      "Assumptions for durable execution. Host behavior has not been tested."
    ) ++
      section("Shared resources", resources) ++ List("", "Commit") ++ writes.map("  " + _) ++
      section("Evidence and obligations", obligations) ++
      section("External requests", outputs) ++ delivery.toList
    lines.mkString("\n")

  private def signature(request: Shape): String =
    request.name + request.fields.map(f => s"${f.name}: ${f.kind}").mkString("(", ", ", ")")

  def process(plan: Plan): String =
    render(
      s"${plan.module.text} v${plan.version}",
      Nil,
      duties(plan),
      plan.schema.requests.map(signature)
    )

  private def obligations(model: Flow): List[String] =
    (model.actors.toList ++ model.journals).flatMap((id, a) =>
      duties(a.plan).map(id + " " + _)
    ) ++
      model.journals.keys.toList.map(id =>
        s"$id commit the accepted journal entry, downstream state, reservations and outgoing work together."
      )

  def flow(model: Flow): String =
    val external = model.actors.toList.flatMap: (id, actor) =>
      actor.plan.schema.requests.filterNot(s => model.links.contains(id -> s)).map(s =>
        s"$id.${signature(s)}"
      )
    (render(model.name.text, capacities(model), obligations(model), external) :: model.assertions.map(
      _.text
    )).mkString("\n")

  private def changes(old: List[String], fresh: List[String]): List[String] =
    old.diff(fresh).sorted.map("Removed: " + _) ++ fresh.diff(old).sorted.map("Added: " + _)

  def review(old: Plan, fresh: Plan): List[String] =
    def responsibilities(plan: Plan): List[String] =
      duties(plan) ++ plan.schema.requests.map(s => "deliver " + signature(s))
    val delta = changes(responsibilities(old), responsibilities(fresh))
    if delta.isEmpty then Nil else "REVIEW | Host requirements changed." :: delta

  def change(old: Flow, fresh: Flow): Option[String] =
    val delta = changes(capacities(old), capacities(fresh))
    Option.when(delta.nonEmpty):
      ("Shared resource requirements changed." :: delta ::: List(
        "Reconcile all holders and fence previous writers before switching models."
      )).mkString("\n")

  def upgrade(old: Flow, fresh: Flow): Option[String] =
    def responsibilities(flow: Flow): List[String] =
      flow.contracts.filter(_.startsWith("request ")).toList ++ obligations(flow)
    val delta = changes(responsibilities(old), responsibilities(fresh))
    val evidence = Option.when(delta.nonEmpty):
      ("External requests or evidence requirements changed." :: delta ::: List(
        "Reconcile pending obligations and delivery identities before switching models."
      )).mkString("\n")
    List(change(old, fresh), evidence).flatten.reduceOption(_ + "\n" + _)
