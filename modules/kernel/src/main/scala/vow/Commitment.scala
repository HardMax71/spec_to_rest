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
    val events = receipt :: (deadline.map(_.clock).toList ++ lifecycle.progress.map(_.report.shape))
    val routes = pending.keysIterator.flatMap(s => events.map(Route(Some(s), _))).toList
    trigger :: (routes ++ lifecycle.cancellationRoutes(pending.keys.toList))

  def describe: String =
    val origin = trigger.state.fold("")(s => s" in ${s.name}")
    val fields = terms.fields.map(f => s"${f.name}: ${f.kind}").mkString(", ")
    val states = pending.keysIterator.map(_.name).toList.sorted.mkString(" | ")
    s"commitment ${name.text}($fields) | issue$origin on ${trigger.input.name} | pending $states" +
      lifecycle.describe(receipt, deadline)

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
      clocks.traverse_ : clock =>
        Validated.condNec(
          !declarations.exists(_.trigger.text == clock.text) && !receipts.exists(
            _.text == clock.text
          ),
          (),
          clock.error("V130", "Use a separate event for deadline checks.")
        )
    val checked = declarations.traverse(source => new Declaration(source, schema).resolve)
    Resolve.unique(identities) *> exclusive *> distinctClocks *> checked

  final private case class Pending(name: Name, state: Shape)
  final private case class Issue(route: Route, pending: List[Pending], receipt: Shape)
  final case class IssuedField(field: Field, slot: Int)

  final case class Partial(source: Source.Partial, total: IssuedField):
    val remaining = total.copy(field = total.field.copy(name = source.balance.text))
  final private case class Cutoff(source: Source.Deadline, due: IssuedField)

  final private case class Terms(
      identity: Vector[IssuedField],
      quantity: Option[Partial],
      cutoff: Option[Cutoff]
  ):
    // A receipt echoes the identity and current balance. The total and cutoff stay on the case.
    private val matching = identity ++ quantity.map(_.remaining)
    private val stored   = matching ++ quantity.map(_.total) ++ cutoff.map(_.due)
    val required         = matching.map(_.field)
    val fields           = stored.map(_.field)
    val slots            = stored.map(_.slot)

  final private class Declaration(source: Source.Commitment, schema: Schema):
    private def findState(name: Name): Checked[Shape] =
      find(name, schema.states, "state")

    private def findInput(name: Name): Checked[Shape] =
      find(name, schema.inputs, "source event")

    def resolve: Checked[Commitment] =
      val partial = source.partial.toList
      val names =
        source.terms ++ partial.map(_.total) ++ source.deadline.map(_.due) ++ partial.map(_.balance)
      val unique  = Resolve.unique(names) *> Resolve.unique(source.pending)
      val origin  = source.origin.traverse(findState)
      val pending = source.pending.traverse(name => findState(name).map(Pending(name, _)))
      val route   = (origin, findInput(source.trigger)).mapN(Route.apply)
      val issue   = (route, pending, findInput(source.receipt)).mapN(Issue.apply)
      (unique *> issue).andThen: resolved =>
        val closed = Validated.condNec(
          !resolved.pending.exists(entry => resolved.route.state.contains(entry.state)),
          (),
          source.name.error("V127", "The issue state cannot have this commitment pending.")
        )
        (closed *> terms(resolved.route)).andThen(layout => bind(resolved, layout))

    private def terms(route: Route): Checked[Terms] =
      val available =
        route.fields.zipWithIndex.map((field, slot) => IssuedField(field, slot)).groupBy(
          _.field.name
        )
      def locate(term: Name): Checked[IssuedField] =
        available.get(term.text) match
          case Some(Vector(field)) => field.validNec
          case None => term.error(
              "V128",
              s"Missing term '${term.text}' on ${route.label}.",
              "Keep a field from the issue event or the issuing state."
            ).invalidNec
          case _ => term.error(
              "V128",
              s"Ambiguous term '${term.text}' on ${route.label}.",
              "Give the state and event fields distinct names."
            ).invalidNec
      val identity = source.terms.toVector.traverse(locate)
      val quantity = source.partial.traverse: part =>
        locate(part.total).map(Partial(part, _))
      val cutoff = source.deadline.traverse(rule => locate(rule.due).map(Cutoff(rule, _)))
      (identity, quantity, cutoff).mapN(Terms.apply)

    private def bind(issue: Issue, terms: Terms): Checked[Commitment] =
      val shape = Shape(source.name.text, terms.fields)
      val saved = issue.pending.traverse: entry =>
        positions(entry.state, entry.name, terms.fields, source.name).map(entry.state -> _)
      val evidence = positions(issue.receipt, source.receipt, terms.required, source.name)
      val deadline = terms.cutoff.traverse: cutoff =>
        Deadline.resolve(
          cutoff.source,
          schema,
          issue.route.state,
          issue.pending.map(_.state),
          issue.receipt,
          shape,
          cutoff.due.field
        )
      val lifecycle = Lifecycle.resolve(source, schema, shape, terms.required, terms.quantity)
      (saved, evidence, deadline, lifecycle).mapN: (locations, indices, timing, actions) =>
        Commitment(
          name = source.name,
          terms = shape,
          trigger = issue.route,
          issued = terms.slots,
          pending = locations.toMap,
          receipt = issue.receipt,
          evidence = indices,
          deadline = timing,
          lifecycle = actions
        )

  def positions(owner: Shape, at: Name, required: Vector[Field], duty: Name): Checked[Vector[Int]] =
    required.traverse: field =>
      owner.positions.get(field).toValidNec(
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
