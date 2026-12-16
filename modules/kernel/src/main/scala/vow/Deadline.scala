package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked

final private[vow] case class Deadline private (
    due: Field,
    inclusive: Boolean,
    clock: Shape,
    reading: Field,
    overdue: Shape,
    stamp: Field,
    timely: Shape,
    late: Shape,
    audit: Vector[Field]
):
  def describe: String =
    val boundary = if inclusive then "inclusive" else "exclusive"
    s"deadline ${due.name} $boundary | check on ${clock.name} at ${reading.name} overdue ${overdue.name}" +
      s" | receipt at ${stamp.name} timely ${timely.name} late ${late.name}"

  def status(shape: Shape): Option[Deadline.Status] =
    if shape == overdue then Some(Deadline.Status.Overdue)
    else if shape == timely then Some(Deadline.Status.Timely)
    else Option.when(shape == late)(Deadline.Status.Late)

  private def read(record: Record, field: Field): Scalar =
    record.values(record.shape.positions(field))

  private def onTime(state: Record, input: Record, field: Field): Boolean =
    val limit = if inclusive then Comparison.Le else Comparison.Lt
    limit.holds(read(input, field), read(state, due))

  def violation(cell: Cell, committed: Option[Record], duty: Commitment): Option[String] =
    if cell.route.input == clock then
      val expired = cell.state.exists: state =>
        duty.pending.contains(state.shape) && state.shape != overdue && !onTime(
          state,
          cell.input,
          reading
        )
      if expired then
        val op = if inclusive then ">" else ">="
        Option.unless(committed.exists(_.shape == overdue))(
          s"The first check with ${reading.name} $op ${due.name} must enter ${overdue.name}."
        )
      else
        val op = if inclusive then "<=" else "<"
        Option.when(committed.isDefined)(
          s"Reject a check when ${reading.name} $op ${due.name}, after escalation or without an open commitment."
        )
    else if cell.route.input == duty.receipt then
      for
        state   <- cell.state
        next    <- committed
        expected = if onTime(state, cell.input, stamp) then timely else late
        if next.shape != expected || audit.exists: field =>
          read(next, field) != read(if field == stamp then cell.input else state, field)
      yield s"Settle in ${expected.name} with the original terms and ${stamp.name} from the receipt."
    else
      committed.flatMap: next =>
        val prior = cell.state.flatMap(s => status(s.shape))
        if prior != status(next.shape) then
          Some(
            s"Only ${clock.name} can mark a deadline overdue and only ${duty.receipt.name} can settle it."
          )
        else if prior.exists(_ != Deadline.Status.Overdue) && cell.state.exists(s =>
            audit.exists(f => read(s, f) != read(next, f))
          )
        then
          Some("Preserve the original terms and receipt time after settlement.")
        else None

private[vow] object Deadline:
  enum Status derives CanEqual:
    case Overdue, Timely, Late

  def resolve(
      source: Source.Deadline,
      schema: Schema,
      origin: Option[Shape],
      pending: List[Shape],
      receipt: Shape,
      terms: Shape,
      due: Field
  ): Checked[Deadline] =
    val stamp   = Field(source.stamp.text, due.kind)
    val reading = Field(source.reading.text, due.kind)
    val audit   = terms.fields :+ stamp
    def validate(condition: Boolean, at: Name, message: String): Checked[Unit] =
      Validated.condNec(condition, (), at.error("V130", message))
    def outcome(name: Name): Checked[Shape] =
      Commitment.find(name, schema.states, "state").andThen: state =>
        val settled = validate(
          !pending.contains(state) && !origin.contains(state),
          name,
          "Choose a settled state outside the issue and pending states."
        )
        val saved = audit.traverse_ : field =>
          validate(
            state.fields.contains(field),
            name,
            s"${state.name} must retain '${field.name}: ${field.kind}'."
          )
        (settled *> saved).as(state)
    val clock = Commitment.find(source.clock, schema.inputs, "source event").andThen: event =>
      validate(
        event.fields.contains(reading),
        source.reading,
        s"${event.name} needs '${reading.name}: ${reading.kind}' for deadline checks."
      ).as(event)
    val overdue = Commitment.find(source.overdue, schema.states, "state").andThen: state =>
      validate(
        pending.contains(state) && pending.size > 1,
        source.overdue,
        "List the overdue state and at least one other state as pending."
      ).as(state)
    val dueType = validate(
      schema.domains(due.kind) == Domain.Instant,
      source.due,
      "The deadline must be an instant."
    )
    val receiptTime = validate(
      receipt.fields.contains(stamp) && !terms.fields.exists(_.name == stamp.name),
      source.stamp,
      s"${receipt.name} needs a separate receipt timestamp '${stamp.name}: ${stamp.kind}'."
    )
    val outcomes = validate(
      source.timely.text != source.late.text,
      source.late,
      "Choose distinct timely and late states."
    )
    val fields = dueType *> receiptTime *> outcomes
    fields *> (clock, overdue, outcome(source.timely), outcome(source.late)).mapN:
      (tick, expired, timely, late) =>
        Deadline(due, source.inclusive, tick, reading, expired, stamp, timely, late, audit)
