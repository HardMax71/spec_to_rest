package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked

final case class Policy private[vow] (
    name: String,
    parameters: Vector[Field],
    output: String,
    body: Policy.Tree
) derives CanEqual:
  private[vow] def apply(slots: Vector[Int], values: Vector[Scalar]): Scalar =
    evaluate(slots, values, _ => ())

  private[vow] def inspected(slots: Vector[Int], values: Vector[Scalar]): Set[Int] =
    val observed = Set.newBuilder[Int]
    val _        = evaluate(slots, values, i => { val _ = observed += i })
    observed.result()

  private def evaluate(slots: Vector[Int], values: Vector[Scalar], visit: Int => Unit): Scalar =
    @scala.annotation.tailrec
    def select(node: Policy.Tree): Scalar =
      node match
        case Policy.Tree.Answer(member) => Scalar.Member(member)
        case branch: Policy.Tree.Match =>
          visit(slots(branch.index))
          values(slots(branch.index)) match
            case Scalar.Member(member) =>
              branch.byMember.get(member) match
                case Some(child) => select(child)
                case None        => Scalar.Invalid(s"Unknown choice $member in policy $name.")
            case _ => Scalar.Invalid(s"Policy $name needs a choice.")
    select(body)

object Policy:
  enum Tree derives CanEqual:
    case Answer(member: String)
    case Match(index: Int, arms: List[(List[String], Tree)])

    private[vow] lazy val byMember: Map[String, Tree] = this match
      case Answer(_)      => Map.empty
      case Match(_, arms) => arms.flatMap((labels, child) => labels.map(_ -> child)).toMap

  private[vow] def choices(schema: Schema, kind: String, at: Name): Checked[Vector[String]] =
    schema.domains.get(kind) match
      case Some(Domain.Choice(members)) => members.validNec
      case _ => at.error(
          "V140",
          s"Expected a choice type, found '$kind'.",
          "Declare the alternatives with type Name = First | Second."
        ).invalidNec

  private[vow] def cover(
      at: Name,
      kind: String,
      members: Vector[String],
      labels: List[Name]
  ): Checked[Unit] =
    val unknown = labels.filterNot(n => members.contains(n.text))
    val missing = members.filterNot(labels.map(_.text).toSet)
    val known = unknown.traverse_(n =>
      n.error("V116", s"'${n.text}' is not a member of $kind.").invalidNec[Unit]
    )
    val complete = Validated.condNec(
      missing.isEmpty,
      (),
      at.error(
        "V141",
        s"Missing answers for $kind.",
        "Add a branch for " + missing.mkString(", ") + "."
      )
    )
    (Resolve.unique(labels), known, complete).mapN((_, _, _) => ())

  private[vow] def resolve(
      declarations: List[Source.Policy],
      schema: Schema,
      types: Map[String, String]
  ): Checked[Map[String, Policy]] =
    def choice(name: Name): Checked[(String, Vector[String])] =
      val kind = types.getOrElse(name.text, name.text)
      choices(schema, kind, name).map(kind -> _)

    val definitions = declarations.traverse: source =>
      val parameters = source.params.traverse: (field, tpe) =>
        choice(tpe).map((kind, _) => Field(field.text, kind))
      (Resolve.unique(source.params.map(_._1)), parameters, choice(source.output)).tupled.andThen:
        (_, fields, result) =>
          val params = fields.toVector
          def resolveTree(tree: Source.ChoiceTree, used: Set[Int]): Checked[Tree] =
            val n     = tree.subject
            val index = params.indexWhere(_.name == n.text)
            if index < 0 then n.error("V142", s"Unknown policy parameter '${n.text}'.").invalidNec
            else if used(index) then
              n.error("V142", s"This branch already matched '${n.text}'.").invalidNec
            else
              val kind = params(index).kind
              val coverage =
                choices(schema, kind, n).andThen(cover(n, kind, _, tree.arms.flatMap(_._1)))
              val children = tree.arms.traverse: (labels, target) =>
                val child = target match
                  case Left(value) =>
                    Validated.condNec(
                      result._2.contains(value.text),
                      Tree.Answer(value.text),
                      value.error("V116", s"'${value.text}' is not a member of ${result._1}.")
                    )
                  case Right(next) => resolveTree(next, used + index)
                child.map(labels.map(_.text) -> _)
              (coverage, children).mapN((_, arms) => Tree.Match(index, arms))
          resolveTree(source.body, Set.empty).andThen: body =>
            val name = source.name.text
            def used(t: Tree): Set[Int] =
              t match
                case Tree.Answer(_)          => Set.empty
                case Tree.Match(index, arms) => arms.iterator.flatMap(a => used(a._2)).toSet + index
            val matched = used(body)
            source.params.zipWithIndex.traverse_ { case ((n, _), i) =>
              Validated.condNec(
                matched(i),
                (),
                n.error("V142", s"Policy $name never uses '${n.text}'.")
              )
            }.as(name -> Policy(name, params, result._1, body))
    (Resolve.unique(declarations.map(_.name)), definitions).mapN((_, entries) => entries.toMap)
