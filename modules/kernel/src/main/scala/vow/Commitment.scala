package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked

final private[vow] case class Commitment private (
    name: Name,
    terms: Shape,
    trigger: Route,
    issued: Vector[Int],
    pending: Map[Shape, Vector[Int]],
    receipt: Shape,
    evidence: Vector[Int],
    deadline: Option[Deadline]
):
  def requiredRoutes: List[Route] =
    val events = receipt :: deadline.toList.map(_.clock)
    trigger :: pending.keysIterator.flatMap(s => events.map(Route(Some(s), _))).toList

  def describe: String =
    val origin = trigger.state.fold("")(s => s" in ${s.name}")
    val fields = terms.fields.map(f => s"${f.name}: ${f.kind}").mkString(", ")
    val states = pending.keysIterator.map(_.name).toList.sorted.mkString(" | ")
    s"commitment ${name.text}($fields) | issue$origin on ${trigger.input.name} | pending $states | settle on ${receipt.name}" +
      deadline.fold("")(policy => " | " + policy.describe)

  def open(state: Record): Option[Record] =
    pending.get(state.shape).map(indices => Record(terms, indices.map(state.values)))

  def violation(cell: Cell, result: Outcome, schema: Schema): Option[String] =
    val committed = result match
      case Outcome.Commit(state, _) => Some(state)
      case Outcome.Reject(_)        => None
    checkTerms(cell, committed, schema).orElse(deadline.flatMap(_.violation(cell, committed, this)))

  private def checkTerms(cell: Cell, committed: Option[Record], schema: Schema): Option[String] =
    val before = cell.state.flatMap(open)
    val after  = committed.flatMap(open)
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
      val input = cell.input
      val claim = evidence.map(input.values)
      before match
        case Some(due) if due.values.take(evidence.size) == claim =>
          Option.when(committed.isEmpty || after.isDefined)(
            s"Matching receipt must settle ${show(due)}."
          )
        case Some(due) =>
          Option.when(committed.isDefined)(s"Reject this receipt. Outstanding: ${show(due)}.")
        case None => Option.when(committed.isDefined)("Reject a receipt with no open commitment.")
    else if committed.isDefined && before != after then
      Some(before.fold("Cannot open a commitment without its issue event.")(due =>
        s"Keep ${show(due)} unchanged until ${receipt.name} matches."
      ))
    else None

private[vow] object Commitment:
  def resolve(declarations: List[Source.Commitment], schema: Schema): Checked[List[Commitment]] =
    val receipts = Resolve.unique(declarations.map(_.receipt))
    val clocks   = declarations.flatMap(_.deadline.map(_.clock))
    val distinctClocks = Resolve.unique(clocks).andThen: _ =>
      clocks.traverse: clock =>
        Validated.condNec(
          !declarations.exists(d => d.trigger.text == clock.text || d.receipt.text == clock.text),
          (),
          clock.error("V130", "Use a separate event for deadline checks.")
        )
    val checked = declarations.traverse: source =>
      val kept = source.terms ++ source.deadline.toList.map(_.due)
      val distinct = (
        Resolve.unique(kept),
        Resolve.unique(source.pending),
        Validated.condNec(
          !declarations.exists(_.trigger.text == source.receipt.text),
          (),
          source.receipt.error("V127", "An issue event cannot also serve as a receipt.")
        )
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
          val terms = kept.traverse: term =>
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
          (closed, terms).tupled.andThen: (_, fields) =>
            val shape = Shape(source.name.text, fields.map(_._1).toVector)
            def positions(owner: Shape, at: Name, required: Vector[Field]): Checked[Vector[Int]] =
              required.traverse: field =>
                owner.fields.zipWithIndex.find(_._1 == field).map(_._2).toValidNec(
                  at.error(
                    "V128",
                    s"${owner.name} needs '${field.name}: ${field.kind}' to match ${source.name.text}."
                  )
                )
            val saved = states.zip(source.pending).traverse: (state, at) =>
              positions(state, at, shape.fields).map(state -> _)
            val proof = positions(event, source.receipt, shape.fields.take(source.terms.size))
            val policy =
              source.deadline.traverse(Deadline.resolve(_, schema, prior, states, event, shape))
            (saved, proof, policy).mapN: (locations, indices, deadline) =>
              Commitment(
                source.name,
                shape,
                route,
                fields.map(_._2).toVector,
                locations.toMap,
                event,
                indices,
                deadline
              )
    (Resolve.unique(declarations.map(_.name)), receipts, distinctClocks, checked).mapN(
      (_, _, _, duties) => duties
    )

  def find(name: Name, shapes: List[Shape], role: String): Checked[Shape] =
    shapes.find(_.name == name.text).toValidNec(name.error(
      "V106",
      s"Unknown $role '${name.text}'.",
      "Available: " + shapes.map(_.name).mkString(", ")
    ))
