package vow

private[vow] object UpgradeReview:
  final private case class Addition(label: String, member: String = "", slot: Option[Int] = None)
  final private case class Example(
      cell: Cell,
      rule: Option[Rule],
      answer: Outcome,
      changes: List[Addition]
  ):
    def accepted: Boolean =
      answer match
        case Outcome.Commit(_, _) => true
        case _                    => false

    private lazy val inspected: Set[Int] =
      rule.filter(cell.matches).toList.flatMap(_.tests).flatMap:
        case Test(Atom.Slot(i), Comparison.Eq, _: Atom.Member) => List(i)
        case Test(_: Atom.Member, Comparison.Eq, Atom.Slot(i)) => List(i)
        case Test(Atom.Call(p, args), _, _)                    => p.inspected(args, cell.values).toList
        case _                                                 => Nil
      .toSet

    lazy val branches: List[String] =
      val fields = cell.route.fields
      val counts = fields.groupMapReduce(_.kind)(_ => 1)(_ + _)
      changes.flatMap: change =>
        change.slot.map: index =>
          val field =
            if counts(fields(index).kind) > 1 then " in " + cell.route.reference(index) else ""
          val answer = if inspected(index) then "Explicit answer" else "No explicit case"
          s"$answer for ${change.member}$field."

    def render(schema: Schema): String =
      val where = rule.fold("Fallback rejection")(r => s"Line ${r.at.line}")
      val effect = answer match
        case Outcome.Reject(reason) => "reject " + reason
        case Outcome.Commit(next, work) =>
          next.render(schema) + work.map(r => "\n    emit " + r.render(schema)).mkString
      val event   = cell.input.render(schema)
      val context = (where :: branches).mkString("\n  ")
      s"  $context\n  on $event\n    -> $effect"

  private def section(schema: Schema, examples: List[Example], path: Option[List[Record]]): String =
    val state = examples.head.cell.state.fold("New case")(r => "In " + r.render(schema))
    val prefix = path match
      case None      => "No path from the opening event was found for this saved state."
      case Some(Nil) => ""
      case Some(steps) =>
        val events = steps.reverse.zipWithIndex.map((r, i) => s"  ${i + 1}. ${r.render(schema)}")
        events.mkString("How to reach this state\n", "\n", "")
    val rows = examples.map(_.render(schema)).mkString("\n\n")
    List(state, rows, prefix).filter(_.nonEmpty).mkString("\n\n")

  def apply(
      mapping: Migration,
      budget: Int,
      coverage: Examples.Coverage
  ): Either[Problem, List[String]] =
    val old    = mapping.old.schema
    val plan   = mapping.next
    val schema = plan.schema
    val mapped = (mapping.states.values ++ mapping.inputs.values).map(_.shape).toSet
    val added  = (schema.inputs ++ schema.states).filterNot(mapped).toSet
    val choices = schema.domains.toList.flatMap:
      case (kind, Domain.Choice(members)) => old.domains.get(kind).toList.flatMap:
          case Domain.Choice(previous) =>
            members.diff(previous).map(m => (kind, m) -> Addition(s"$kind.$m", m))
          case _ => Nil
      case _ => Nil
    val members  = choices.toMap
    val extended = members.keysIterator.map((kind, _) => kind).toSet
    val changed = schema.domains.toList.flatMap: (kind, domain) =>
      old.domains.get(kind).toList.collect:
        case before if before != domain && !extended(kind) =>
          s"$kind changed from ${before.describe} to ${domain.describe}"
    val extra = (mapping.inputs.values ++ mapping.states.values).toList.flatMap: target =>
      target.shape.fields.zip(target.args).collect:
        case (field, atom) if !direct(atom) => s"${target.shape.name}.${field.name}"
    val names = added.map(_.name).toList ++ members.values.map(_.label)
    val notes = List(
      Option.when(names.nonEmpty)("Added " + names.sorted.mkString(", ")),
      Option.when(extra.nonEmpty)("New derived fields " + extra.sorted.mkString(", "))
    ).flatten ++ changed.sorted
    if notes.isEmpty then Right(Nil)
    else
      val header = (s"Review new inputs in v${plan.version}" :: notes).mkString("\n")
      if names.isEmpty then Right(List(header))
      else
        val spaces = Examples.inputs(plan, coverage).spaces
        val size   = spaces.map(_.size).sum
        if size > budget then
          Left(plan.module.error(
            "V304",
            s"Reviewing the new version needs $size inputs. Raise --budget above $budget."
          ))
        else
          def additions(c: Cell): List[Addition] =
            val shapes = (c.route.input :: c.route.state.toList).filter(added)
            val labels = c.route.fields.zip(c.values).zipWithIndex.toList.flatMap:
              case ((field, Scalar.Member(value)), index) =>
                members.get(field.kind -> value).map(_.copy(slot = Some(index)))
              case _ => Nil
            shapes.map(s => Addition(s.name)) ++ labels
          Right(header :: witnesses(plan, spaces, additions))

  private def direct(value: Atom): Boolean =
    value match
      case Atom.Slot(_) => true
      case _            => false

  private def witnesses(
      plan: Plan,
      spaces: List[Examples.Space],
      additions: Cell => List[Addition]
  ): List[String] =
    val edges = List.newBuilder[Compare.Edge]
    val cases = List.newBuilder[Example]
    spaces.foreach: space =>
      space.cells.foreach: cell =>
        val chosen = cell.selection(plan)
        val result = chosen.fold[Outcome](Outcome.Reject(plan.fallback))(selection =>
          cell.outcome(selection.action)
        )
        result match
          case Outcome.Commit(next, _) if !cell.state.contains(next) =>
            val _ = edges += Compare.Edge(cell.state, cell.input, next)
          case _ => ()
        val fresh = additions(cell)
        if fresh.nonEmpty then
          val _ = cases += Example(cell, chosen.map(_.rule), result, fresh)
    val examples = cases.result()
    val paths    = Compare.shortest(plan, edges.result(), examples.flatMap(_.cell.state))
    def distance(e: Example): Int =
      paths.get(e.cell.state).fold(Int.MaxValue)(_.size)
    val groups = examples.groupBy(e =>
      (
        e.cell.route,
        e.rule.map(_.at),
        e.rule.exists(e.cell.matches),
        e.changes,
        e.branches
      )
    )
    val best = groups.values.map(_.minBy(distance)).toList.sortBy: e =>
      (
        distance(e) == Int.MaxValue,
        !e.accepted,
        e.cell.route.label,
        e.rule.map(r => (r.at.line, r.at.column)),
        e.changes.map(_.label).mkString(","),
        e.branches.mkString(",")
      )
    val limit   = 12
    val visible = best.take(limit)
    val samples = visible.map(_.cell.state).distinct.map: state =>
      section(plan.schema, visible.filter(_.cell.state == state), paths.get(state))
    val more = Option.when(best.size > limit)(
      s"${best.size - limit} more rule and input combinations omitted."
    )
    val scope =
      "Examples cover new choices, states and events on checked routes. Other state and event pairs use the fallback."
    scope :: (samples ++ more.toList)
