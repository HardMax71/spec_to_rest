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
      ): Either[String, (Record, List[Record])] =
        val route = Route(previous.map(_.shape), event.shape)
        val cell  = new Cell(route, previous.toVector.flatMap(_.values) ++ event.values)
        cell.decide(plan) match
          case Outcome.Commit(next, requests) => Right(next -> requests)
          case Outcome.Reject(reason)         => Left(reason)

      protected def balance(state: Record): Option[(Int, Int)] =
        def number(field: Field): Option[Int] =
          state.values.lift(state.shape.fields.indexOf(field)).collect:
            case Scalar.Number(n) => n
        Option.when(pending.contains(state.shape))(()).flatMap(_ => number(total).zip(number(left)))

      protected def revise(state: Record, promised: Int, remaining: Int): Option[Record] =
        Option.when(pending.contains(state.shape)):
          val values =
            state.values.updated(state.shape.fields.indexOf(total), Scalar.Number(promised))
              .updated(state.shape.fields.indexOf(left), Scalar.Number(remaining))
          state.copy(values = values)

private[vow] object JournalPolicy:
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
    val terms = duties.find(_.name.text == source.duty.text).flatMap: duty =>
      duty.lifecycle.progress.map: progress =>
        val offset = progress.indices.size
        (duty, duty.terms.fields(offset), duty.terms.fields(offset - 1))
    val missing =
      source.duty.error("V132", "A journal needs a commitment with partial fulfillment.")
    val checked = terms.toValidNec(missing).andThen: (duty, total, left) =>
      val shared = duties.filterNot(_.name.text == duty.name.text).exists: other =>
        other.terms.fields.exists(f => f == total || f == left)
      val positive = schema.domains(total.kind) match
        case Domain.Range(1, _, 0) => true
        case _                     => false
      if shared then
        source.duty.error("V132", "Use separate quantity fields for other commitments.").invalidNec
      else if !positive then
        source.duty.error("V132", "Journal quantities must start at one.").invalidNec
      else (total, left, duty.pending.keys.toList.sortBy(_.name)).validNec
    (checked, identity, actor(source.amender), actor(source.corrector), actor(source.reverser)).mapN:
      (data, id, amend, correct, reverse) =>
        JournalPolicy(
          source.duty.text,
          id,
          data._1,
          data._2,
          data._3,
          amend,
          correct,
          reverse,
          ports
        )
