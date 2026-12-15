package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked
import vow.Source.Group

object Migration:
  final class Result private[Migration] (val report: Compare.Report, mapping: Migration, at: Name):
    private val preserved = Option.unless(report.broken)(mapping)

    def converter: Option[ScalaTarget.Module] =
      preserved.map(ScalaMigration.emit)

    def generate(budget: Int): Either[Problem, Option[ScalaTarget.Generated]] =
      preserved.traverse: verified =>
        ScalaMigrationChecks.emit(verified, report.cases, at, budget).map: checks =>
          ScalaTarget.Generated(ScalaMigration.emit(verified), checks)

  def check(
      old: Verify.Checked,
      next: Verify.Checked,
      spec: Source.Migration,
      budget: Int
  ): Either[List[Problem], Result] =
    val prior   = old.plan
    val current = next.plan
    for
      _ <- header(prior, current, spec).toEither.leftMap(_.toChain.toList)
      _ <- Either.cond(
             old.proved && next.proved,
             (),
             List(spec.module.error(
               "V301",
               "Cannot migrate unresolved programs.",
               "Raise --budget first."
             ))
           )
      mapping <- new Builder(old, current, spec).resolve.toEither.leftMap(_.toChain.toList)
      report  <- Compare.migrated(mapping, budget).leftMap(p => List(p.copy(at = spec.module.at)))
    yield new Result(report, mapping, spec.module)

  private def header(old: Plan, next: Plan, spec: Source.Migration): Checked[Unit] =
    def check(at: Name, valid: Boolean, message: String): Checked[Unit] =
      Validated.condNec(valid, (), at.error("V305", message))
    List(
      check(spec.edition, spec.edition.text == "1", "Use edition 1 for a migration."),
      check(
        spec.module,
        spec.module.text == old.module.text && spec.module.text == next.module.text,
        "Both versions and the migration must name the same module."
      ),
      check(
        spec.process,
        spec.process.text == old.process && spec.process.text == next.process,
        "Both versions and the migration must name the same process."
      ),
      check(
        spec.previous,
        spec.previous.text == old.version.toString,
        s"Expected old version ${old.version}."
      ),
      check(
        spec.current,
        spec.current.text == next.version.toString,
        s"Expected new version ${next.version}."
      ),
      check(
        spec.current,
        old.version < next.version,
        "A migration requires an increasing version."
      ),
      check(
        spec.process,
        old.schema.key == next.schema.key,
        s"Cannot change the process key from ${old.schema.key} to ${next.schema.key}."
      )
    ).sequence_

  private def restriction(before: Domain, after: Domain): Option[String] =
    (before, after) match
      case (Domain.Instant, Domain.Instant) => None
      case (Domain.Key, Domain.Key)         => None
      case (Domain.Range(lo, hi, s), Domain.Range(low, high, t))
          if low <= lo && hi <= high && s == t => None
      case (Domain.Series(a, n, x), Domain.Series(b, m, y))
          if n <= m && x == y && a.forall(b.contains) => None
      case (Domain.Choice(old), Domain.Choice(current)) =>
        val missing = old.diff(current)
        Option.when(missing.nonEmpty)("Restore missing choices: " + missing.mkString(", ") + ".")
      case _ =>
        Some(s"Old: ${before.describe}. New: ${after.describe}. Retain the old domain or widen it.")

  final private class Builder(checked: Verify.Checked, next: Plan, spec: Source.Migration):
    private val old      = checked.plan
    private val from     = old.schema
    private val to       = next.schema
    private val resolver = new Resolve.Resolver(to)

    def resolve: Checked[Migration] =
      (
        group(Group.State, from.states, to.states),
        group(Group.Input, from.inputs, to.inputs),
        group(Group.Request, from.requests, to.requests)
      ).mapN(new Migration(checked, next, spec.digest, _, _, _))

    private def group(
        role: Group,
        before: List[Shape],
        after: List[Shape]
    ): Checked[Map[Shape, Construct]] =
      val rules     = spec.mappings.filter(_.group == role)
      val declared  = rules.map(_.before.name)
      val locations = declared.map(n => n.text -> n).toMap
      def at(shape: Shape): Name =
        locations.getOrElse(shape.name, spec.process)

      val explicit = rules.traverse(rule => resolver.mapping(rule, before, after, from))
      (Resolve.unique(declared), explicit).mapN((_, pairs) => pairs.toMap).andThen: mappings =>
        val complete = before.traverse: source =>
          val identity = Option.when(after.contains(source))(
            Construct(source, source.fields.indices.toVector.map(Atom.Slot.apply))
          )
          mappings.get(source).orElse(identity).toValidNec(
            spec.process.error(
              "V306",
              s"Missing ${role.label} mapping for '${source.name}'.",
              "Name every changed constructor, including pending work."
            )
          ).andThen: target =>
            val fixed = if role == Group.State then next.fixed else Nil
            val changed = fixed.find: field =>
              val prior = source.fields.indexOf(field)
              prior >= 0 && target.args(target.shape.fields.indexOf(field)) != Atom.Slot(prior)
            changed match
              case Some(field) => at(source).error(
                  "V311",
                  s"Migration changes fixed field '${field.name}' in ${source.name}.",
                  "Copy the original field directly into the new state."
                ).invalidNec
              case None => validate(source, target, at(source)).as(source -> target)
        complete.andThen: pairs =>
          val seen = scala.collection.mutable.Map.empty[Shape, Shape]
          pairs.traverse_ { case (source, target) =>
            seen.put(target.shape, source).fold(().validNec[Problem]): other =>
              at(source).error(
                "V309",
                s"Both ${other.name} and ${source.name} map to ${target.shape.name}.",
                "Keep distinct variants for different old constructors."
              ).invalidNec[Unit]
          }.as(pairs.toMap)

    private def validate(source: Shape, target: Construct, at: Name): Checked[Unit] =
      def interval(value: Atom): Option[(Int, Int)] =
        value match
          case Atom.Number(n) => Some((n, n))
          case Atom.Slot(i) => from.domains(source.fields(i).kind) match
              case Domain.Range(lo, hi, _) => Some(lo -> hi)
              case _                       => None
          case _ => None
      val unsafe = target.args.exists:
        case Atom.Calculate(_, a, op, b, lo, hi) =>
          !interval(a).zip(interval(b)).exists: (x, y) =>
            List(x._1, x._2).forall(m =>
              List(y._1, y._2).forall: n =>
                val result = Numbers.eval(m, op, n)
                result >= lo && result <= hi
            )
        case _ => false
      val mutable = old.journal.toList.flatMap(j => List(j.left, j.total))
      val derived = target.args.exists:
        case Atom.Slot(_) => false
        case value => value.parts.exists:
            case Atom.Slot(i) => mutable.contains(source.fields(i))
            case _            => false
      val kept = target.args.collect { case Atom.Slot(index) => index }.toSet
      if unsafe then
        at.error(
          "V310",
          "A calculated field can leave its target range. Widen it or use a safe formula."
        ).invalidNec
      else if derived && old.journal.exists(_.pending.contains(source)) then
        at.error("V310", "Do not derive frozen fields from adjustable journal quantities.").invalidNec
      else
        source.fields.zipWithIndex.toList.traverse_ : (field, i) =>
          val kind = field.kind
          if !kept(i) then
            at.error(
              "V308",
              s"Migration discards ${source.name}.${field.name}.",
              "Copy each prior field into the new record."
            ).invalidNec
          else
            restriction(from.domains(kind), to.domains(kind)) match
              case None => ().validNec
              case Some(hint) => at.error(
                  "V307",
                  s"Cannot carry all values of $kind through ${source.name}.${field.name}.",
                  hint
                ).invalidNec

final class Migration private (
    private[vow] val previous: Verify.Checked,
    private[vow] val next: Plan,
    private[vow] val digest: String,
    private[vow] val states: Map[Shape, Construct],
    private[vow] val inputs: Map[Shape, Construct],
    private[vow] val requests: Map[Shape, Construct]
):
  private[vow] val old: Plan = previous.plan

  private[vow] def constants: List[Int] =
    List(states, inputs, requests).flatMap(
      _.valuesIterator.flatMap(_.args.flatMap(_.parts).collect {
        case Atom.Number(n) => n
      })
    )

  private[vow] def calculated: Set[String] =
    List(states, inputs, requests).flatMap(_.valuesIterator.flatMap(_.args.collect {
      case Atom.Calculate(kind, _, _, _, _, _) => kind
    })).toSet

  private[vow] def priorRoutes: List[Route] =
    val saved  = states.map((before, after) => after.shape -> before)
    val events = inputs.map((before, after) => after.shape -> before)
    next.rules.flatMap: rule =>
      for
        input <- events.get(rule.route.input)
        state <- rule.route.state.traverse(saved.get)
      yield Route(state, input)

  private def route(before: Route): Route =
    Route(before.state.map(s => states(s).shape), inputs(before.input).shape)

  private[vow] def translate(record: Record, table: Map[Shape, Construct]): Record =
    Record.construct(table(record.shape), record.values)

  private[vow] def cell(before: Cell): Cell =
    val saved = before.state.toVector.flatMap(s => translate(s, states).values)
    new Cell(route(before.route), saved ++ translate(before.input, inputs).values)

  private[vow] def outcome(before: Outcome): Outcome =
    before match
      case r: Outcome.Reject => r
      case Outcome.Commit(state, effects) =>
        Outcome.Commit(translate(state, states), effects.map(translate(_, requests)))
