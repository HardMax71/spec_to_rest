package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked

final private[vow] case class Projection(terms: Shape, pending: Map[Shape, Vector[Int]]):
  def open(state: Record): Option[Record] =
    pending.get(state.shape).map(indices => Record(terms, indices.map(state.values)))

final private[vow] case class Commitment private (
    name: Name,
    terms: Shape,
    trigger: Route,
    issued: Vector[Int],
    pending: Map[Shape, Vector[Int]],
    receipt: Shape,
    evidence: Vector[Int],
    deadline: Option[Deadline],
    lifecycle: Lifecycle
):
  private val primary    = Projection(terms, pending)
  private val settlement = TermBinding(receipt, evidence)

  def projections: List[Projection] =
    primary :: lifecycle.compensation(terms).toList

  def requiredRoutes: List[Route] =
    val events = receipt :: (deadline.toList.map(_.clock) ++ lifecycle.progress.toList.map(_.shape))
    val routes = pending.keysIterator.flatMap(s => events.map(Route(Some(s), _))).toList
    trigger :: (routes ++ lifecycle.cancellationRoutes(pending.keys.toList))

  def describe: String =
    val origin = trigger.state.fold("")(s => s" in ${s.name}")
    val fields = terms.fields.map(f => s"${f.name}: ${f.kind}").mkString(", ")
    val states = pending.keysIterator.map(_.name).toList.sorted.mkString(" | ")
    s"commitment ${name.text}($fields) | issue$origin on ${trigger.input.name} | pending $states" +
      lifecycle.describe(receipt, terms, deadline)

  def violation(cell: Cell, result: Outcome, schema: Schema): Option[String] =
    val committed = result match
      case Outcome.Commit(state, _) => Some(state)
      case Outcome.Reject(_)        => None
    checkTerms(cell, committed, schema).orElse:
      if lifecycle.cancels(cell.route.input) then None
      else deadline.flatMap(_.violation(cell, committed, this))

  private def checkTerms(cell: Cell, committed: Option[Record], schema: Schema): Option[String] =
    val before = cell.state.flatMap(primary.open)
    val after  = committed.flatMap(primary.open)
    def show(record: Record): String =
      record.render(schema)
    if cell.route == trigger then
      val expected = Record(terms, issued.map(cell.values))
      Option.unless(after.contains(expected))(
        s"Must open ${show(expected)} with the original terms."
      )
    else if cell.route.input == trigger.input then
      Option.when(committed.isDefined)("An issue outside its declared origin must be rejected.")
    else if cell.route.input == receipt then
      before match
        case Some(due) if settlement.matches(cell.input, due.values) =>
          Option.when(committed.isEmpty || after.isDefined)(
            s"Matching receipt must settle ${show(due)}."
          ).orElse(lifecycle.fulfilled.flatMap(_.requireTerms(committed, due.values)))
        case Some(due) =>
          Option.when(committed.isDefined)(s"Reject this receipt. Outstanding: ${show(due)}.")
        case None => Option.when(committed.isDefined)("Reject a receipt with no open commitment.")
    else lifecycle.check(cell, committed, before, after, schema, receipt)

private[vow] object Commitment:
  def resolve(declarations: List[Source.Commitment], schema: Schema): Checked[List[Commitment]] =
    val identities = declarations.flatMap: d =>
      d.name :: d.cancellation.toList.flatMap(_.compensation.map(_.name))
    val receipts = declarations.flatMap: d =>
      val cancellation = d.cancellation.toList.flatMap: rule =>
        rule.release :: rule.compensation.toList.map(_.proof)
      d.receipt :: (d.partial.toList.map(_.report) ++ cancellation)
    val exclusive = Resolve.unique(receipts).andThen: _ =>
      receipts.traverse_ : event =>
        Validated.condNec(
          !declarations.exists(_.trigger.text == event.text),
          (),
          event.error("V127", "An issue event cannot also serve as a receipt.")
        )
    val clocks = declarations.flatMap(_.deadline.map(_.clock))
    val distinctClocks = Resolve.unique(clocks).andThen: _ =>
      clocks.traverse: clock =>
        Validated.condNec(
          !declarations.exists(_.trigger.text == clock.text) && !receipts.exists(
            _.text == clock.text
          ),
          (),
          clock.error("V130", "Use a separate event for deadline checks.")
        )
    val checked = declarations.traverse: source =>
      val kept =
        source.terms ++ source.partial.toList.map(_.total) ++ source.deadline.toList.map(_.due)
      val distinct = (
        Resolve.unique(kept ++ source.partial.toList.map(_.balance)),
        Resolve.unique(source.pending)
      ).tupled
      val origin  = source.origin.traverse(find(_, schema.states, "state"))
      val trigger = find(source.trigger, schema.inputs, "source event")
      val pending = source.pending.traverse(find(_, schema.states, "state"))
      val receipt = find(source.receipt, schema.inputs, "source event")
      (distinct, origin, trigger, pending, receipt).tupled.andThen:
        (_, prior, input, states, event) =>
          val route = Route(prior, input)
          val closed = Validated.condNec(
            !prior.exists(states.contains),
            (),
            source.name.error("V127", "The issue state cannot have this commitment pending.")
          )
          def locate(term: Name): Checked[(Field, Int)] =
            route.fields.zipWithIndex.filter(_._1.name == term.text) match
              case Vector(pair) => pair.validNec[Problem]
              case Vector() => term.error(
                  "V128",
                  s"Missing term '${term.text}' on ${route.label}.",
                  "Keep a field from the issue event or the issuing state."
                ).invalidNec
              case _ => term.error(
                  "V128",
                  s"Ambiguous term '${term.text}' on ${route.label}.",
                  "Give the state and event fields distinct names."
                ).invalidNec
          val fixed = source.terms.traverse(locate)
          val partial = source.partial.traverse: rule =>
            locate(rule.total).map: (total, slot) =>
              val balance = total.copy(name = rule.balance.text)
              (balance -> slot) -> (total -> slot)
          val due = source.deadline.traverse(d => locate(d.due))
          (closed, fixed, partial, due).tupled.andThen: (_, values, amounts, limit) =>
            // Receipts echo the identity and current balance. The total and cutoff stay on the case.
            val matching = values ++ amounts.map(_._1)
            val fields   = matching ++ amounts.map(_._2) ++ limit
            val shape    = Shape(source.name.text, fields.map(_._1).toVector)
            val required = matching.map(_._1).toVector
            val saved = states.zip(source.pending).traverse: (state, at) =>
              positions(state, at, shape.fields, source.name).map(state -> _)
            val proof = positions(event, source.receipt, required, source.name)
            val policy =
              source.deadline.traverse(Deadline.resolve(_, schema, prior, states, event, shape))
            val lifecycle = Lifecycle.resolve(source, schema, shape, required)
            (saved, proof, policy, lifecycle).mapN: (locations, indices, deadline, flow) =>
              Commitment(
                source.name,
                shape,
                route,
                fields.map(_._2).toVector,
                locations.toMap,
                event,
                indices,
                deadline,
                flow
              )
    (Resolve.unique(identities), exclusive, distinctClocks, checked).mapN((_, _, _, duties) =>
      duties
    )

  def positions(owner: Shape, at: Name, required: Vector[Field], duty: Name): Checked[Vector[Int]] =
    required.traverse: field =>
      owner.fields.zipWithIndex.find(_._1 == field).map(_._2).toValidNec(
        at.error(
          "V128",
          s"${owner.name} needs '${field.name}: ${field.kind}' to match ${duty.text}."
        )
      )

  def find(name: Name, shapes: List[Shape], role: String): Checked[Shape] =
    shapes.find(_.name == name.text).toValidNec(name.error(
      "V106",
      s"Unknown $role '${name.text}'.",
      "Available: " + shapes.map(_.name).mkString(", ")
    ))
