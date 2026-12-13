package vowfox.verify.z3

import cats.syntax.all.*
import vowfox.ir.VerifyError
import vowfox.verify.z3.ArtifactStateEntry.Const
import vowfox.verify.z3.Z3Expr.And
import vowfox.verify.z3.Z3Expr.App
import vowfox.verify.z3.Z3Expr.Cmp
import vowfox.verify.z3.Z3Expr.IntLit
import vowfox.verify.z3.Z3Expr.Not
import vowfox.verify.z3.Z3Expr.Or

private[z3] object TraceEncoding:
  def create(
      base: Z3Script,
      start: Z3Script,
      goal: Z3Script,
      actions: List[(String, Z3Script)],
      kind: SearchKind,
      fair: List[String]
  ): Either[VerifyError, TraceEncoding] =
    val fields = base.artifact.state.collect { case c: Const => c }
    val names  = fields.flatMap(f => List(f.funcName, f.funcNamePost))
    def supported(script: Z3Script): Boolean =
      val params  = script.artifact.inputs ++ script.artifact.outputs
      val symbols = names.toSet ++ params.map(_.funcName)
      script.sorts.isEmpty && script.funcs.forall: d =>
        d.argSorts
          .isEmpty && symbols(d.name) && (d.resultSort == Z3Sort.Int || d.resultSort == Z3Sort.Bool)
    val scripts = List(base, start, goal) ++ actions.map(_._2)
    if fields.size != base.artifact.state.size || !scripts.forall(supported) then
      Left(VerifyError.Translator(
        "trace search requires scalar Int or Bool state, inputs, outputs and no auxiliary functions"
      ))
    else if names.distinct.size != names.size then
      Left(VerifyError.Translator("state names overlap with generated post-state symbols"))
    else Right(TraceEncoding(fields, base, start, goal, actions, kind, fair))

final private[z3] class TraceEncoding(
    fields: List[Const],
    base: Z3Script,
    start: Z3Script,
    goal: Z3Script,
    actions: List[(String, Z3Script)],
    val kind: SearchKind,
    val fair: List[String]
):
  private val post = fields.map(f => f.funcNamePost -> f.funcName).toMap

  private def name(symbol: String, time: Int): String =
    s"t${time}_$symbol"

  private def state(time: Int): List[Z3FunctionDecl] =
    fields.map(f => Z3FunctionDecl(name(f.funcName, time), Nil, f.sort))

  private def locals(action: Z3Script, time: Int): List[Z3FunctionDecl] =
    (action.artifact.inputs ++ action.artifact.outputs).map: param =>
      Z3FunctionDecl(name(param.funcName, time), Nil, param.sort)

  private def at(script: Z3Script, time: Int): Z3Expr =
    def rename(e: Z3Expr): Z3Expr = e match
      case App(symbol, Nil, sp) =>
        val scoped = post.get(symbol).fold(name(symbol, time))(name(_, time + 1))
        App(scoped, Nil, sp)
      case _ => e.mapChildren(rename)
    And(script.assertions.map(rename))

  private def marker(n: String, value: Int): Z3Expr =
    Cmp(CmpOp.Eq, App(n, Nil), IntLit(BigInt(value)))

  private def chosen(time: Int, index: Int): Z3Expr =
    marker(name("operation", time), index)

  private def edge(action: Z3Script, time: Int): Z3Expr =
    And(List(at(action, time), at(base, time + 1)))

  // A different input, output or successor may enable a transition even if the sampled one does not.
  private def enabled(action: Z3Script, time: Int): Z3Expr =
    val symbols   = state(time + 1) ++ locals(action, time)
    val bindings  = symbols.map(d => Z3Binding("exists_" + d.name, d.resultSort))
    val variables = symbols.map(_.name).zip(bindings).toMap
    def close(e: Z3Expr): Z3Expr = e match
      case App(n, Nil, sp) if variables.contains(n) =>
        val b = variables(n)
        Z3Expr.Var(b.name, b.sort, sp)
      case _ => e.mapChildren(close)
    val body = edge(action, time)
    if bindings.isEmpty then body else Z3Expr.Quantifier(QKind.Exists, bindings, close(body))

  private def blocked(time: Int): Z3Expr =
    Not(Or(actions.map(a => enabled(a._2, time))))

  private def lasso(end: Int): Z3Expr =
    val loops = (0 until end).toList.map: first =>
      val same = fields.map: f =>
        Cmp(CmpOp.Eq, App(name(f.funcName, first), Nil), App(name(f.funcName, end), Nil))
      val scheduled = actions.zipWithIndex.collect:
        case ((n, action), index) if fair.contains(n) =>
          Or((first until end).toList.map(t => Or(List(chosen(t, index), Not(enabled(action, t))))))
      And(marker("loop", first) :: same ::: scheduled)
    val terminal = And(List(marker("loop", end), blocked(end)))
    val avoids   = (0 to end).toList.map(t => Not(at(goal, t)))
    And(Or(terminal :: loops) :: avoids)

  val initial: Z3Script = base.copy(funcs = state(0), assertions = List(at(base, 0), at(start, 0)))

  def query(depth: Int): Z3Script =
    val times = (0 until depth).toList
    val transitions = times.map: time =>
      Or(actions.zipWithIndex.map { case ((_, action), index) =>
        And(List(chosen(time, index), edge(action, time)))
      })
    val target = kind match
      case SearchKind.Reach      => at(goal, depth)
      case SearchKind.Deadlock   => blocked(depth)
      case SearchKind.Always     => Not(at(goal, depth))
      case SearchKind.Eventually => lasso(depth)
    val symbols = times.flatMap: t =>
      Z3FunctionDecl(name("operation", t), Nil, Z3Sort.Int) ::
        state(t + 1) ::: actions.flatMap(a => locals(a._2, t))
    val loop = Option.when(kind == SearchKind.Eventually)(Z3FunctionDecl("loop", Nil, Z3Sort.Int))
    initial.copy(
      funcs = initial.funcs ++ symbols ++ loop,
      assertions = initial.assertions ++ transitions :+ target
    )

  def decode(result: SmokeCheckResult, depth: Int): Either[VerifyError, TracePath] =
    def missing(symbol: String): VerifyError =
      VerifyError.Backend(s"missing or invalid trace value for $symbol", None)

    def read(symbol: String): Either[VerifyError, String] =
      val value =
        for
          model <- result.model
          decl  <- result.funcMap.get(symbol)
        yield Z3CounterExample.normalizeZ3Text(
          Z3CounterExample.evalExpr(model, Z3CounterExample.applyDecl(decl, Nil)).toString
        )
      value.toRight(missing(symbol))

    def index(symbol: String, size: Int): Either[VerifyError, Int] =
      read(symbol).flatMap(_.toIntOption.filter(i => i >= 0 && i < size).toRight(missing(symbol)))

    def step(t: Int): Either[VerifyError, TraceStep] =
      def values(bindings: List[ArtifactBinding]): Either[VerifyError, Map[String, String]] =
        bindings.traverse(b => read(name(b.funcName, t)).map(b.name -> _)).map(_.toMap)
      for
        i           <- index(name("operation", t), actions.size)
        (op, script) = actions(i)
        inputs      <- values(script.artifact.inputs)
        outputs     <- values(script.artifact.outputs)
      yield TraceStep(op, inputs, outputs)

    def stateAt(t: Int): Either[VerifyError, Map[String, String]] =
      fields.traverse(f => read(name(f.funcName, t)).map(f.name -> _)).map(_.toMap)

    for
      states <- (0 to depth).toList.traverse(stateAt)
      steps  <- (0 until depth).toList.traverse(step)
      loop   <- Option.when(kind == SearchKind.Eventually)("loop").traverse(index(_, depth + 1))
    yield TracePath(states, steps, loop)
