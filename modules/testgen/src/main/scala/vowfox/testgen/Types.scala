package vowfox.testgen

import vowfox.codegen.AdminModel
import vowfox.convention.ScalarState
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.Registry
import vowfox.profile.TargetKey

object FilePaths:
  val TestsInitFile      = "tests/__init__.py"
  val ConftestFile       = "tests/conftest.py"
  val StrategiesFile     = "tests/strategies.py"
  val StrategiesUserFile = "tests/strategies_user.py"
  val RedactionFile      = "tests/redaction.py"
  val PredicatesFile     = "tests/predicates.py"
  val SkipsFile          = "tests/_testgen_skips.json"
  val PytestIniFile      = "pytest.ini"
  val RunConformanceFile = "tests/run_conformance.py"

  def behavioralTestFile(serviceSnake: String): String =
    s"tests/test_behavioral_$serviceSnake.py"

  def statefulTestFile(serviceSnake: String): String =
    s"tests/test_stateful_$serviceSnake.py"

  def structuralTestFile(serviceSnake: String): String =
    s"tests/test_structural_$serviceSnake.py"

object SupportedTargets:
  def supports(target: String): Boolean =
    TargetKey.parse(target).toOption.exists: k =>
      Registry.resolve(k).isRight &&
        Registry.framework(k.framework).exists(_.supportsTestgen(k.database))

  def describe: String =
    Registry.frameworkIds
      .flatMap(Registry.framework)
      .flatMap: fw =>
        for
          l <- fw.supportedLanguages.toList
          d <- fw.supportedDialects.toList
          if fw.supportsTestgen(d)
        yield TargetKey(l, fw.id, d).slug
      .distinct
      .sorted
      .mkString(", ")

// Result type for any expression-translation backend. The payload is an opaque
// target-language string (Python, TS, Go, …); the type itself is language-
// agnostic, despite its old name `ExprPy.Py` which leaked the Python-was-first
// history. Renamed to Translated.Emit so a `TsExprBackend.translate(...)` call
// no longer reads as "TS backend returns Python".
enum Translated derives CanEqual:
  case Emit(text: String)
  case Skip(reason: String, span: Option[span_t])

enum CaptureMode derives CanEqual:
  case PostState
  case PreState

final case class TestCtx(
    inputs: Set[String],
    outputs: Set[String],
    // Names (inputs, or entity fields) whose spec type is a Set: equality on
    // them compares order-free, since JSON carries sets as arrays.
    setTyped: Set[String] = Set.empty,
    stateFields: Set[String],
    mapStateFields: Set[String],
    enumValues: Map[String, Set[String]],
    userFunctions: Map[String, function_decl],
    userPredicates: Map[String, predicate_decl],
    boundVars: Set[String],
    capture: CaptureMode,
    // The single output an endpoint returns as the bare response body (e.g. a `list`
    // route returns the array itself, not `{"<name>": [...]}`). Such an output must
    // translate to `response_data`, not `response_data["<name>"]`.
    bareBodyOutput: Option[String] = None,
    // State fields the test-admin `/state` endpoint cannot project (no backing entity
    // table) — it emits them as `null`, so any assertion referencing them would compare
    // against `None` and crash. Such expressions are honest-skipped, not emitted.
    unbackedStateFields: Set[String] = Set.empty,
    helperPrefix: String = ""
):
  def withCapture(c: CaptureMode): TestCtx =
    copy(capture = c)
  def withBound(names: Iterable[String]): TestCtx =
    copy(boundVars = boundVars ++ names)

  def identCtx(reserved: List[String]): ident_ctx =
    IdentCtx(
      reserved,
      boundVars.toList,
      bareBodyOutput,
      outputs.toList,
      inputs.toList,
      stateFields.toList,
      unbackedStateFields.toList,
      enumValues.keys.toList,
      enumValues.values.flatten.toList
    )

  def fnArities: List[(String, BigInt)] =
    userFunctions.view.mapValues(f => BigInt(fncParams(f).size)).toList

  def predArities: List[(String, BigInt)] =
    userPredicates.view.mapValues(p => BigInt(prdParams(p).size)).toList

object StateKeys:
  // State fields whose relation keys are Int-typed in the spec: their
  // /admin/state JSON keys must coerce back from strings before the oracle
  // compares or indexes them.
  def intKeyed(ir: ServiceIRFull): List[String] =
    irStateFields(ir)
      .filter(f =>
        stfType(f) match
          case RelationTypeF(k, _, _, _) =>
            typeName(k).exists(n => n == "Int" || resolvesToInt(n, ir))
          case _ => false
      )
      .map(stfName)
      .sorted

  private def resolvesToInt(name: String, ir: ServiceIRFull): Boolean =
    def go(n: String, seen: Set[String]): Boolean =
      if seen.contains(n) then false
      else
        svcTypeAliases(ir).find(a => talName(a) == n) match
          case Some(a) =>
            talType(a) match
              case NamedTypeF("Int", _) => true
              case NamedTypeF(m, _)     => go(m, seen + n)
              case _                    => false
          case None => false
    go(name, Set.empty)

object TestCtx:
  private def isSetType(ir: ServiceIRFull, t: type_expr, fuel: Int = 8): Boolean =
    if fuel <= 0 then false
    else
      t match
        case SetTypeF(_, _)        => true
        case OptionTypeF(inner, _) => isSetType(ir, inner, fuel - 1)
        case NamedTypeF(n, _) =>
          svcTypeAliases(ir).find(a => talName(a) == n).exists(a =>
            isSetType(ir, talType(a), fuel - 1)
          )
        case _ => false

  private def setTypedNames(ir: ServiceIRFull, op: Option[operation_decl]): Set[String] =
    val inputNames = op.toList.flatMap(operInputs).collect {
      case pd if isSetType(ir, prmType(pd)) => prmName(pd)
    }
    val fieldNames = svcEntities(ir).flatMap(entFields).collect {
      case f if isSetType(ir, fldType(f)) => fldName(f)
    }
    (inputNames ::: fieldNames).toSet

  def fromOperation(
      op: operation_decl,
      ir: ServiceIRFull,
      capture: CaptureMode,
      bareBodyOutput: Option[String] = None,
      kernelRouted: Boolean = false
  ): TestCtx =
    val stateNames    = irStateFieldNames(ir).toSet
    val mapStateNames = irStateFields(ir).filter(f => isMapType(stfType(f))).map(stfName).toSet
    val enumVals      = svcEnums(ir).map(e => enmName(e) -> enmVariants(e).toSet).toMap
    TestCtx(
      inputs = operInputs(op).map(prmName).toSet,
      outputs = operOutputs(op).map(prmName).toSet,
      setTyped = setTypedNames(ir, Some(op)),
      stateFields = stateNames,
      mapStateFields = mapStateNames,
      enumValues = enumVals,
      userFunctions = svcFunctions(ir).map(f => fncName(f) -> f).toMap,
      userPredicates = svcPredicates(ir).map(p => prdName(p) -> p).toMap,
      boundVars = Set.empty,
      capture = capture,
      bareBodyOutput = bareBodyOutput,
      unbackedStateFields =
        AdminModel.unbackedStateFieldNames(ir) ++ kernelOnlyFields(op, ir, kernelRouted)
    )

  // Backed counters and seq projections are maintained by the kernel path
  // alone; a direct-emit handler leaves them at their seed, so their ensures
  // only check when this operation actually routes through the kernel. Ops
  // the direct scalar path implements (#407) keep checking their own fields.
  private def kernelOnlyFields(
      op: operation_decl,
      ir: ServiceIRFull,
      kernelRouted: Boolean
  ): Set[String] =
    if kernelRouted then Set.empty
    else
      val scalarNames    = ScalarState.fieldNames(ir).toSet
      val directScalarOp = vowfox.codegen.ScalarOps.directlyImplements(op, ir)
      val seqNames = irStateFields(ir)
        .filter(f =>
          stfType(f) match
            case SeqTypeF(_, _) => true
            case _              => false
        )
        .map(stfName)
        .toSet
      // An identity frame (`s' = s`) holds on a handler that never touches
      // the column, so a scalar whose every mention in this op is such a
      // frame keeps checking even without the kernel.
      def isIdentityFrame(clause: expr, name: String): Boolean = clause match
        case BinaryOpF(BEq(), PrimeF(IdentifierF(a, _), _), IdentifierF(b, _), _) =>
          a == name && b == name
        case BinaryOpF(BEq(), IdentifierF(b, _), PrimeF(IdentifierF(a, _), _), _) =>
          a == name && b == name
        case _ => false
      val clauses = flattenEnsures(operEnsures(op))
      val liveScalars = scalarNames.filter: name =>
        val mentions = clauses.filter(c => free_vars(c).contains(name))
        mentions.nonEmpty && !mentions.forall(isIdentityFrame(_, name))
      if directScalarOp then seqNames else liveScalars ++ seqNames

  def forInvariants(ir: ServiceIRFull): TestCtx =
    val stateFieldsAll = irStateFields(ir)
    TestCtx(
      inputs = Set.empty,
      outputs = Set.empty,
      setTyped = setTypedNames(ir, None),
      stateFields = stateFieldsAll.map(stfName).toSet,
      mapStateFields = stateFieldsAll.filter(f => isMapType(stfType(f))).map(stfName).toSet,
      enumValues = svcEnums(ir).map(e => enmName(e) -> enmVariants(e).toSet).toMap,
      userFunctions = svcFunctions(ir).map(f => fncName(f) -> f).toMap,
      userPredicates = svcPredicates(ir).map(p => prdName(p) -> p).toMap,
      boundVars = Set.empty,
      capture = CaptureMode.PostState,
      unbackedStateFields = AdminModel.unbackedStateFieldNames(ir)
    )

  def forPredicateBody(params: Set[String], ir: ServiceIRFull): TestCtx =
    TestCtx(
      inputs = params,
      outputs = Set.empty,
      stateFields = Set.empty,
      mapStateFields = Set.empty,
      enumValues = svcEnums(ir).map(e => enmName(e) -> enmVariants(e).toSet).toMap,
      userFunctions = svcFunctions(ir).map(f => fncName(f) -> f).toMap,
      userPredicates = svcPredicates(ir).map(p => prdName(p) -> p).toMap,
      boundVars = Set.empty,
      capture = CaptureMode.PostState
    )

private[testgen] object UserDefs:
  def renderAll(ir: ServiceIRFull)(renderOne: (String, List[String], expr) => String): String =
    val parts =
      svcFunctions(ir).map(f => renderOne(fncName(f), fncParams(f).map(prmName), fncBody(f))) ++
        svcPredicates(ir).map(p => renderOne(prdName(p), prdParams(p).map(prmName), prdBody(p)))
    parts.mkString("")

  def renderNative(ir: ServiceIRFull, backend: ExprBackendBase)(
      render: (String, List[String], Either[String, String]) => String
  ): String =
    renderAll(ir): (name, params, body) =>
      val reserved = backend.reservedNames
      val language = backend.languageName
      val result =
        if reserved.contains(name) then Left(s"testgen: '$name' is a $language-reserved name")
        else
          params.find(reserved.contains) match
            case Some(p) => Left(s"testgen: parameter '$p' of '$name' is a $language-reserved name")
            case None =>
              backend.translate(body, TestCtx.forPredicateBody(params.toSet, ir)) match
                case Translated.Emit(text) => Right(text)
                case Translated.Skip(reason, _) =>
                  Left(s"testgen: cannot translate body of '$name': $reason")
      render(name, params, result)
