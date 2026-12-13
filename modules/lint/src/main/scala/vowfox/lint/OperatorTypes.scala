package vowfox.lint

import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.lint.ValueType.Integer
import vowfox.lint.ValueType.Interval
import vowfox.lint.ValueType.MapOf
import vowfox.lint.ValueType.Real
import vowfox.lint.ValueType.SeqOf
import vowfox.lint.ValueType.SetOf
import vowfox.lint.ValueType.Text
import vowfox.lint.ValueType.Timestamp
import vowfox.lint.ValueType.Truth
import vowfox.lint.ValueType.Unknown

private[lint] object OperatorTypes:
  def element(t: ValueType): Option[ValueType] = t.value match
    case SetOf(item) => Some(item)
    case SeqOf(item) => Some(item)
    case MapOf(k, _) => Some(k)
    case Unknown     => Some(Unknown)
    case _           => None

  def unary(op: un_op, operand: ValueType): Option[ValueType] = op match
    case UNot()         => Option.when(operand == Truth)(Truth)
    case UNegate()      => Option.when(operand.numeric || operand == Interval)(operand)
    case UCardinality() => Option.when(operand == Text || element(operand).isDefined)(Integer)
    case UPower() => operand match
        case SetOf(_) => Some(SetOf(operand))
        case _        => None

  def binary(op: bin_op, left: ValueType, right: ValueType): Option[ValueType] =
    val l = left.value
    val r = right.value
    op match
      case BAnd() | BOr() | BImplies() | BIff() => Option.when(l == Truth && r == Truth)(Truth)
      case BEq() | BNeq() =>
        Option.when(left.join(right).isDefined || (l.numeric && r.numeric))(Truth)
      case BLt() | BGt() | BLe() | BGe() =>
        Option.when((l.ordered && l == r) || (l.numeric && r.numeric))(Truth)
      case BIn() | BNotIn()                  => element(r).flatMap(_.join(left)).map(_ => Truth)
      case BSubset()                         => l.join(r).collect { case SetOf(_) => Truth }
      case BUnion() | BIntersect() | BDiff() => l.join(r).collect { case t @ SetOf(_) => t }
      case _ if l.numeric && r.numeric =>
        Some(if l == Real || r == Real then Real else if l == Integer then r else l)
      case BAdd() => (l, r) match
          case (Timestamp, Interval) | (Interval, Timestamp)    => Some(Timestamp)
          case (Text, Text) | (Interval, Interval)              => Some(l)
          case (SetOf(_), _) | (SeqOf(_), _) | (MapOf(_, _), _) => l.join(r)
          case _                                                => None
      case BSub() => (l, r) match
          case (Timestamp, Timestamp) | (Interval, Interval) => Some(Interval)
          case (Timestamp, Interval)                         => Some(Timestamp)
          case (MapOf(k, _), SetOf(keys))                    => k.join(keys).map(_ => l)
          case (SetOf(_), _)                                 => l.join(r)
          case _                                             => None
      case BMul() | BDiv() => None
