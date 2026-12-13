package vowfox.convention

import vowfox.ir.Naming
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.ir.idx

private[convention] object ChildCreation:
  final case class Binding(parent: String, key: String, field: String):
    def path: String =
      s"/${Naming.toPathSegment(parent)}/{$key}/${Naming.toKebabCase(field)}"

  final private case class Equation(left: expr, right: expr, locals: Map[String, expr]):
    def resolve(value: expr): expr =
      value match
        case IdentifierF(name, _) => locals.getOrElse(name, value)
        case _                    => value

  private def equations(e: expr, locals: Map[String, expr]): List[Equation] =
    e match
      case LetF(n, v, b, _)           => equations(b, locals.updated(n, v))
      case BinaryOpF(BAnd(), l, r, _) => equations(l, locals) ++ equations(r, locals)
      case BinaryOpF(BEq(), l, r, _)  => List(Equation(l, r, locals))
      case _                          => Nil

  private def priorRow(e: expr, relation: String, key: String): Boolean =
    stripPre(e) match
      case IndexF(base, IdentifierF(n, _), _) if n == key =>
        stripPre(base) match
          case IdentifierF(name, _) => name == relation
          case _                    => false
      case _ => false

  private def updatedRows(
      eq: Equation,
      rows: List[Equation],
      op: operation_decl
  ): List[(String, String, Equation)] =
    (eq.left, eq.right) match
      case (
            PrimeF(IdentifierF(rel, _), _),
            BinaryOpF(
              BAdd(),
              PreF(IdentifierF(before, _), _),
              MapLiteralF(List(MapEntryFull(IdentifierF(key, _), value, _)), _),
              _
            )
          )
          if before == rel && !eq.locals.contains(key) && !eq.locals.contains(rel) &&
            operInputs(op).exists(p => prmName(p) == key) &&
            operRequires(op).flatMap(conjunctsUnder(Nil, _)).exists((bs, c) =>
              !bs.contains(key) && !bs.contains(rel) && isKeyExistsConj(c, key, rel)
            ) =>
        val changes = eq.resolve(value) match
          case IdentifierF(out, _) if operOutputs(op).exists(p => prmName(p) == out) =>
            rows.filter: row =>
              row.left match
                case IdentifierF(n, _) => n == out && !row.locals.contains(n)
                case _                 => false
          case update: WithF => List(eq.copy(right = update))
          case _             => Nil
        changes.filterNot(r => r.locals.contains(key) || r.locals.contains(rel)).map((rel, key, _))
      case _ => Nil

  private def insertion(
      row: Equation,
      rel: String,
      key: String,
      field: field_assign
  ): Option[String] =
    fasValue(field) match
      case BinaryOpF(BAdd(), FieldAccessF(base, name, _), SetLiteralF(List(child), _), _)
          if name == fasName(field) && priorRow(base, rel, key) =>
        row.resolve(child) match
          case ConstructorF(entity, assignments, _)
              if assignments.exists(a =>
                fasValue(a) match
                  case IdentifierF(id, _) => id == key
                  case _                  => false
              ) => Some(entity)
          case _ => None
      case _ => None

  def candidates(op: operation_decl, ir: ServiceIRFull): List[Binding] =
    val rows = operEnsures(op).flatMap(equations(_, Map.empty))
    val links =
      for
        eq              <- rows
        (rel, key, row) <- updatedRows(eq, rows, op)
        update <- row.right match
                    case WithF(base, updates, _) if priorRow(base, rel, key) => updates
                    case _                                                   => Nil
        child <- insertion(row, rel, key, update).toList
        if ir.idx.entityNames(child)
        sf     <- irStateFields(ir).find(s => stfName(s) == rel).toList
        parent <- entityNameFromType(stfType(sf)).flatMap(ir.idx.entityByName.get).toList
        field  <- entFields(parent).find(f => fldName(f) == fasName(update)).toList
        if collectionElementType(svcTypeAliases(ir), fldType(field)).flatMap(ir.idx.entityNameOf).contains(
          child
        )
      yield Binding(entName(parent), key, fasName(update))
    links.distinct

  def unique(op: operation_decl, ir: ServiceIRFull): Option[Binding] =
    candidates(op, ir) match
      case List(binding) => Some(binding)
      case _             => None
