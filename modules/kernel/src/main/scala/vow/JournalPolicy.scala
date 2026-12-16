package vow

import cats.syntax.all.*
import vow.Resolve.Checked

final private[vow] case class JournalPolicy(
    duty: String,
    key: String,
    total: Field,
    left: Field,
    pending: List[Shape],
    amender: String,
    corrector: String,
    reverser: String,
    ports: Map[String, String]
):
  def describe: String =
    s"journal $duty by $key | amend by $amender | correct by $corrector | reverse by $reverser"

  def rules(plan: Plan): JournalRules[Record, Record, Record, Int, Int, String] =
    new JournalRules[Record, Record, Record, Int, Int, String](amender, corrector, reverser):
      protected def receive(
          previous: Option[Record],
          event: Record
      ): Either[String, JournalRules.Delivery[Record, Record]] =
        Cell(previous, event).decide(plan) match
          case Outcome.Commit(next, requests) => Right(JournalRules.Delivery(next, requests))
          case Outcome.Reject(reason)         => Left(reason)

      protected def balance(state: Record): Option[JournalRules.Balance] =
        def number(field: Field): Option[Int] =
          state.shape.positions.get(field).map(state.values).collect:
            case Scalar.Number(n) => n
        if pending.contains(state.shape) then
          (number(total), number(left)).mapN(JournalRules.Balance.apply)
        else None

      protected def revise(state: Record, updated: JournalRules.Balance): Option[Record] =
        Option.when(pending.contains(state.shape)):
          val values =
            state.values.updated(state.shape.positions(total), Scalar.Number(updated.total))
              .updated(state.shape.positions(left), Scalar.Number(updated.remaining))
          state.copy(values = values)

private[vow] object JournalPolicy:
  final private case class Quantities(total: Field, remaining: Field, pending: List[Shape])

  def resolve(
      source: Source.Journal,
      schema: Schema,
      duties: List[Commitment]
  ): Checked[JournalPolicy] =
    val ports = schema.inputs.map: shape =>
      val name = shape.name.takeWhile(_ != '.')
      name -> shape.owner.getOrElse(name)
    .toMap
    def actor(name: Name): Checked[String] =
      Option.when(ports.contains(name.text))(name.text)
        .toValidNec(name.error(
          "V132",
          s"Unknown journal source '${name.text}'.",
          "Use a declared source port."
        ))
    val key = schema.domains.collectFirst:
      case (kind, Domain.Key) if schema.aliases.getOrElse(kind, kind) == source.key.text => kind
    val identity =
      key.toValidNec(source.key.error("V132", "Declare a key type for journal entry IDs."))
    val quantities =
      for
        duty     <- duties.find(_.name.text == source.duty.text)
        progress <- duty.lifecycle.progress
      yield Quantities(
        progress.total,
        progress.remaining,
        duty.pending.keysIterator.toList.sortBy(_.name)
      )
    val missing =
      source.duty.error("V132", "A journal needs a commitment with partial fulfillment.")
    val checked = quantities.toValidNec(missing).andThen: fields =>
      val shared = duties.filterNot(_.name.text == source.duty.text).exists: other =>
        other.terms.fields.contains(fields.total) || other.terms.fields.contains(fields.remaining)
      val positive = schema.domains(fields.total.kind) match
        case Domain.Range(1, _, 0) => true
        case _                     => false
      if shared then
        source.duty.error("V132", "Use separate quantity fields for other commitments.").invalidNec
      else if !positive then
        source.duty.error("V132", "Journal quantities must start at one.").invalidNec
      else fields.validNec
    (checked, identity, actor(source.amender), actor(source.corrector), actor(source.reverser)).mapN:
      (fields, id, amend, correct, reverse) =>
        JournalPolicy(
          duty = source.duty.text,
          key = id,
          total = fields.total,
          left = fields.remaining,
          pending = fields.pending,
          amender = amend,
          corrector = correct,
          reverser = reverse,
          ports = ports
        )
