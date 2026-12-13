package vowfox.verify.alloy

import vowfox.ir.generated.VowfoxGenerated.*

enum AlloyFieldMultiplicity derives CanEqual:
  case One, Lone, Some_, Set
  case Relation(source: String, targets: AlloyFieldMultiplicity)

object AlloyFieldMultiplicity:
  def token(m: AlloyFieldMultiplicity): String = m match
    case One                       => "one"
    case Lone                      => "lone"
    case Some_                     => "some"
    case Set                       => "set"
    case Relation(source, targets) => s"$source -> ${token(targets)}"

private[alloy] object AlloyAdapter:
  def fromLiftedMult(m: alloy_field_multiplicity): AlloyFieldMultiplicity = m match
    case _: AfmOne  => AlloyFieldMultiplicity.One
    case _: AfmLone => AlloyFieldMultiplicity.Lone
    case _: AfmSome => AlloyFieldMultiplicity.Some_
    case _: AfmSet  => AlloyFieldMultiplicity.Set
    case AfmRelation(source, mult) =>
      val targets = mult match
        case MultOne()  => AlloyFieldMultiplicity.One
        case MultLone() => AlloyFieldMultiplicity.Lone
        case MultSome() => AlloyFieldMultiplicity.Some_
        case MultSet()  => AlloyFieldMultiplicity.Set
      AlloyFieldMultiplicity.Relation(source, targets)

  def fromLiftedField(f: alloy_field): AlloyField = f match
    case lifted: vowfox.ir.generated.VowfoxGenerated.AlloyFieldLifted =>
      AlloyField(lifted.a, fromLiftedMult(lifted.b), lifted.c)

  def fromLiftedSig(s: alloy_sig): AlloySig = s match
    case lifted: vowfox.ir.generated.VowfoxGenerated.AlloySigLifted =>
      AlloySig(
        name = lifted.a,
        abstract_ = lifted.b,
        isOne = lifted.c,
        extends_ = lifted.d,
        fields = lifted.e.map(fromLiftedField)
      )

final case class AlloySig(
    name: String,
    abstract_ : Boolean = false,
    isOne: Boolean = false,
    extends_ : Option[String] = None,
    fields: List[AlloyField] = Nil
)

final case class AlloyField(
    name: String,
    mult: AlloyFieldMultiplicity,
    elemType: String
)

final case class AlloyFact(
    name: Option[String],
    body: String,
    span: Option[span_t] = None
)

final case class AlloyCommand(
    name: String,
    kind: AlloyCommandKind,
    body: String,
    scope: Int
)

enum AlloyCommandKind derives CanEqual:
  case Run, Check

final case class AlloyModule(
    name: String,
    sigs: List[AlloySig],
    facts: List[AlloyFact],
    commands: List[AlloyCommand]
)
