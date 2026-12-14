package vowfox.testgen

import vowfox.convention.EndpointSpec
import vowfox.ir.HttpMethods
import vowfox.ir.PrettyPrint
import vowfox.ir.generated.VowfoxGenerated
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation

private[testgen] object TestFormat:

  def invName(inv: invariant_decl, idx: Int): String =
    VowfoxGenerated.invName(inv).getOrElse(s"anon_$idx")

  def prettyOneLine(e: expr): String =
    PrettyPrint.expr(e).replace("\n", " ").replace("\r", " ").trim

  def pythonPredicates(blocks: List[String]): String =
    val clock = if blocks.exists(_.contains("_operation_epoch()")) then ", _operation_epoch" else ""
    val files = if blocks.exists(_.contains("base64.b64decode(")) then "import base64\n" else ""
    s"${files}from tests.predicates import is_valid_email, is_valid_uri$clock"

  def escapeDocstring(s: String): String =
    s.replace("\\", "\\\\").replace("\"\"\"", "\\\"\\\"\\\"")

  // Names must match the exports of testgen-templates/typescript/express/tests/_runtime.ts.
  val TsRuntimeHelpers: List[String] =
    List(
      "quantDomain",
      "stateSnapshot",
      "_diff",
      "_eq",
      "_setEq",
      "_in",
      "_inter",
      "_len",
      "_operationEpoch",
      "_powerset",
      "_sha256Hex",
      "_subset",
      "_union",
      "withQuery"
    )

  def inputArbs(
      pop: ProfiledOperation,
      ir: ServiceIRFull,
      backend: StrategyBackend
  ): Either[String, List[(String, String)]] =
    val ep     = pop.endpoint
    val params = ep.pathParams ++ ep.bodyParams ++ ep.queryParams
    if params.isEmpty then Right(Nil)
    else
      val overrides = TestStrategyOverrides.from(ir)
      val atoms = svcOperations(ir)
        .find(o => operName(o) == pop.operationName)
        .map(o => flattenEnsures(operRequires(o)))
        .getOrElse(Nil)
      val pairs = params.map: p =>
        val sctx = StrategyCtx.OperationInput(pop.operationName, p.name)
        (
          p.name,
          inputStrategy(pop, p.name, overrides)(
            Strategies.expressionForInput(p.typeExpr, ir, sctx, overrides, p.name, atoms, backend)
          )
        )
      pairs.collectFirst { case (n, StrategyExpr.Skip(r)) => s"input '$n': $r" } match
        case Some(reason) => Left(reason)
        case None         => Right(pairs.collect { case (n, StrategyExpr.Code(t)) => (n, t) })

  def inputStrategy(
      pop: ProfiledOperation,
      name: String,
      overrides: TestStrategyOverrides
  )(default: => StrategyExpr): StrategyExpr =
    pop.uploads.find(_.field == name) match
      case None          => default
      case Some(binding) =>
        // Redact each generated blob before wrapping it in an optional or repeated part.
        val ctx = StrategyCtx.OperationInput(pop.operationName, name)
        val data = overrides.resolve(ctx) match
          case Some("redacted") => """st.just(base64.b64encode(b"REDACTED").decode("ascii"))"""
          case _ =>
            val raw =
              """st.binary(max_size=256).map(lambda b: base64.b64encode(b).decode("ascii"))"""
            if vowfox.codegen.SensitiveFields.isSensitive(name) && !overrides.resolve(ctx).contains(
                "live"
              )
            then
              PythonHypothesisStrategy.redactWrap(raw)
            else raw
        StrategyExpr.Code(binding.cardinality match
          case "many"     => s"st.lists($data, min_size=1, max_size=4)"
          case "optional" => s"st.one_of(st.none(), $data)"
          case _          => data
        )

  private def multipartBody(pop: ProfiledOperation): String =
    val parts = pop.endpoint.bodyParams.map: p =>
      val key = ExprToPython.pyString(p.name)
      pop.uploads.find(_.field == p.name) match
        case None =>
          s"*[($key, (None, str(_value))) for _value in [${p.name}] if _value is not None]"
        case Some(binding) =>
          val values =
            if binding.cardinality == "many" then binding.field else s"[${binding.field}]"
          val media = ExprToPython.pyString(binding.media)
          s"""*[(${key}, ("part", base64.b64decode(_blob), $media)) for _blob in $values if _blob is not None]"""
    s", files=[${parts.mkString(", ")}]"

  def requestCallExpr(pop: ProfiledOperation): String =
    val ep              = pop.endpoint
    val method          = HttpMethods.lower(ep.method)
    val bodyParamNames  = ep.bodyParams.map(_.name)
    val queryParamNames = ep.queryParams.map(_.name)
    val pathExpr        = pythonPathLiteral(ep)
    val bodyExpr =
      if bodyParamNames.isEmpty then ""
      else if pop.uploads.nonEmpty then multipartBody(pop)
      else
        val pairs =
          bodyParamNames.map(n => s"${ExprToPython.pyString(n)}: $n").mkString(", ")
        s", json={$pairs}"
    val queryExpr =
      if queryParamNames.isEmpty then ""
      else
        // An absent optional query param must be OMITTED: httpx serializes a
        // None value as an empty string, which a validated route rejects.
        val pairs =
          queryParamNames.map(n => s"${ExprToPython.pyString(n)}: $n").mkString(", ")
        s", params={_k: _v for _k, _v in {$pairs}.items() if _v is not None}"
    // Redirect routes answer with an external Location; a conformance client
    // must assert it, never fetch it. The conftest helper also discards
    // examples whose stored URL httpx cannot represent at all.
    if ep.successStatus >= 300 && ep.successStatus < 400 then
      s"request_without_redirects(client.$method, $pathExpr$bodyExpr$queryExpr)"
    else s"client.$method($pathExpr$bodyExpr$queryExpr)"

  def pythonPathLiteral(ep: EndpointSpec): String =
    if ep.pathParams.isEmpty then ExprToPython.pyString(ep.path)
    else "f" + ExprToPython.pyString(ep.path)
