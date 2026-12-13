package vowfox.testgen

import io.circe.Json
import vowfox.codegen.EmittedFile
import vowfox.ir.SourceFiles
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledService

object ClauseManifest:
  val path = "tests/_clauses.json"

  def file(profiled: ProfiledService, output: BehavioralOutput, files: SourceFiles): EmittedFile =
    val ir    = profiled.ir
    val index = Inventory(ir, output, files)
    val report = Json.obj(
      "version" -> Json.fromInt(1),
      "service" -> Json.fromString(svcName(ir)),
      "target"  -> Json.fromString(profiled.profile.name),
      "scope"   -> Json.fromString("sampled behavioral assertions"),
      "tests"   -> Json.fromValues(output.tests.map(t => Json.fromString(t.name))),
      "clauses" -> Json.fromValues(index.entries)
    )
    EmittedFile(path, report.spaces2 + "\n")

  private class Inventory(ir: ServiceIRFull, output: BehavioralOutput, files: SourceFiles):
    private val byClause = output.tests.flatMap(t => t.clause.map(_ -> t.name)).groupMap(_._1)(_._2)

    private def location(span: Option[span_t]): Json =
      span.fold(Json.Null):
        case s @ SpanT(line, column, endLine, endColumn) =>
          Json.obj(
            "file"      -> Json.fromString(files.fileFor(s).getOrElse(svcName(ir))),
            "line"      -> Json.fromBigInt(line),
            "column"    -> Json.fromBigInt(column),
            "endLine"   -> Json.fromBigInt(endLine),
            "endColumn" -> Json.fromBigInt(endColumn)
          )

    private def reason(op: String, kind: String): String =
      val base  = kind.takeWhile(_ != '[')
      val skips = output.skips.filter(_.operation == op)
      List(kind, base, base + "_inputs", "operation").flatMap(k =>
        skips.find(_.kind == k).map(_.reason)
      ).headOption.getOrElse("no independent behavioral assertion was generated")

    private def entry(
        op: String,
        kind: String,
        span: Option[span_t],
        outside: Option[String] = None
    ): Json =
      val id = s"$op.$kind"
      val tests = if kind == "call" then
        byClause.iterator.filter(_._1.startsWith(op + ".")).flatMap(_._2).toList.sorted
      else byClause.getOrElse(id, Nil)
      val state = if outside.nonEmpty then "outside_model"
      else if tests.nonEmpty then "generated"
      else "unsupported"
      val why = outside.orElse(Option.when(tests.isEmpty)(reason(op, kind)))
      Json.obj(
        "id"         -> Json.fromString(id),
        "source"     -> location(span),
        "generation" -> Json.fromString(state),
        "reason"     -> why.fold(Json.Null)(Json.fromString),
        "tests"      -> Json.fromValues(tests.map(Json.fromString))
      )

    private def obligations(op: operation_decl): List[Json] =
      val name = operName(op)
      val requires = flattenAndAll(operRequires(op)).distinctBy(stripSpans).zipWithIndex.map:
        (e, i) =>
          entry(
            name,
            s"requires[$i]",
            spanOf(e).orElse(operSpan(op)),
            Option.when(isTrueLit(e))("a true precondition has no rejecting example")
          )
      val ensures = operEnsures(op).zipWithIndex.map: (e, i) =>
        entry(name, s"ensures[$i]", spanOf(e).orElse(operSpan(op)))
      val invs = svcInvariants(ir).zipWithIndex.map: (inv, i) =>
        entry(name, s"invariant[${TestFormat.invName(inv, i)}]", invSpan(inv))
      val temporal = svcTemporals(ir).collect:
        case t if tmpBody(t) match
              case TbAlways(_) => true
              case _           => false
            => entry(name, s"temporal[${tmpName(t)}]", tmpSpan(t))
      val transitions = TransitionContracts.grouped(ir).flatMap: td =>
        trnRules(td).filter(r => trlVia(r) == name).distinctBy(r => (trlFrom(r), trlTo(r))).map:
          r =>
            entry(name, s"transition[${trlFrom(r)}_to_${trlTo(r)}]", trlSpan(r).orElse(trnSpan(td)))
      entry(name, "call", operSpan(op)) :: (requires ++ ensures ++ invs ++ temporal ++ transitions)

    def entries: List[Json] =
      val facts = svcFacts(ir).zipWithIndex.map: (f, i) =>
        entry("service", s"fact[$i]", fctSpan(f), Some("facts constrain the formal model"))
      val entities = svcEntities(ir).flatMap: ent =>
        entInvariants(ent).zipWithIndex.map: (e, i) =>
          entry(
            entName(ent),
            s"entityInvariant[$i]",
            spanOf(e).orElse(entSpan(ent)),
            Some("row constraints are not independent operation assertions")
          )
      val refinements = svcTypeAliases(ir).flatMap: a =>
        talConstraint(a).map(e =>
          entry(
            talName(a),
            "refinement",
            spanOf(e).orElse(talSpan(a)),
            Some("refinements constrain input generation and validation")
          )
        )
      val temporal = svcTemporals(ir).flatMap: t =>
        val why = tmpBody(t) match
          case TbAlways(_) if svcOperations(ir).nonEmpty => None
          case TbEventually(_)                           => Some("finite sequences observe eventuality without deciding it")
          case TbFairness(_)                             => Some("fairness requires a trace model")
          case _                                         => Some("no operation can exercise this temporal declaration")
        why.map(msg => entry("service", s"temporal[${tmpName(t)}]", tmpSpan(t), Some(msg)))
      val noCalls = if svcOperations(ir).nonEmpty then Nil
      else
        svcInvariants(ir).zipWithIndex.map((inv, i) =>
          entry("service", s"invariant[${TestFormat.invName(inv, i)}]", invSpan(inv))
        )
      svcOperations(ir).flatMap(
        obligations
      ) ++ facts ++ entities ++ refinements ++ temporal ++ noCalls
