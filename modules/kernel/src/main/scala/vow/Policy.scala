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

  // Upgrade review distinguishes paths that return the same answer but inspect
  // different parameters, including a newly added choice.
  private[vow] def pathTests(slots: Vector[Int]): List[Test] =
    def visit(tree: Policy.Tree): List[Test] = tree match
      case Policy.Tree.Answer(_) => Nil
      case Policy.Tree.Match(index, arms) =>
        val variable = Atom.Slot(slots(index))
        val choices = arms.init.flatMap(_.labels).map: name =>
          Test(variable, Comparison.Eq, Atom.Member(parameters(index).kind, name))
        choices ++ arms.flatMap(arm => visit(arm.result))
    visit(body)

  private[vow] def expression(arguments: Vector[Atom]): Atom =
    def branch(tree: Policy.Tree): Atom =
      tree match
        case Policy.Tree.Answer(member)     => Atom.Member(output, member)
        case Policy.Tree.Match(index, arms) =>
          // Exhaustiveness makes the final arm the only remaining possibility.
          val kind = parameters(index).kind
          arms.init.foldRight(branch(arms.last.result)): (arm, otherwise) =>
            val answer = branch(arm.result)
            arm.labels.foldRight(otherwise): (name, rest) =>
              val condition = Test(arguments(index), Comparison.Eq, Atom.Member(kind, name))
              Atom.Select(condition, answer, rest)
    branch(body)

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
  final case class Arm(labels: List[String], result: Tree) derives CanEqual
  final private case class Choice(kind: String, members: Vector[String])

  enum Tree derives CanEqual:
    case Answer(member: String)
    case Match(index: Int, arms: List[Arm])

    private[vow] lazy val byMember: Map[String, Tree] = this match
      case Answer(_)      => Map.empty
      case Match(_, arms) => arms.iterator.flatMap(arm => arm.labels.map(_ -> arm.result)).toMap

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
    Resolve.unique(labels) *> known *> complete

  private[vow] def resolve(
      declarations: List[Source.Policy],
      schema: Schema,
      types: Map[String, String]
  ): Checked[List[Policy]] =
    def choice(name: Name): Checked[Choice] =
      val kind = types.getOrElse(name.text, name.text)
      choices(schema, kind, name).map(Choice(kind, _))

    def resolvePolicy(source: Source.Policy): Checked[Policy] =
      val parameters = source.params.toVector.traverse: field =>
        choice(field.kind).map(tpe => Field(field.name.text, tpe.kind))
      val unique = Resolve.unique(source.params.map(_.name))
      (unique *> parameters, choice(source.output)).tupled.andThen: (params, output) =>
        val tree = new DecisionTree(schema, params, output)
        tree.resolve(source.body, Set.empty).andThen: body =>
          val matched = tree.parametersUsed(body)
          source.params.zipWithIndex.traverse_ { case (field, index) =>
            Validated.condNec(
              matched(index),
              (),
              field.name.error(
                "V142",
                s"Policy ${source.name.text} never uses '${field.name.text}'."
              )
            )
          }.as(Policy(source.name.text, params, output.kind, body))

    Resolve.unique(declarations.map(_.name)) *> declarations.traverse(resolvePolicy)

  final private class DecisionTree(schema: Schema, parameters: Vector[Field], output: Choice):
    def parametersUsed(tree: Tree): Set[Int] =
      tree match
        case Tree.Answer(_) => Set.empty
        case Tree.Match(index, arms) =>
          arms.iterator.flatMap(arm => parametersUsed(arm.result)).toSet + index

    def resolve(tree: Source.ChoiceTree, used: Set[Int]): Checked[Tree] =
      val subject = tree.subject
      val index   = parameters.indexWhere(_.name == subject.text)
      if index < 0 then
        subject.error("V142", s"Unknown policy parameter '${subject.text}'.").invalidNec
      else if used(index) then
        subject.error("V142", s"This branch already matched '${subject.text}'.").invalidNec
      else
        val kind = parameters(index).kind
        val coverage = choices(schema, kind, subject).andThen: members =>
          cover(subject, kind, members, tree.arms.flatMap(_.labels))
        val children = tree.arms.traverse: arm =>
          val child = arm.result match
            case value: Name =>
              Validated.condNec(
                output.members.contains(value.text),
                Tree.Answer(value.text),
                value.error("V116", s"'${value.text}' is not a member of ${output.kind}.")
              )
            case next: Source.ChoiceTree => resolve(next, used + index)
          child.map(answer => Arm(arm.labels.map(_.text), answer))
        coverage *> children.map(arms => Tree.Match(index, arms))
