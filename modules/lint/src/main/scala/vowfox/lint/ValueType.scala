package vowfox.lint

private[lint] enum ValueType derives CanEqual:
  case Unknown
  case Named(name: String)
  case SetOf(element: ValueType)
  case SeqOf(element: ValueType)
  case MapOf(key: ValueType, result: ValueType)
  case Optional(element: ValueType)
  case Present(element: ValueType)

  def show: String = this match
    case Unknown     => "?"
    case Named(n)    => n
    case SetOf(t)    => s"Set[${t.show}]"
    case SeqOf(t)    => s"Seq[${t.show}]"
    case MapOf(k, v) => s"Map[${k.show}, ${v.show}]"
    case Optional(t) => s"Option[${t.show}]"
    case Present(t)  => t.show

  def value: ValueType = this match
    case Present(t) => t
    case t          => t

  def numeric: Boolean = value match
    case Named("Int" | "Float" | "Money" | "Decimal") => true
    case _                                            => false

  def ordered: Boolean = value match
    case Named("Date" | "DateTime" | "Duration" | "String") => true
    case _                                                  => numeric

  // Absence and empty literals get their element types from the surrounding expression.
  def join(other: ValueType): Option[ValueType] =
    combine(other, directional = false)

  def accepts(actual: ValueType): Boolean =
    combine(actual, directional = true).isDefined

  private def combine(other: ValueType, directional: Boolean): Option[ValueType] =
    (this, other) match
      case (Unknown, t)              => Some(t)
      case (t, Unknown)              => Some(t)
      case (a, b) if a == b          => Some(a)
      case (Present(a), Optional(b)) => a.combine(b, directional).map(Optional.apply)
      case (Optional(a), Present(b)) => a.combine(b, directional).map(Optional.apply)
      case (Present(a), b)           => a.combine(b, directional)
      case (a, Present(b))           => a.combine(b, directional)
      case (a, b) if a.numeric && b.numeric =>
        if b == ValueType.Integer then Some(a)
        else if directional then None
        else if a == ValueType.Integer then Some(b)
        else Some(ValueType.Real)
      case (SetOf(a), SetOf(b))       => a.combine(b, directional).map(SetOf.apply)
      case (SeqOf(a), SeqOf(b))       => a.combine(b, directional).map(SeqOf.apply)
      case (Optional(a), Optional(b)) => a.combine(b, directional).map(Optional.apply)
      case (MapOf(k, v), MapOf(key, v2)) =>
        for
          commonKey   <- k.combine(key, directional)
          commonValue <- v.combine(v2, directional)
        yield MapOf(commonKey, commonValue)
      case _ => None

private[lint] object ValueType:
  val Truth     = Named("Bool")
  val Text      = Named("String")
  val Integer   = Named("Int")
  val Real      = Named("Float")
  val Timestamp = Named("DateTime")
  val Interval  = Named("Duration")
