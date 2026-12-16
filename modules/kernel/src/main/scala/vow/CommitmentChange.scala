package vow

private[vow] object CommitmentChange:
  final case class Finding(name: String, failure: Option[String]):
    def render: String =
      failure.fold(s"New commitment '$name'.")(reason =>
        s"Commitment '$name' failed. $reason"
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
          val bindings = origin.fold(Vector.empty[Atom])(_.args) ++ trigger.args.map:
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
            def input(event: Shape): Construct =
              translated(event, _.inputs)
            deadlineChange(before, after, states, evidence, input)
              .orElse(lifecycleChange(before.lifecycle, after.lifecycle, states, input))
              .orElse:
                old.schema.states.collectFirst:
                  case prior if !preserved(before, after, prior, states(prior)) =>
                    s"Mapping ${prior.name} to ${states(prior).shape.name} changes the outstanding terms."
      error.map(reason => Finding(name, Some(reason)))
    val added = next.commitments.filterNot(d => previous(d.name.text)).map: duty =>
      val name = duty.name.text
      val violation = old.schema.states.collectFirst:
        case state if duty.pending.contains(states(state).shape) =>
          s"Existing ${state.name} would acquire a new duty."
        case state if duty.lifecycle.outcomes.exists(_.shape == states(state).shape) =>
          s"Existing ${state.name} would acquire an outcome without evidence."
        case state if duty.deadline.exists(_.status(states(state).shape).isDefined) =>
          s"Existing ${state.name} would acquire a settlement without a receipt."
      Finding(name, violation)
    val journal = (old.journal, next.journal) match
      case (None, None) => Nil
      case (Some(a), Some(b)) =>
        val reattributed = old.schema.inputs.find: event =>
          val mapped = translated(event, _.inputs).shape
          event.name.takeWhile(_ != '.') != mapped.name.takeWhile(_ != '.')
        val change =
          if a.duty != b.duty || a.key != b.key || a.amender != b.amender ||
            a.corrector != b.corrector || a.reverser != b.reverser ||
            !a.ports.forall((port, owner) => b.ports.get(port).contains(owner))
          then Some("The journal identity or authority changed.")
          else if reattributed.nonEmpty then
            reattributed.map(event => s"Keep the original journal source for ${event.name}.")
          else
            a.pending.collectFirst:
              case state
                  if List(a.total, a.left).exists(field =>
                    states(state).args.count(_ == Atom.Slot(state.positions(field))) != 1
                  ) =>
                s"Keep exactly one copy of each adjustable quantity in ${state.name}."
        change.toList.map(reason => Finding(a.duty, Some(reason)))
      case (Some(a), None) => List(Finding(a.duty, Some("The journal was removed.")))
      case (None, Some(b)) =>
        if previous(b.duty) then
          List(Finding(b.duty, Some("Existing cases have no receipt journal.")))
        else Nil
    lost ++ added ++ journal

  private def lifecycleChange(
      old: Lifecycle,
      next: Lifecycle,
      states: Map[Shape, Construct],
      input: Shape => Construct
  ): Option[String] =
    def retained(before: Option[TermBinding], after: Option[TermBinding], event: Boolean): Boolean =
      (before, after) match
        case (None, None) => true
        case (Some(a), Some(b)) =>
          val mapped = if event then input(a.shape) else states(a.shape)
          mapped.shape == b.shape && same(a.indices, b.indices, mapped.args) &&
          (!event || sourceEvent(a.shape) == sourceEvent(mapped.shape))
        case _ => false
    if !retained(old.progress.map(_.report), next.progress.map(_.report), true) then
      Some("The partial report source or remaining balance changed.")
    else if !retained(old.fulfilled, next.fulfilled, false) then
      Some("The fulfillment record changed.")
    else if old.cancel.flatMap(_.origin).map(s => states(s).shape) != next.cancel.flatMap(
        _.origin
      ) ||
      !retained(old.cancel.map(_.release), next.cancel.map(_.release), true) ||
      !retained(old.cancel.map(_.target), next.cancel.map(_.target), false)
    then Some("The cancellation authority, eligibility or retained terms changed.")
    else if old.remedy.map(_.name.text) != next.remedy.map(_.name.text) ||
      !retained(old.remedy.map(_.proof), next.remedy.map(_.proof), true) ||
      !retained(old.remedy.map(_.target), next.remedy.map(_.target), false)
    then Some("The compensation duty, receipt or retained terms changed.")
    else None

  private def deadlineChange(
      before: Commitment,
      after: Commitment,
      states: Map[Shape, Construct],
      evidence: Construct,
      input: Shape => Construct
  ): Option[String] =
    def copies(from: Shape, target: Construct, field: Field): Boolean =
      from.positions.get(field).exists: original =>
        target.shape.positions.get(field).exists: destination =>
          target.args(destination) == Atom.Slot(original)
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
