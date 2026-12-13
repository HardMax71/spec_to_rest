package vowfox.parser

import vowfox.ir.Builtins
import vowfox.ir.SourceFiles
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.SpecLoader.Problem

import scala.collection.mutable

private object Exports:
  private val primitiveTypes = Set(
    "String",
    "Int",
    "Bool",
    "Float",
    "DateTime",
    "Duration",
    "UUID",
    "Boolean",
    "Date",
    "Decimal",
    "Bytes",
    "Money"
  )

  def merge(
      root: ServiceIRFull,
      libraries: List[ServiceIRFull],
      files: SourceFiles,
      entry: String
  ): Either[List[Problem], ServiceIRFull] =
    val errors = conflicts(libraries.flatMap(declarations) ++ declarations(root), files, entry)
    if errors.nonEmpty then Left(errors)
    else if libraries.isEmpty then Right(root)
    else
      Right(root.copy(
        c = libraries.flatMap(svcEntities) ++ svcEntities(root),
        d = libraries.flatMap(svcEnums) ++ svcEnums(root),
        e = libraries.flatMap(svcTypeAliases) ++ svcTypeAliases(root),
        l = libraries.flatMap(svcFunctions) ++ svcFunctions(root),
        m = libraries.flatMap(svcPredicates) ++ svcPredicates(root)
      ))
  private def declarations(ir: service_ir): List[(String, Option[span_t])] =
    svcEntities(ir).map(e => entName(e) -> entSpan(e)) ++
      svcEnums(ir).map(e => enmName(e) -> enmSpan(e)) ++
      svcTypeAliases(ir).map(t => talName(t) -> talSpan(t)) ++
      svcFunctions(ir).map(f => fncName(f) -> fncSpan(f)) ++
      svcPredicates(ir).map(p => prdName(p) -> prdSpan(p))

  private def conflicts(
      names: List[(String, Option[span_t])],
      files: SourceFiles,
      entry: String
  ): List[Problem] =
    val seen = mutable.Map.empty[String, String]
    names.flatMap: (name, span) =>
      val here = span.collect { case s @ SpanT(line, col, _, _) =>
        s"${files.fileFor(s).getOrElse(entry)}:$line:$col"
      }.getOrElse(entry)
      seen.get(name) match
        case Some(first) =>
          List(Problem(
            "import",
            s"Conflicting declaration '$name', first declared at $first",
            span
          ))
        case None =>
          seen.update(name, here)
          Nil

  def names(ir: service_ir): List[String] =
    declarations(ir).map(_._1) ++ svcEnums(ir).flatMap(enmVariants)

  def typeNames(ir: service_ir): List[String] =
    svcEntities(ir).map(entName) ++ svcEnums(ir).map(enmName) ++ svcTypeAliases(ir).map(talName)

  def checkClosed(ir: service_ir, visible: Set[String], types: Set[String]): List[Problem] =
    def checkType(name: String, span: Option[span_t]): List[Problem] =
      if types.contains(name) || primitiveTypes.contains(name) then Nil
      else
        List(Problem(
          "import",
          s"Shared declaration cannot capture type '$name' from service scope",
          span
        ))

    def referenced(tpe: type_expr, span: Option[span_t]): List[Problem] =
      collectTypeNames(tpe).distinct.flatMap(checkType(_, span))

    def parameters(params: List[param_decl]): List[Problem] =
      params.flatMap(p => referenced(prmType(p), prmSpan(p)))

    val scope = (visible ++ Builtins.names ++ Preamble.predicates.map(prdName)).toList
    def check(body: expr, locals: List[String]): List[Problem] =
      val references = walkUndefinedExpr(body, locals ++ scope).map: (name, span) =>
        Problem("import", s"Shared declaration cannot capture '$name' from service scope", span)
      val constructors = allSubexprs(body).flatMap {
        case ConstructorF(name, _, span) => checkType(name, span)
        case _                           => Nil
      }
      references ++ constructors

    val aliases =
      svcTypeAliases(ir).flatMap: t =>
        referenced(talType(t), talSpan(t)) ++ talConstraint(t).toList.flatMap(check(
          _,
          List("value")
        ))
    val entities = svcEntities(ir).flatMap: e =>
      val locals = "self" :: "value" :: entFields(e).map(fldName)
      entParent(e).toList.flatMap(checkType(_, entSpan(e))) ++
        entFields(e).flatMap(f => referenced(fldType(f), fldSpan(f))) ++
        (entInvariants(e) ++ entFields(e).flatMap(fldDefault)).flatMap(check(_, locals))
    val functions = svcFunctions(ir).flatMap: f =>
      parameters(fncParams(f)) ++ referenced(fncRetType(f), fncSpan(f)) ++
        check(fncBody(f), fncParams(f).map(prmName))
    val predicates = svcPredicates(ir).flatMap: p =>
      parameters(prdParams(p)) ++ check(prdBody(p), prdParams(p).map(prmName))
    aliases ++ entities ++ functions ++ predicates
