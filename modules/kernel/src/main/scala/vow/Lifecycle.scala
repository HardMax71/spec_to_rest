package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked

final private[vow] case class TermBinding(shape: Shape, indices: Vector[Int]):
  def values(record: Record): Vector[Scalar] =
    indices.map(record.values)

  def matches(input: Record, terms: Vector[Scalar]): Boolean =
    values(input) == terms.take(indices.size)

  def requireTerms(next: Option[Record], terms: Vector[Scalar]): Option[String] =
    Option.unless(next.exists(r => r.shape == shape && values(r) == terms))(
      s"Enter ${shape.name} with the original terms and current balance."
    )

final private[vow] case class Compensation(name: Name, proof: TermBinding, target: TermBinding)
final private[vow] case class Cancellation(
    origin: Option[Shape],
    release: TermBinding,
    target: TermBinding,
    remedy: Option[Compensation]
)

final private[vow] case class Progress(
    report: TermBinding,
    total: Field,
    remaining: Field,
    remainingIndex: Int
)

final private[vow] case class Lifecycle private (
    progress: Option[Progress],
    fulfilled: Option[TermBinding],
    cancel: Option[Cancellation]
):
  val remedy: Option[Compensation] = cancel.flatMap(_.remedy)
  val outcomes: List[TermBinding] =
    fulfilled.toList ++ cancel.map(_.target) ++ remedy.map(_.target)

  def compensation(terms: Shape): Option[Projection] =
    for
      release <- cancel
      credit  <- release.remedy
    yield Projection(
      terms.copy(name = credit.name.text),
      Map(release.target.shape -> release.target.indices)
    )

  def cancels(event: Shape): Boolean =
    cancel.exists(_.release.shape == event)

  def cancellationRoutes(pending: List[Shape]): List[Route] =
    cancel.toList.flatMap: release =>
      val origins = release.origin.fold(pending)(List(_))
      origins.map(s => Route(Some(s), release.release.shape)) ++
        release.remedy.map(r => Route(Some(release.target.shape), r.proof.shape))

  def describe(receipt: Shape, deadline: Option[Deadline]): String =
    val partial = progress.fold(""): part =>
      s" | partial on ${part.report.shape.name} remaining ${part.remaining.name} from ${part.total.name}"
    val closed = fulfilled.fold("")(b => s" into ${b.shape.name}")
    val release = cancel.fold(""): rule =>
      val origin = rule.origin.fold("")(s => s" in ${s.name}")
      val repair = rule.remedy.fold("")(r =>
        s" compensate ${r.name.text} on ${r.proof.shape.name} into ${r.target.shape.name}"
      )
      s" | cancel$origin on ${rule.release.shape.name} into ${rule.target.shape.name}$repair"
    val time = deadline.fold("")(policy => " | " + policy.describe)
    s"$partial | settle on ${receipt.name}$closed$time$release"

  def check(
      cell: Cell,
      committed: Option[Record],
      before: Option[Record],
      after: Option[Record],
      schema: Schema,
      receipt: Shape
  ): Option[String] =
    val input = cell.input
    def reject(message: String): Option[String] =
      Option.when(committed.isDefined)(message)
    (progress, cancel) match
      case (Some(part), _) if part.report.shape == input.shape =>
        val claim = part.report.values(input)
        val index = part.remainingIndex
        val expected = before.filter: due =>
          due.values.take(index) == claim.take(index) &&
            Comparison.Lt.holds(claim(index), due.values(index))
        expected match
          case None =>
            reject("Reject a partial report without a matching, strictly smaller balance.")
          case Some(due) =>
            val updated = due.copy(values = due.values.updated(index, claim(index)))
            Option.unless(after.contains(updated) && committed.map(_.shape) == cell.route.state)(
              s"Keep this state pending with ${updated.render(schema)}."
            )
      case (_, Some(rule)) if rule.release.shape == input.shape =>
        before match
          case Some(due)
              if rule.origin.forall(cell.route.state.contains) && rule.release.matches(
                input,
                due.values
              ) =>
            rule.target.requireTerms(committed, due.values)
          case _ =>
            reject("Reject a cancellation outside its authorized state or with mismatched terms.")
      case (_, Some(rule)) if rule.remedy.exists(_.proof.shape == input.shape) =>
        rule.remedy.flatMap: credit =>
          cell.state.filter(_.shape == rule.target.shape) match
            case None => reject(s"Reject evidence without outstanding ${credit.name.text}.")
            case Some(saved) =>
              val owed = rule.target.values(saved)
              if credit.proof.matches(input, owed) then credit.target.requireTerms(committed, owed)
              else reject(s"Reject compensation that does not match ${credit.name.text}.")
      case _ if committed.isDefined && before != after =>
        Some(before.fold("Cannot open a commitment without its issue event.")(due =>
          s"Keep ${due.render(schema)} unchanged until ${receipt.name} matches."
        ))
      case _ =>
        committed.flatMap: next =>
          outcomes.collectFirst:
            case site if cell.route.state.contains(site.shape) != (next.shape == site.shape) =>
              s"Only its declared evidence can establish ${site.shape.name}. Preserve it afterwards."
            case site
                if next.shape == site.shape && cell.state.exists(s =>
                  site.values(s) != site.values(next)
                ) =>
              s"Preserve the terms recorded in ${site.shape.name}."

private[vow] object Lifecycle:
  def resolve(
      source: Source.Commitment,
      schema: Schema,
      terms: Shape,
      required: Vector[Field],
      quantity: Option[Commitment.Partial]
  ): Checked[Lifecycle] =
    def validate(condition: Boolean, at: Name, message: String): Checked[Unit] =
      Validated.condNec(condition, (), at.error("V131", message))
    def event(name: Name): Checked[TermBinding] =
      Commitment.find(name, schema.inputs, "source event").andThen: shape =>
        Commitment.positions(shape, name, required, source.name).map(TermBinding(shape, _))
    def outcome(name: Name): Checked[TermBinding] =
      Commitment.find(name, schema.states, "state").andThen: state =>
        Commitment.positions(state, name, terms.fields, source.name).map(TermBinding(state, _))
    val partial = quantity.traverse: part =>
      val total     = part.total.field
      val remaining = part.remaining.field
      val domain    = schema.domains(total.kind)
      val positive = domain match
        case Domain.Range(low, high, 0) => low > 0 && low < high
        case _                          => false
      validate(
        positive,
        part.source.total,
        "Use a positive integer range with at least two balances."
      )
        .andThen(_ => event(part.source.report))
        .map(report => Progress(report, total, remaining, required.indexOf(remaining)))
    val release = source.cancellation.traverse: rule =>
      val origin = rule.origin.traverse: at =>
        validate(source.pending.exists(_.text == at.text), at, "Cancel only from a pending state.")
          .andThen(_ => Commitment.find(at, schema.states, "state"))
      val remedy = rule.compensation.traverse: credit =>
        (event(credit.proof), outcome(credit.target)).mapN(Compensation(credit.name, _, _))
      (origin, event(rule.release), outcome(rule.target), remedy).mapN(Cancellation.apply)
    val destinations = source.fulfilled.toList ++ source.cancellation.toList.flatMap: rule =>
      rule.target :: rule.compensation.toList.map(_.target)
    val reserved = source.pending ++ source.origin ++ source.deadline.toList.flatMap(d =>
      List(d.timely, d.late)
    )
    val distinct = destinations.traverse_ : at =>
      validate(
        !reserved.exists(_.text == at.text),
        at,
        "Choose a separate outcome outside the issue, pending and deadline states."
      )
    val complete = validate(
      (source.partial.isEmpty && source.cancellation.isEmpty) ||
        source.fulfilled.isDefined || source.deadline.isDefined,
      source.receipt,
      "Name the fulfilled state with 'into' or provide deadline outcomes."
    )
    val valid = Resolve.unique(destinations) *> distinct *> complete
    valid *> (partial, source.fulfilled.traverse(outcome), release).mapN(Lifecycle.apply)
