package vowfox.testgen

import cats.syntax.all.*
import vowfox.ir.Naming
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation

final private[testgen] case class PythonFixture(
    args: List[(String, String)],
    setup: List[String],
    checks: List[String]
)

private[testgen] object PythonFixture:
  def prepare(
      pop: ProfiledOperation,
      op: operation_decl,
      ir: ServiceIRFull,
      reject: Option[expr] = None
  ): Either[String, PythonFixture] =
    val ctx = TestCtx.fromOperation(op, ir, CaptureMode.PreState, None)
    val reserved =
      Set("pre_state", "post_state", "seed", "client", "row", "response", "response_data")
    def render(e: expr): Either[String, String] =
      ExprToPython.translate(e, ctx) match
        case Translated.Emit(text)      => Right(text)
        case Translated.Skip(reason, _) => Left(s"unsupported fixture check: $reason")
    for
      plan <- SeedPlan.derive(op, ir, reject)
      args <- TestFormat.inputArbs(pop, ir, PythonHypothesisStrategy)
      _ <- Either.cond(
             args.forall((name, _) => !reserved(name) && !name.startsWith("_fixture_")),
             (),
             "unsupported input name conflicts with the test harness"
           )
      assigned   <- plan.assignments.toList.traverse((slot, value) => render(value).map(slot -> _))
      checks     <- plan.checks.traverse(render)
      invariants <- svcInvariants(ir).traverse(inv => render(invBody(inv)))
      seeds <- plan.rows.zipWithIndex.traverse: (binding, index) =>
                 val entity   = binding.entity
                 val strategy = Strategies.specForEntity(entity, ir, PythonHypothesisStrategy)
                 val param    = s"_fixture_$index"
                 val path     = Naming.toSnakeCase(entName(entity))
                 val fix = assigned.collect:
                   case (SeedPlan.Slot.Field(s, name), value) if s == binding.state =>
                     s"row[${ExprToPython.pyString(name)}] = $value"
                 val lines =
                   List(s"row = dict($param)") ++ fix ++ StateMachineTests.invariantRepairLines(
                     entity
                   ) ++ List(
                     s"""seed = client.post("/admin/seed/$path", json=row)""",
                     "assert seed.status_code == 201, seed.text",
                     s"${binding.input} = seed.json()[${ExprToPython.pyString(binding.key)}]"
                   )
                 Either.cond(
                   strategy.skipped.isEmpty,
                   (param -> s"${strategy.functionName}()", lines),
                   strategy.skipped.mkString(", ")
                 )
    yield
      val fixed = assigned.collect { case (SeedPlan.Slot.Input(n), value) => (n, value) }
      val bound = plan.rows.map(_.input).toSet ++ fixed.map(_._1)
      PythonFixture(
        args.filterNot((n, _) => bound(n)) ++ seeds.map(_._1),
        fixed.map((n, v) => s"$n = $v") ++ seeds.flatMap(_._2),
        invariants.map(text => s"assume($text)") ++ checks.map(text =>
          s"""assert $text, "seed violates the expected precondition""""
        )
      )
