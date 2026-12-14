package vow

private[vow] object CommitmentChange:
  final case class Finding(name: String, failure: Option[String]):
    def render: String =
      failure.fold(s"REVIEW | New commitment '$name'.")(reason =>
        s"BROKEN COMMITMENT | $name | $reason"
      )

  def check(old: Plan, next: Plan, mapping: Option[Migration]): List[Finding] =
    def translated(shape: Shape, table: Migration => Map[Shape, Construct]): Construct =
      mapping.fold(Construct(shape, shape.fields.indices.toVector.map(Atom.Slot.apply)))(m =>
        table(m)(shape)
      )

    val current  = next.commitments.map(d => d.name.text -> d).toMap
    val previous = old.commitments.map(_.name.text).toSet
    val states   = old.schema.states.map(s => s -> translated(s, _.states)).toMap
    val lost = old.commitments.flatMap: before =>
      val name = before.name.text
      val error = current.get(name) match
        case None => Some("The declaration was removed.")
        case Some(after) =>
          val trigger  = translated(before.trigger.input, _.inputs)
          val evidence = translated(before.receipt, _.inputs)
          val origin   = before.trigger.state.map(states)
          val width    = before.trigger.state.fold(0)(_.fields.size)
          val bindings = origin.toVector.flatMap(_.args) ++ trigger.args.map:
            case Atom.Slot(index) => Atom.Slot(index + width)
            case other            => other
          if before.terms != after.terms then Some("The protected terms changed.")
          else if after.trigger != Route(origin.map(_.shape), trigger.shape) ||
            sourceEvent(before.trigger.input) != sourceEvent(trigger.shape) ||
            !same(before.issued, after.issued, bindings)
          then Some("The issuing event or its terms changed.")
          else if evidence.shape != after.receipt ||
            sourceEvent(before.receipt) != sourceEvent(evidence.shape) ||
            !same(before.evidence, after.evidence, evidence.args)
          then Some("The required receipt changed.")
          else
            deadlineChange(before, after, states, evidence, s => translated(s, _.inputs)).orElse:
              old.schema.states.collectFirst:
                case prior if !preserved(before, after, prior, states(prior)) =>
                  s"Mapping ${prior.name} to ${states(prior).shape.name} changes the outstanding terms."
      error.map(reason => Finding(name, Some(reason)))
    val added = next.commitments.filterNot(d => previous(d.name.text)).map: duty =>
      val name = duty.name.text
      val violation = old.schema.states.collectFirst:
        case state if duty.pending.contains(states(state).shape) =>
          s"Existing ${state.name} would acquire a new duty."
        case state if duty.deadline.exists(_.status(states(state).shape).isDefined) =>
          s"Existing ${state.name} would acquire a settlement without a receipt."
      Finding(name, violation)
    lost ++ added

  private def deadlineChange(
      before: Commitment,
      after: Commitment,
      states: Map[Shape, Construct],
      evidence: Construct,
      input: Shape => Construct
  ): Option[String] =
    def copies(from: Shape, target: Construct, field: Field): Boolean =
      target.args.lift(target.shape.fields.indexOf(field)).contains(
        Atom.Slot(from.fields.indexOf(field))
      )
    (before.deadline, after.deadline) match
      case (None, None) => None
      case (Some(old), Some(next)) =>
        val tick = input(old.clock)
        if old.due != next.due || old.inclusive != next.inclusive then
          Some("The deadline field or cutoff boundary changed.")
        else if tick.shape != next.clock || sourceEvent(old.clock) != sourceEvent(tick.shape) ||
          old.reading != next.reading || !copies(old.clock, tick, old.reading)
        then Some(s"Keep the clock event ${old.clock.name} and its reading '${old.reading.name}'.")
        else if old.stamp != next.stamp || !copies(before.receipt, evidence, old.stamp) then
          Some(s"Keep the trusted receipt time '${old.stamp.name}' from ${before.receipt.name}.")
        else
          states.keys.toList.sortBy(_.name).collectFirst:
            case prior if old.status(prior) != next.status(states(prior).shape) =>
              s"Mapping ${prior.name} to ${states(prior).shape.name} changes the deadline status."
            case prior
                if old.status(prior).exists(_ != Deadline.Status.Overdue) &&
                  !old.audit.forall(copies(prior, states(prior), _)) =>
              s"Mapping ${prior.name} to ${states(prior).shape.name} changes the settlement evidence."
      case _ => Some("The deadline declaration was added or removed.")

  private def sourceEvent(event: Shape): String =
    event.owner.fold(event.name)(port => port + event.name.dropWhile(_ != '.'))

  private def same(old: Vector[Int], current: Vector[Int], bindings: Vector[Atom]): Boolean =
    current.map(bindings) == old.map(Atom.Slot.apply)

  private def preserved(
      before: Commitment,
      after: Commitment,
      state: Shape,
      target: Construct
  ): Boolean =
    (before.pending.get(state), after.pending.get(target.shape)) match
      case (None, None)       => true
      case (Some(a), Some(b)) => same(a, b, target.args)
      case _                  => false
