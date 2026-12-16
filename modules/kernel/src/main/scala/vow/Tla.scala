package vow

import vow.Explore.Report
import vow.Temporal.Property
import vow.isabelle.DecisionCore as Core

private[vow] object Tla:
  final case class Model(source: String, every: Boolean, negated: Boolean, states: Int):
    val invariant = Core.obligation_of(every) match
      case Core.Safety()   => true
      case Core.Eventual() => false

    def interpret(result: Boolean): Boolean =
      Core.recover_verdict(every, negated, result)

    def config: String =
      val assertion = if invariant then "INVARIANT" else "PROPERTY"
      s"SPECIFICATION Spec\n$assertion Check\nCHECK_DEADLOCK FALSE\n"

  final case class Job(
      model: Model,
      flow: Flow,
      cases: Int,
      proof: Boolean,
      budget: Int,
      reference: () => Report
  ):
    private def verdict(holds: Boolean): Report =
      val heading = if holds then s"PASS  ${flow.name.text}\n\nThe property holds."
      else s"V413  ${flow.name.text} failed this check."
      Report(if holds then 0 else 1, s"$heading\n\nTLC checked $cases cases.\n${flow.inputScope}")

    def confirm(holds: Boolean): Report =
      val direct = !proof && budget == Verify.DefaultBudget
      // TLC composes the cases itself. Build the product locally only for small
      // cross-checks, counterexample traces, explicit budgets or proof certificates.
      lazy val local = reference()
      val large      = cases > 1 && math.pow(model.states.toDouble, cases.toDouble) > budget
      if direct && large then verdict(holds)
      else if local.status == 3 then local
      else if holds != (local.status == 0) then
        Report(3, "V403  TLC and the branching-time checker disagree. No result was accepted.")
      else if proof then local
      else local.copy(text = local.text + "\nTLC confirmed this result.")

  final private case class Query(
      every: Boolean,
      negated: Boolean,
      guard: Option[Property],
      goal: Property
  )

  private def fragment(property: Property, negate: Boolean): Option[Query] =
    property match
      case Property.Not(child) => fragment(child, !negate)
      case Property.Next(every, goal) if Temporal.observation(goal) =>
        Some(Query(every, negate, None, goal))
      case Property.Until(every, before, goal)
          if Temporal.observation(before) && Temporal.observation(goal) =>
        Some(Query(every, negate, Some(before), goal))
      case _ => None

  def compile(property: Property, cases: Int, graph: => Option[Reachable]): Option[Model] =
    for
      query  <- fragment(property, false)
      single <- graph
      model  <- new Encoder(single, cases).render(query)
    yield model

  final private class Encoder(single: Reachable, count: Int):
    private val states = single.nodes.map(_.cases.head)
    private val done   = set(states.indices.filter(single.finished))
    private val moves =
      single.edges.map(edges => set(edges.map(_.dest).distinct)).mkString("<<", ", ", ">>")

    private def set(indices: Seq[Int]): String =
      indices.map(_ + 1).mkString("{", ", ", "}")

    private def capacity: String =
      val limits = single.flow.capacities.map: resource =>
        val weights = states.map(resource.usage).mkString("<<", ", ", ">>")
        s"Used(p, $weights) <= ${resource.size}"
      if limits.isEmpty then "TRUE" else limits.mkString(" /\\ ")

    private def condition(term: Property): Option[String] =
      term match
        case Property.True              => Some("TRUE")
        case Property.Finished(None)    => Some("Finished(p)")
        case Property.Finished(Some(i)) => Some(s"(p[${i + 1}] \\in Done)")
        case Property.Deadlock          => Some("(~Finished(p) /\\ Moves(p) = {})")
        case Property.At(i, actor, state) =>
          val ids =
            states.indices.filter(index => states(index).get(actor).exists(_.shape.name == state))
          Some(s"(p[${i + 1}] \\in ${set(ids)})")
        case Property.Not(child) => condition(child).map(value => s"~($value)")
        case Property.Both(a, b) =>
          for
            left  <- condition(a)
            right <- condition(b)
          yield s"($left /\\ $right)"
        case _ => None

    def render(query: Query): Option[Model] =
      val guard = query.guard.fold(Option("FALSE"))(condition)
      for
        before <- guard
        goal   <- condition(query.goal)
      yield
        val initial = if query.guard.isEmpty then "0" else "Observe(pos)"
        val check   = if query.every then "<>(outcome = 1)" else "outcome # 1"
        // A retry can leave the business state unchanged. The pulse distinguishes that
        // accepted event from a TLA+ stuttering step, without fairness between cases.
        val source = s"""---- MODULE Vow ----
          |EXTENDS Naturals, FiniteSets
          |VARIABLES pos, pulse, outcome
          |vars == <<pos, pulse, outcome>>
          |Cases == 1..$count
          |Edges == $moves
          |Done == $done
          |Finished(p) == \\A i \\in Cases : p[i] \\in Done
          |Used(p, w) == Cardinality(UNION {{<<i,k>> : k \\in 1..w[p[i]]} : i \\in Cases})
          |Allowed(p) == $capacity
          |Candidates(p) == UNION {{[p EXCEPT ![i] = j] : j \\in Edges[p[i]]} : i \\in Cases}
          |Moves(p) == {q \\in Candidates(p) : Allowed(q)}
          |Successors(p) == IF Moves(p) = {} THEN {p} ELSE Moves(p)
          |Observe(p) == IF $goal THEN 1 ELSE IF $before THEN 0 ELSE 2
          |Init == /\\ pos = [i \\in Cases |-> 1]
          |        /\\ pulse = FALSE
          |        /\\ outcome = $initial
          |Next == /\\ pos' \\in Successors(pos)
          |        /\\ pulse' = ~pulse
          |        /\\ outcome' = IF outcome = 0 THEN Observe(pos') ELSE outcome
          |Spec == Init /\\ [][Next]_vars /\\ WF_vars(Next)
          |Check == $check
          |====
          |""".stripMargin
        Model(source, query.every, query.negated, states.size)
