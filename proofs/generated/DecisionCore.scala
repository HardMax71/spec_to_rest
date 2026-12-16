object Str_Literal {

private def checkAscii(k : Int) : Int =
  0 <= k && k < 128 match {
    case true => k
    case false => sys.error("Non-ASCII character in literal")
  }

private def charOfAscii(k : BigInt) : Char =
  (k % 128).charValue

private def asciiOfChar(c : Char) : BigInt =
  BigInt(checkAscii(c.toInt))

def literalOfAsciis(ks : List[BigInt]) : String =
  ks.map(charOfAscii).mkString

def asciisOfLiteral(s : String) : List[BigInt] =
  s.toList.map(asciiOfChar)

}


object DecisionCore {

def equal_boola(a : Boolean, b : Boolean) : Boolean =
  (a match { case true => b case false => ! b })

trait equal[A] {
  val `DecisionCore.equal` : (A, A) => Boolean
}
def equal[A](a : A, b : A)(implicit A: equal[A]) : Boolean =
  A.`DecisionCore.equal`(a, b)
object equal {
  implicit def `DecisionCore.equal_prod`[A : equal, B : equal] : equal[(A, B)] =
    new equal[(A, B)] {
    val `DecisionCore.equal` = (a : (A, B), b : (A, B)) =>
      equal_proda[A, B](a, b)
  }
  implicit def `DecisionCore.equal_option`[A : equal] : equal[Option[A]] = new
    equal[Option[A]] {
    val `DecisionCore.equal` = (a : Option[A], b : Option[A]) =>
      equal_optiona[A](a, b)
  }
  implicit def `DecisionCore.equal_expr` : equal[expr] = new equal[expr] {
    val `DecisionCore.equal` = (a : expr, b : expr) => equal_expra(a, b)
  }
  implicit def `DecisionCore.equal_char` : equal[CodeUnit] = new equal[CodeUnit]
    {
    val `DecisionCore.equal` = (a : CodeUnit, b : CodeUnit) => equal_chara(a, b)
  }
  implicit def `DecisionCore.equal_list`[A : equal] : equal[List[A]] = new
    equal[List[A]] {
    val `DecisionCore.equal` = (a : List[A], b : List[A]) =>
      equal_lista[A](a, b)
  }
  implicit def `DecisionCore.equal_bool` : equal[Boolean] = new equal[Boolean] {
    val `DecisionCore.equal` = (a : Boolean, b : Boolean) => equal_boola(a, b)
  }
}

def eq[A : equal](a : A, b : A) : Boolean = equal[A](a, b)

def equal_lista[A : equal](x0 : List[A], x1 : List[A]) : Boolean = (x0, x1)
  match {
  case (Nil, x21 :: x22) => false
  case (x21 :: x22, Nil) => false
  case (x21 :: x22, y21 :: y22) => eq[A](x21, y21) && equal_lista[A](x22, y22)
  case (Nil, Nil) => true
}

abstract sealed class CodeUnit
final case class Char(a : Boolean, b : Boolean, c : Boolean, d : Boolean,
                       e : Boolean, f : Boolean, g : Boolean, h : Boolean)
  extends CodeUnit

def equal_chara(x0 : CodeUnit, x1 : CodeUnit) : Boolean = (x0, x1) match {
  case (Char(x1, x2, x3, x4, x5, x6, x7, x8),
         Char(y1, y2, y3, y4, y5, y6, y7, y8))
    => equal_boola(x1, y1) &&
         (equal_boola(x2, y2) &&
           (equal_boola(x3, y3) &&
             (equal_boola(x4, y4) &&
               (equal_boola(x5, y5) &&
                 (equal_boola(x6, y6) &&
                   (equal_boola(x7, y7) && equal_boola(x8, y8)))))))
}

abstract sealed class expr
final case class Ref(a : Boolean, b : List[CodeUnit]) extends expr
final case class Numeric(a : List[CodeUnit]) extends expr
final case class Member(a : List[CodeUnit], b : List[CodeUnit]) extends expr
final case class Items(a : List[CodeUnit], b : Boolean,
                        c : List[List[CodeUnit]])
  extends expr
final case class Calculate(a : expr, b : List[CodeUnit], c : expr) extends expr
final case class Choose(a : expr, b : List[CodeUnit], c : expr, d : expr,
                         e : expr)
  extends expr
final case class Invoke(a : List[CodeUnit], b : List[expr]) extends expr

def equal_expra(x0 : expr, x1 : expr) : Boolean = (x0, x1) match {
  case (Choose(x61, x62, x63, x64, x65), Invoke(x71, x72)) => false
  case (Invoke(x71, x72), Choose(x61, x62, x63, x64, x65)) => false
  case (Calculate(x51, x52, x53), Invoke(x71, x72)) => false
  case (Invoke(x71, x72), Calculate(x51, x52, x53)) => false
  case (Calculate(x51, x52, x53), Choose(x61, x62, x63, x64, x65)) => false
  case (Choose(x61, x62, x63, x64, x65), Calculate(x51, x52, x53)) => false
  case (Items(x41, x42, x43), Invoke(x71, x72)) => false
  case (Invoke(x71, x72), Items(x41, x42, x43)) => false
  case (Items(x41, x42, x43), Choose(x61, x62, x63, x64, x65)) => false
  case (Choose(x61, x62, x63, x64, x65), Items(x41, x42, x43)) => false
  case (Items(x41, x42, x43), Calculate(x51, x52, x53)) => false
  case (Calculate(x51, x52, x53), Items(x41, x42, x43)) => false
  case (Member(x31, x32), Invoke(x71, x72)) => false
  case (Invoke(x71, x72), Member(x31, x32)) => false
  case (Member(x31, x32), Choose(x61, x62, x63, x64, x65)) => false
  case (Choose(x61, x62, x63, x64, x65), Member(x31, x32)) => false
  case (Member(x31, x32), Calculate(x51, x52, x53)) => false
  case (Calculate(x51, x52, x53), Member(x31, x32)) => false
  case (Member(x31, x32), Items(x41, x42, x43)) => false
  case (Items(x41, x42, x43), Member(x31, x32)) => false
  case (Numeric(x2), Invoke(x71, x72)) => false
  case (Invoke(x71, x72), Numeric(x2)) => false
  case (Numeric(x2), Choose(x61, x62, x63, x64, x65)) => false
  case (Choose(x61, x62, x63, x64, x65), Numeric(x2)) => false
  case (Numeric(x2), Calculate(x51, x52, x53)) => false
  case (Calculate(x51, x52, x53), Numeric(x2)) => false
  case (Numeric(x2), Items(x41, x42, x43)) => false
  case (Items(x41, x42, x43), Numeric(x2)) => false
  case (Numeric(x2), Member(x31, x32)) => false
  case (Member(x31, x32), Numeric(x2)) => false
  case (Ref(x11, x12), Invoke(x71, x72)) => false
  case (Invoke(x71, x72), Ref(x11, x12)) => false
  case (Ref(x11, x12), Choose(x61, x62, x63, x64, x65)) => false
  case (Choose(x61, x62, x63, x64, x65), Ref(x11, x12)) => false
  case (Ref(x11, x12), Calculate(x51, x52, x53)) => false
  case (Calculate(x51, x52, x53), Ref(x11, x12)) => false
  case (Ref(x11, x12), Items(x41, x42, x43)) => false
  case (Items(x41, x42, x43), Ref(x11, x12)) => false
  case (Ref(x11, x12), Member(x31, x32)) => false
  case (Member(x31, x32), Ref(x11, x12)) => false
  case (Ref(x11, x12), Numeric(x2)) => false
  case (Numeric(x2), Ref(x11, x12)) => false
  case (Invoke(x71, x72), Invoke(y71, y72)) =>
    equal_lista[CodeUnit](x71, y71) && equal_lista[expr](x72, y72)
  case (Choose(x61, x62, x63, x64, x65), Choose(y61, y62, y63, y64, y65)) =>
    equal_expra(x61, y61) &&
      (equal_lista[CodeUnit](x62, y62) &&
        (equal_expra(x63, y63) &&
          (equal_expra(x64, y64) && equal_expra(x65, y65))))
  case (Calculate(x51, x52, x53), Calculate(y51, y52, y53)) =>
    equal_expra(x51, y51) &&
      (equal_lista[CodeUnit](x52, y52) && equal_expra(x53, y53))
  case (Items(x41, x42, x43), Items(y41, y42, y43)) =>
    equal_lista[CodeUnit](x41, y41) &&
      (equal_boola(x42, y42) && equal_lista[List[CodeUnit]](x43, y43))
  case (Member(x31, x32), Member(y31, y32)) =>
    equal_lista[CodeUnit](x31, y31) && equal_lista[CodeUnit](x32, y32)
  case (Numeric(x2), Numeric(y2)) => equal_lista[CodeUnit](x2, y2)
  case (Ref(x11, x12), Ref(y11, y12)) =>
    equal_boola(x11, y11) && equal_lista[CodeUnit](x12, y12)
}

def equal_optiona[A : equal](x0 : Option[A], x1 : Option[A]) : Boolean =
  (x0, x1) match {
  case (None, Some(x2)) => false
  case (Some(x2), None) => false
  case (Some(x2), Some(y2)) => eq[A](x2, y2)
  case (None, None) => true
}

def equal_proda[A : equal, B : equal](x0 : (A, B), x1 : (A, B)) : Boolean =
  (x0, x1) match {
  case ((x1, x2), (y1, y2)) => eq[A](x1, y1) && eq[B](x2, y2)
}

abstract sealed class num
final case class NumeralOne() extends num
final case class Bit0(a : num) extends num
final case class Bit1(a : num) extends num

def one_integera : BigInt = BigInt(1)

trait one[A] {
  val `DecisionCore.one` : A
}
def one[A](implicit A: one[A]) : A = A.`DecisionCore.one`
object one {
  implicit def `DecisionCore.one_integer` : one[BigInt] = new one[BigInt] {
    val `DecisionCore.one` = one_integera
  }
}

trait zero[A] {
  val `DecisionCore.zero` : A
}
def zero[A](implicit A: zero[A]) : A = A.`DecisionCore.zero`
object zero {
  implicit def `DecisionCore.zero_integer` : zero[BigInt] = new zero[BigInt] {
    val `DecisionCore.zero` = BigInt(0)
  }
}

trait zero_neq_one[A] extends one[A] with zero[A] {
}
object zero_neq_one {
  implicit def `DecisionCore.zero_neq_one_integer` : zero_neq_one[BigInt] = new
    zero_neq_one[BigInt] {
    val `DecisionCore.zero` = BigInt(0)
    val `DecisionCore.one` = one_integera
  }
}

abstract sealed class nat
final case class zero_nat() extends nat
final case class Suc(a : nat) extends nat

abstract sealed class row[A, B, C]
final case class Branch[A, B, C](a : A, b : List[B], c : C) extends row[A, B, C]

abstract sealed class operand
final case class Word(a : List[CodeUnit]) extends operand
final case class Sequence(a : List[List[CodeUnit]]) extends operand

abstract sealed class rhs
final case class Value(a : operand) extends rhs
final case class Arithmetic(a : operand, b : List[CodeUnit], c : operand)
  extends rhs
final case class Conditional(a : (operand, (List[CodeUnit], operand)),
                              b : operand, c : operand)
  extends rhs

abstract sealed class block
final case class Init() extends block
final case class Mark() extends block
final case class ReadBit() extends block
final case class Select() extends block
final case class Return() extends block

abstract sealed class result
final case class Reject(a : List[CodeUnit]) extends result
final case class Commit(a : (List[CodeUnit], List[expr]),
                         b : List[(List[CodeUnit], List[expr])])
  extends result

abstract sealed class answer
final case class Deny(a : List[CodeUnit]) extends answer
final case class Move(a : (List[CodeUnit], List[(List[CodeUnit], Option[rhs])]),
                       b : List[(List[CodeUnit],
                                  List[(List[CodeUnit], Option[rhs])])])
  extends answer

abstract sealed class answers
final case class Direct(a : answer) extends answers
final case class Conditions(a : List[(List[(operand,
     (List[CodeUnit], operand))],
                                       answer)],
                             b : Option[answer])
  extends answers
final case class Cases(a : List[CodeUnit], b : List[List[CodeUnit]],
                        c : List[CodeUnit],
                        d : List[(List[List[CodeUnit]], answer)])
  extends answers

abstract sealed class condition[A]
final case class Guard[A](a : A) extends condition[A]
final case class Unless[A](a : List[A]) extends condition[A]

abstract sealed class statement
final case class Rule(a : Boolean,
                       b : (List[CodeUnit],
                             List[(List[CodeUnit], Option[List[CodeUnit]])]),
                       c : List[(operand, (List[CodeUnit], operand))],
                       d : answer, e : Option[answer])
  extends statement
final case class Group(a : (List[CodeUnit],
                             List[(List[CodeUnit], Option[List[CodeUnit]])]),
                        b : List[List[CodeUnit]], c : Option[List[CodeUnit]],
                        d : List[(operand, (List[CodeUnit], operand))],
                        e : Option[List[CodeUnit]], f : answers)
  extends statement

abstract sealed class obligation
final case class Safety() extends obligation
final case class Eventual() extends obligation

abstract sealed class operator
final case class Plus() extends operator
final case class Minus() extends operator
final case class Times() extends operator

abstract sealed class instruction[A, B, C, D]
final case class Expect[A, D, C, B](a : A, b : List[D], c : C, d : Option[C])
  extends instruction[A, B, C, D]
final case class Handle[A, B, C, D](a : A, b : List[B], c : C, d : Option[C])
  extends instruction[A, B, C, D]

abstract sealed class policy_tree
final case class Yield(a : List[CodeUnit]) extends policy_tree
final case class Switch(a : List[CodeUnit],
                         b : List[(List[List[CodeUnit]], policy_tree)])
  extends policy_tree

abstract sealed class relation3
final case class Below() extends relation3
final case class EqualTo() extends relation3
final case class Above() extends relation3

def id[A] : A => A = ((x : A) => x)

def comp[A, B, C](f : A => B, g : C => A) : C => B = ((x : C) => f(g(x)))

def drop[A](n : nat, x1 : List[A]) : List[A] = (n, x1) match {
  case (n, Nil) => Nil
  case (n, x :: xs) => (n match {
                          case zero_nat() => x :: xs
                          case Suc(m) => drop[A](m, xs)
                        })
}

def maps[A, B](f : A => List[B], x1 : List[A]) : List[B] = (f, x1) match {
  case (f, Nil) => Nil
  case (f, x :: xs) => f(x) ++ maps[A, B](f, xs)
}

def nulla[A](x0 : List[A]) : Boolean = x0 match {
  case Nil => true
  case x :: xs => false
}

def take[A](n : nat, x1 : List[A]) : List[A] = (n, x1) match {
  case (n, Nil) => Nil
  case (n, x :: xs) => (n match {
                          case zero_nat() => Nil
                          case Suc(m) => x :: take[A](m, xs)
                        })
}

def foldr[A, B](f : A => B => B, x1 : List[A]) : B => B = (f, x1) match {
  case (f, Nil) => id[B]
  case (f, x :: xs) => comp[B, B, B](f(x), foldr[A, B](f, xs))
}

def map_of[A : equal, B](x0 : List[(A, B)], k : A) : Option[B] = (x0, k) match {
  case (Nil, k) => None
  case ((l, v) :: ps, k) =>
    (eq[A](l, k) match { case true => Some[B](v)
      case false => map_of[A, B](ps, k) })
}

def concat[A](xss : List[List[A]]) : List[A] =
  (foldr[List[A],
          List[A]](((a : List[A]) => (b : List[A]) => a ++ b), xss)).apply(Nil)

def filter[A](p : A => Boolean, x1 : List[A]) : List[A] = (p, x1) match {
  case (p, Nil) => Nil
  case (p, x :: xs) =>
    (p(x) match { case true => x :: filter[A](p, xs)
      case false => filter[A](p, xs) })
}

def member[A : equal](x0 : List[A], y : A) : Boolean = (x0, y) match {
  case (Nil, y) => false
  case (x :: xs, y) => eq[A](x, y) || member[A](xs, y)
}

def map[A, B](f : A => B, x1 : List[A]) : List[B] = (f, x1) match {
  case (f, Nil) => Nil
  case (f, x21 :: x22) => f(x21) :: map[A, B](f, x22)
}

def tag : (List[CodeUnit]) => List[CodeUnit] =
  ((a : List[CodeUnit]) =>
    map[CodeUnit,
         CodeUnit](((c : CodeUnit) =>
                     (equal_chara(c, Char(false, true, true, true, false, true,
   false, false)) match {
                       case true => Char(true, true, true, true, true, false,
  true, false)
                       case false => c })),
                    a))

def list_ex[A](p : A => Boolean, x1 : List[A]) : Boolean = (p, x1) match {
  case (p, Nil) => false
  case (p, x :: xs) => p(x) || list_ex[A](p, xs)
}

def join_lines(x0 : List[List[CodeUnit]]) : List[CodeUnit] = x0 match {
  case Nil => Nil
  case List(x) => x
  case x :: y :: xs =>
    x ++ (List(Char(false, false, true, true, false, true, false, false),
                Char(false, false, false, false, false, true, false, false)) ++
           join_lines(y :: xs))
}

def call(name : List[CodeUnit], xs : List[List[CodeUnit]]) : List[CodeUnit] =
  (nulla[List[CodeUnit]](xs) match { case true => name
    case false => name ++
                    (List(Char(false, false, false, true, false, true, false,
                                false)) ++
                      (join_lines(xs) ++
                        List(Char(true, false, false, true, false, true, false,
                                   false))))
    })

def scala_expr(x0 : expr) : List[CodeUnit] = x0 match {
  case Ref(saved, x) =>
    (saved match {
      case true => List(Char(true, true, false, false, true, true, true, false),
                         Char(true, false, false, false, false, true, true,
                               false),
                         Char(false, true, true, false, true, true, true,
                               false),
                         Char(true, false, true, false, false, true, true,
                               false),
                         Char(false, false, true, false, false, true, true,
                               false),
                         Char(false, true, true, true, false, true, false,
                               false))
      case false => List(Char(true, false, true, false, false, true, true,
                               false),
                          Char(false, true, true, false, true, true, true,
                                false),
                          Char(true, false, true, false, false, true, true,
                                false),
                          Char(false, true, true, true, false, true, true,
                                false),
                          Char(false, false, true, false, true, true, true,
                                false),
                          Char(false, true, true, true, false, true, false,
                                false))
      }) ++
      x
  case Numeric(n) => n
  case Member(t, m) =>
    t ++ (List(Char(false, true, true, true, false, true, false, false)) ++ m)
  case Items(t, opt, xs) =>
    {
      val vs =
        map[List[CodeUnit],
             List[CodeUnit]](((x : List[CodeUnit]) =>
                               t ++ (List(Char(false, true, true, true, false,
        true, false, false)) ++
                                      x)),
                              xs) : (List[List[CodeUnit]]);
      (opt match {
        case true => (nulla[List[CodeUnit]](vs) match {
                       case true => List(Char(false, true, true, true, false,
       false, true, false),
  Char(true, true, true, true, false, true, true, false),
  Char(false, true, true, true, false, true, true, false),
  Char(true, false, true, false, false, true, true, false))
                       case false => call(List(Char(true, true, false, false,
             true, false, true, false),
        Char(true, true, true, true, false, true, true, false),
        Char(true, false, true, true, false, true, true, false),
        Char(true, false, true, false, false, true, true, false)),
   vs)
                       })
        case false => List(Char(false, false, true, true, false, false, true,
                                 false),
                            Char(true, false, false, true, false, true, true,
                                  false),
                            Char(true, true, false, false, true, true, true,
                                  false),
                            Char(false, false, true, false, true, true, true,
                                  false),
                            Char(true, true, false, true, true, false, true,
                                  false)) ++
                        (t ++ (List(Char(true, false, true, true, true, false,
  true, false),
                                     Char(false, false, false, true, false,
   true, false, false)) ++
                                (join_lines(vs) ++
                                  List(Char(true, false, false, true, false,
     true, false, false)))))
        })
    }
  case Invoke(f, args) =>
    call(List(Char(false, false, false, false, true, true, true, false),
               Char(true, true, true, true, false, true, true, false),
               Char(false, false, true, true, false, true, true, false),
               Char(true, false, false, true, false, true, true, false),
               Char(true, true, false, false, false, true, true, false),
               Char(true, false, false, true, true, true, true, false),
               Char(true, true, true, true, true, false, true, false)) ++
           f,
          map[expr, List[CodeUnit]](((a : expr) => scala_expr(a)), args))
  case Calculate(a, opname, b) =>
    List(Char(false, false, false, true, false, true, false, false)) ++
      (scala_expr(a) ++
        (List(Char(false, true, true, true, false, true, false, false),
               Char(false, false, true, false, true, true, true, false),
               Char(true, true, true, true, false, true, true, false),
               Char(false, false, true, true, false, false, true, false),
               Char(true, true, true, true, false, true, true, false),
               Char(false, true, true, true, false, true, true, false),
               Char(true, true, true, false, false, true, true, false),
               Char(false, false, false, false, false, true, false, false)) ++
          (opname ++
            (List(Char(false, false, false, false, false, true, false,
                        false)) ++
              (scala_expr(b) ++
                List(Char(true, false, false, true, false, true, false, false),
                      Char(false, true, true, true, false, true, false, false),
                      Char(false, false, true, false, true, true, true, false),
                      Char(true, true, true, true, false, true, true, false),
                      Char(true, false, false, true, false, false, true, false),
                      Char(false, true, true, true, false, true, true, false),
                      Char(false, false, true, false, true, true, true,
                            false)))))))
  case Choose(a, opname, b, x, y) =>
    List(Char(false, false, false, true, false, true, false, false),
          Char(true, false, false, true, false, true, true, false),
          Char(false, true, true, false, false, true, true, false),
          Char(false, false, false, false, false, true, false, false)) ++
      (scala_expr(a) ++
        (List(Char(false, false, false, false, false, true, false, false)) ++
          (opname ++
            (List(Char(false, false, false, false, false, true, false,
                        false)) ++
              (scala_expr(b) ++
                (List(Char(false, false, false, false, false, true, false,
                            false),
                       Char(false, false, true, false, true, true, true, false),
                       Char(false, false, false, true, false, true, true,
                             false),
                       Char(true, false, true, false, false, true, true, false),
                       Char(false, true, true, true, false, true, true, false),
                       Char(false, false, false, false, false, true, false,
                             false)) ++
                  (scala_expr(x) ++
                    (List(Char(false, false, false, false, false, true, false,
                                false),
                           Char(true, false, true, false, false, true, true,
                                 false),
                           Char(false, false, true, true, false, true, true,
                                 false),
                           Char(true, true, false, false, true, true, true,
                                 false),
                           Char(true, false, true, false, false, true, true,
                                 false),
                           Char(false, false, false, false, false, true, false,
                                 false)) ++
                      (scala_expr(y) ++
                        List(Char(true, false, false, true, false, true, false,
                                   false)))))))))))
}

def make(x0 : (List[CodeUnit], List[expr])) : List[CodeUnit] = x0 match {
  case (name, args) =>
    call(name, map[expr, List[CodeUnit]](((a : expr) => scala_expr(a)), args))
}

def equal_block(x0 : block, x1 : block) : Boolean = (x0, x1) match {
  case (Select(), Return()) => false
  case (Return(), Select()) => false
  case (ReadBit(), Return()) => false
  case (Return(), ReadBit()) => false
  case (ReadBit(), Select()) => false
  case (Select(), ReadBit()) => false
  case (Mark(), Return()) => false
  case (Return(), Mark()) => false
  case (Mark(), Select()) => false
  case (Select(), Mark()) => false
  case (Mark(), ReadBit()) => false
  case (ReadBit(), Mark()) => false
  case (Init(), Return()) => false
  case (Return(), Init()) => false
  case (Init(), Select()) => false
  case (Select(), Init()) => false
  case (Init(), ReadBit()) => false
  case (ReadBit(), Init()) => false
  case (Init(), Mark()) => false
  case (Mark(), Init()) => false
  case (Return(), Return()) => true
  case (Select(), Select()) => true
  case (ReadBit(), ReadBit()) => true
  case (Mark(), Mark()) => true
  case (Init(), Init()) => true
}

def length_tailrec[A](x0 : List[A], n : nat) : nat = (x0, n) match {
  case (Nil, n) => n
  case (x :: xs, n) => length_tailrec[A](xs, Suc(n))
}

def size_list[A](xs : List[A]) : nat = length_tailrec[A](xs, zero_nat())

def scala_result(x0 : result) : List[CodeUnit] = x0 match {
  case Reject(code) =>
    List(Char(false, false, true, false, false, false, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(true, true, false, false, false, true, true, false),
          Char(true, false, false, true, false, true, true, false),
          Char(true, true, false, false, true, true, true, false),
          Char(true, false, false, true, false, true, true, false),
          Char(true, true, true, true, false, true, true, false),
          Char(false, true, true, true, false, true, true, false),
          Char(false, true, true, true, false, true, false, false),
          Char(false, true, false, false, true, false, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(false, true, false, true, false, true, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(true, true, false, false, false, true, true, false),
          Char(false, false, true, false, true, true, true, false),
          Char(false, false, false, true, false, true, false, false)) ++
      (List(Char(false, true, false, false, false, true, false, false)) ++
        (code ++
          (List(Char(false, true, false, false, false, true, false, false)) ++
            List(Char(true, false, false, true, false, true, false, false)))))
  case Commit(s, rs) =>
    List(Char(false, false, true, false, false, false, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(true, true, false, false, false, true, true, false),
          Char(true, false, false, true, false, true, true, false),
          Char(true, true, false, false, true, true, true, false),
          Char(true, false, false, true, false, true, true, false),
          Char(true, true, true, true, false, true, true, false),
          Char(false, true, true, true, false, true, true, false),
          Char(false, true, true, true, false, true, false, false),
          Char(true, true, false, false, false, false, true, false),
          Char(true, true, true, true, false, true, true, false),
          Char(true, false, true, true, false, true, true, false),
          Char(true, false, true, true, false, true, true, false),
          Char(true, false, false, true, false, true, true, false),
          Char(false, false, true, false, true, true, true, false),
          Char(false, false, false, true, false, true, false, false),
          Char(true, true, false, false, true, false, true, false),
          Char(false, false, true, false, true, true, true, false),
          Char(true, false, false, false, false, true, true, false),
          Char(false, false, true, false, true, true, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(false, true, true, true, false, true, false, false)) ++
      (make(s) ++
        (List(Char(false, false, true, true, false, true, false, false),
               Char(false, false, false, false, false, true, false, false)) ++
          ((nulla[(List[CodeUnit], List[expr])](rs) match {
             case true => List(Char(false, true, true, true, false, false, true,
                                     false),
                                Char(true, false, false, true, false, true,
                                      true, false),
                                Char(false, false, true, true, false, true,
                                      true, false))
             case false => call(List(Char(false, false, true, true, false,
   false, true, false),
                                      Char(true, false, false, true, false,
    true, true, false),
                                      Char(true, true, false, false, true, true,
    true, false),
                                      Char(false, false, true, false, true,
    true, true, false)),
                                 map[(List[CodeUnit], List[expr]),
                                      List[CodeUnit]](((v : (List[CodeUnit],
                      List[expr]))
                 =>
                List(Char(false, true, false, false, true, false, true, false),
                      Char(true, false, true, false, false, true, true, false),
                      Char(true, false, false, false, true, true, true, false),
                      Char(true, false, true, false, true, true, true, false),
                      Char(true, false, true, false, false, true, true, false),
                      Char(true, true, false, false, true, true, true, false),
                      Char(false, false, true, false, true, true, true, false),
                      Char(false, true, true, true, false, true, false,
                            false)) ++
                  make(v)),
               rs))
             }) ++
            List(Char(true, false, false, true, false, true, false, false)))))
}

def pattern(owner : List[CodeUnit], kind : List[CodeUnit],
             x2 : (List[CodeUnit], Boolean)) : List[CodeUnit]
  =
  (owner, kind, x2) match {
  case (owner, kind, (tag, fields)) =>
    (fields match {
      case true => owner ++
                     List(Char(false, true, false, true, true, true, false,
                                false),
                           Char(false, false, false, false, false, true, false,
                                 false))
      case false => Nil }) ++
      (kind ++
        (List(Char(false, true, true, true, false, true, false, false)) ++ tag))
}

def scala_route(x0 : (Option[(List[CodeUnit], Boolean)],
                       (List[CodeUnit], Boolean))) : List[CodeUnit]
  =
  x0 match {
  case (s, e) =>
    List(Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(true, true, false, false, false, true, true, false),
          Char(true, false, false, false, false, true, true, false),
          Char(true, true, false, false, true, true, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, true, false, true, false, false)) ++
      ((s match {
          case None =>
            List(Char(false, true, true, true, false, false, true, false),
                  Char(true, true, true, true, false, true, true, false),
                  Char(false, true, true, true, false, true, true, false),
                  Char(true, false, true, false, false, true, true, false))
          case Some(v) =>
            call(List(Char(true, true, false, false, true, false, true, false),
                       Char(true, true, true, true, false, true, true, false),
                       Char(true, false, true, true, false, true, true, false),
                       Char(true, false, true, false, false, true, true,
                             false)),
                  List(pattern(List(Char(true, true, false, false, true, true,
  true, false),
                                     Char(true, false, false, false, false,
   true, true, false),
                                     Char(false, true, true, false, true, true,
   true, false),
                                     Char(true, false, true, false, false, true,
   true, false),
                                     Char(false, false, true, false, false,
   true, true, false)),
                                List(Char(true, true, false, false, true, false,
   true, false),
                                      Char(false, false, true, false, true,
    true, true, false),
                                      Char(true, false, false, false, false,
    true, true, false),
                                      Char(false, false, true, false, true,
    true, true, false),
                                      Char(true, false, true, false, false,
    true, true, false)),
                                v)))
        }) ++
        (List(Char(false, false, true, true, false, true, false, false),
               Char(false, false, false, false, false, true, false, false)) ++
          (pattern(List(Char(true, false, true, false, false, true, true,
                              false),
                         Char(false, true, true, false, true, true, true,
                               false),
                         Char(true, false, true, false, false, true, true,
                               false),
                         Char(false, true, true, true, false, true, true,
                               false),
                         Char(false, false, true, false, true, true, true,
                               false)),
                    List(Char(true, false, true, false, false, false, true,
                               false),
                          Char(false, true, true, false, true, true, true,
                                false),
                          Char(true, false, true, false, false, true, true,
                                false),
                          Char(false, true, true, true, false, true, true,
                                false),
                          Char(false, false, true, false, true, true, true,
                                false)),
                    e) ++
            List(Char(true, false, false, true, false, true, false, false)))))
}

def plus_nat(x0 : nat, n : nat) : nat = (x0, n) match {
  case (zero_nat(), n) => n
  case (Suc(m), n) => plus_nat(m, Suc(n))
}

def one_nat : nat = Suc(zero_nat())

def nat_of_num(x0 : num) : nat = x0 match {
  case NumeralOne() => one_nat
  case Bit0(n) => {
                    val m = nat_of_num(n) : nat;
                    plus_nat(m, m)
                  }
  case Bit1(n) => {
                    val m = nat_of_num(n) : nat;
                    Suc(plus_nat(m, m))
                  }
}

def minus_nat(m : nat, n : nat) : nat = (m, n) match {
  case (m, zero_nat()) => m
  case (zero_nat(), n) => zero_nat()
  case (Suc(m), Suc(n)) => minus_nat(m, n)
}

def equal_nat(x0 : nat, x1 : nat) : Boolean = (x0, x1) match {
  case (zero_nat(), Suc(x2)) => false
  case (Suc(x2), zero_nat()) => false
  case (Suc(x2), Suc(y2)) => equal_nat(x2, y2)
  case (zero_nat(), zero_nat()) => true
}

def less_eq_nat(x0 : nat, n : nat) : Boolean = (x0, n) match {
  case (zero_nat(), n) => true
  case (Suc(m), n) => less_nat(m, n)
}

def less_nat(n : nat, x1 : nat) : Boolean = (n, x1) match {
  case (n, zero_nat()) => false
  case (m, Suc(n)) => less_eq_nat(m, n)
}

def divmod_nat(m : nat, n : nat) : (nat, nat) =
  (equal_nat(n, zero_nat()) || less_nat(m, n) match {
    case true => (zero_nat(), m)
    case false => {
                    val (q, a) = divmod_nat(minus_nat(m, n), n) : ((nat, nat));
                    (Suc(q), a)
                  }
    })

def snd[A, B](x0 : (A, B)) : B = x0 match {
  case (x1, x2) => x2
}

def modulo_nat(m : nat, n : nat) : nat = snd[nat, nat](divmod_nat(m, n))

def fst[A, B](x0 : (A, B)) : A = x0 match {
  case (x1, x2) => x1
}

def divide_nat(m : nat, n : nat) : nat = fst[nat, nat](divmod_nat(m, n))

def decimal(n : nat) : List[CodeUnit] =
  (less_nat(n, nat_of_num(Bit0(Bit1(Bit0(NumeralOne()))))) match {
    case true => Nil
    case false => decimal(divide_nat(n, nat_of_num(Bit0(Bit1(Bit0(NumeralOne()))))))
    }) ++
    take[CodeUnit](one_nat,
                    drop[CodeUnit](modulo_nat(n,
       nat_of_num(Bit0(Bit1(Bit0(NumeralOne()))))),
                                    List(Char(false, false, false, false, true,
       true, false, false),
  Char(true, false, false, false, true, true, false, false),
  Char(false, true, false, false, true, true, false, false),
  Char(true, true, false, false, true, true, false, false),
  Char(false, false, true, false, true, true, false, false),
  Char(true, false, true, false, true, true, false, false),
  Char(false, true, true, false, true, true, false, false),
  Char(true, true, true, false, true, true, false, false),
  Char(false, false, false, true, true, true, false, false),
  Char(true, false, false, true, true, true, false, false))))

def action_lines(i : nat,
                  x1 : List[row[(Option[(List[CodeUnit], Boolean)],
                                  (List[CodeUnit], Boolean)),
                                 condition[(expr, (List[CodeUnit], expr))],
                                 result]],
                  d : result) : List[List[CodeUnit]]
  =
  (i, x1, d) match {
  case (i, Nil, d) =>
    List(List(Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(true, true, false, false, false, true, true, false),
               Char(true, false, false, false, false, true, true, false),
               Char(true, true, false, false, true, true, true, false),
               Char(true, false, true, false, false, true, true, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, true, false, true, false, false)) ++
           (decimal(i) ++
             (List(Char(false, false, true, true, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, true, true, true, true, false, true, false),
                    Char(false, false, true, true, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, true, true, true, true, false, true, false),
                    Char(true, false, false, true, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, false, true, true, true, true, false, false),
                    Char(false, true, true, true, true, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, true, false, false, true, false, true, false),
                    Char(true, true, true, true, false, true, true, false),
                    Char(true, false, true, true, false, true, true, false),
                    Char(true, false, true, false, false, true, true, false),
                    Char(false, false, false, true, false, true, false,
                          false)) ++
               (scala_result(d) ++
                 List(Char(true, false, false, true, false, true, false,
                            false))))),
          List(Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(true, true, false, false, false, true, true, false),
                Char(true, false, false, false, false, true, true, false),
                Char(true, true, false, false, true, true, true, false),
                Char(true, false, true, false, false, true, true, false),
                Char(false, false, false, false, false, true, false, false),
                Char(true, true, true, true, true, false, true, false),
                Char(false, false, false, false, false, true, false, false),
                Char(true, false, true, true, true, true, false, false),
                Char(false, true, true, true, true, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, true, true, true, false, false, true, false),
                Char(true, true, true, true, false, true, true, false),
                Char(false, true, true, true, false, true, true, false),
                Char(true, false, true, false, false, true, true, false)))
  case (i, Branch(s, ts, a) :: cs, d) =>
    List(Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(true, true, false, false, false, true, true, false),
          Char(true, false, false, false, false, true, true, false),
          Char(true, true, false, false, true, true, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, true, false, true, false, false)) ++
      (decimal(i) ++
        (List(Char(false, false, true, true, false, true, false, false),
               Char(false, false, false, false, false, true, false, false)) ++
          (drop[CodeUnit](nat_of_num(Bit0(Bit0(Bit1(NumeralOne())))),
                           scala_route(s)) ++
            (List(Char(false, false, false, false, false, true, false, false),
                   Char(true, false, true, true, true, true, false, false),
                   Char(false, true, true, true, true, true, false, false),
                   Char(false, false, false, false, false, true, false, false),
                   Char(true, true, false, false, true, false, true, false),
                   Char(true, true, true, true, false, true, true, false),
                   Char(true, false, true, true, false, true, true, false),
                   Char(true, false, true, false, false, true, true, false),
                   Char(false, false, false, true, false, true, false,
                         false)) ++
              (scala_result(a) ++
                List(Char(true, false, false, true, false, true, false,
                           false))))))) ::
      action_lines(Suc(i), cs, d)
}

def scala_comparison(x0 : (expr, (List[CodeUnit], expr))) : List[CodeUnit] = x0
  match {
  case (a, (opname, b)) =>
    scala_expr(a) ++
      (List(Char(false, false, false, false, false, true, false, false)) ++
        (opname ++
          (List(Char(false, false, false, false, false, true, false, false)) ++
            scala_expr(b))))
}

def interpose[A](s : A, x1 : List[A]) : List[A] = (s, x1) match {
  case (s, Nil) => Nil
  case (s, List(x)) => List(x)
  case (s, x :: y :: xs) => x :: s :: interpose[A](s, y :: xs)
}

def scala_test(x0 : condition[(expr, (List[CodeUnit], expr))]) : List[CodeUnit]
  =
  x0 match {
  case Guard(t) => scala_comparison(t)
  case Unless(ts) =>
    List(Char(true, false, false, false, false, true, false, false),
          Char(false, false, false, true, false, true, false, false)) ++
      (concat[CodeUnit](interpose[List[CodeUnit]](List(Char(false, false, false,
                     false, false, true, false, false),
                Char(false, true, true, false, false, true, false, false),
                Char(false, true, true, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false)),
           map[(expr, (List[CodeUnit], expr)),
                List[CodeUnit]](((a : (expr, (List[CodeUnit], expr))) =>
                                  scala_comparison(a)),
                                 ts))) ++
        List(Char(true, false, false, true, false, true, false, false)))
}

def test_lines(i : nat,
                x1 : List[condition[(expr,
                                      (List[CodeUnit],
expr))]]) : List[List[CodeUnit]]
  =
  (i, x1) match {
  case (i, Nil) => Nil
  case (i, t :: ts) =>
    List(Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, true, true, false, false, true, true, false),
          Char(true, false, false, false, false, true, true, false),
          Char(true, true, false, false, false, true, true, false),
          Char(false, false, true, false, true, true, true, false),
          Char(true, true, false, false, true, true, true, false),
          Char(false, false, false, true, false, true, false, false)) ++
      (decimal(i) ++
        (List(Char(true, false, false, true, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(true, false, true, true, true, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, true, false, true, false, false),
               Char(true, false, false, true, false, true, true, false),
               Char(false, true, true, false, false, true, true, false),
               Char(false, false, false, false, false, true, false, false)) ++
          (scala_test(t) ++
            List(Char(false, false, false, false, false, true, false, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(false, false, false, true, false, true, true, false),
                  Char(true, false, true, false, false, true, true, false),
                  Char(false, true, true, true, false, true, true, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(true, false, false, false, true, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(true, false, true, false, false, true, true, false),
                  Char(false, false, true, true, false, true, true, false),
                  Char(true, true, false, false, true, true, true, false),
                  Char(true, false, true, false, false, true, true, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(false, false, false, false, true, true, false, false),
                  Char(true, false, false, true, false, true, false, false),
                  Char(false, true, true, true, false, true, false, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(true, true, true, true, false, true, true, false),
                  Char(false, true, false, false, false, false, true, false),
                  Char(true, false, false, true, true, true, true, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(true, false, true, false, false, true, true,
                        false))))) ::
      test_lines(Suc(i), ts)
}

def flag_lines(i : nat,
                x1 : List[row[(Option[(List[CodeUnit], Boolean)],
                                (List[CodeUnit], Boolean)),
                               condition[(expr, (List[CodeUnit], expr))],
                               result]]) : List[List[CodeUnit]]
  =
  (i, x1) match {
  case (i, Nil) => Nil
  case (i, Branch(s, ts, a) :: cs) =>
    List(List(Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(false, false, false, true, false, true, false, false),
               Char(false, false, false, false, true, true, true, false),
               Char(false, true, false, false, true, true, true, false),
               Char(true, false, true, false, false, true, true, false),
               Char(false, true, true, false, true, true, true, false),
               Char(true, false, false, true, false, true, true, false),
               Char(true, true, true, true, false, true, true, false),
               Char(true, false, true, false, true, true, true, false),
               Char(true, true, false, false, true, true, true, false),
               Char(false, false, true, true, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(true, false, false, true, false, true, true, false),
               Char(false, true, true, true, false, true, true, false),
               Char(false, false, false, false, true, true, true, false),
               Char(true, false, true, false, true, true, true, false),
               Char(false, false, true, false, true, true, true, false),
               Char(true, false, false, true, false, true, false, false),
               Char(false, false, false, false, false, true, false, false),
               Char(true, false, true, true, false, true, true, false),
               Char(true, false, false, false, false, true, true, false),
               Char(false, false, true, false, true, true, true, false),
               Char(true, true, false, false, false, true, true, false),
               Char(false, false, false, true, false, true, true, false)),
          scala_route(s) ++
            List(Char(false, false, false, false, false, true, false, false),
                  Char(true, false, true, true, true, true, false, false),
                  Char(false, true, true, true, true, true, false, false)),
          List(Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, false, false, false, false, true, false, false),
                Char(false, true, true, false, false, true, true, false),
                Char(true, false, false, false, false, true, true, false),
                Char(true, true, false, false, false, true, true, false),
                Char(false, false, true, false, true, true, true, false),
                Char(true, true, false, false, true, true, true, false),
                Char(false, false, false, true, false, true, false, false)) ++
            (decimal(i) ++
              List(Char(true, false, false, true, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, false, true, true, true, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, false, false, false, true, true, false,
                          false)))) ++
      (test_lines(Suc(i), ts) ++
        (List(List(Char(false, false, false, false, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, true, false, false, false, true, true, false),
                    Char(true, false, false, false, false, true, true, false),
                    Char(true, true, false, false, true, true, true, false),
                    Char(true, false, true, false, false, true, true, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, true, true, true, true, false, true, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(true, false, true, true, true, true, false, false),
                    Char(false, true, true, true, true, true, false, false),
                    Char(false, false, false, false, false, true, false, false),
                    Char(false, false, false, true, false, true, false, false),
                    Char(true, false, false, true, false, true, false,
                          false))) ++
          flag_lines(plus_nat(Suc(i),
                               size_list[condition[(expr,
             (List[CodeUnit], expr))]](ts)),
                      cs)))
}

def replicate[A](xa0 : nat, x : A) : List[A] = (xa0, x) match {
  case (zero_nat(), x) => Nil
  case (Suc(n), x) => x :: replicate[A](n, x)
}

def program(x0 : List[row[(Option[(List[CodeUnit], Boolean)],
                            (List[CodeUnit], Boolean)),
                           condition[(expr, (List[CodeUnit], expr))],
                           result]]) : List[block]
  =
  x0 match {
  case Nil => List(Return())
  case Branch(r, ts, a) :: cs =>
    Mark() ::
      replicate[block](Suc(size_list[condition[(expr,
         (List[CodeUnit], expr))]](ts)),
                        ReadBit()) ++
        (Select() :: program(cs))
}

def bridge(cs : List[row[(Option[(List[CodeUnit], Boolean)],
                           (List[CodeUnit], Boolean)),
                          condition[(expr, (List[CodeUnit], expr))], result]],
            d : result) : List[List[CodeUnit]]
  =
  List(List(Char(false, false, false, false, false, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, true, true, false, false, true, true, false),
             Char(false, false, false, false, false, true, false, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(true, true, false, false, false, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(true, true, true, false, true, false, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(false, false, false, true, false, true, true, false),
             Char(false, false, false, true, false, true, false, false),
             Char(false, false, false, false, true, true, true, false),
             Char(false, true, false, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, true, true, false, true, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(true, true, true, true, false, true, true, false),
             Char(true, false, true, false, true, true, true, false),
             Char(true, true, false, false, true, true, true, false),
             Char(false, true, false, true, true, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, true, true, true, false, false, true, false),
             Char(false, false, false, false, true, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(true, true, true, true, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(true, true, false, true, true, false, true, false),
             Char(true, true, false, false, true, false, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, false, false, false, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(true, false, true, true, true, false, true, false),
             Char(false, false, true, true, false, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, false, false, true, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(false, false, false, false, true, true, true, false),
             Char(true, false, true, false, true, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(false, true, false, true, true, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, false, true, false, false, false, true, false),
             Char(false, true, true, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, false, true, false, true, false, false),
             Char(false, false, false, true, false, true, false, false)),
        List(Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(false, true, false, true, true, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, true, true, true, false, true, false, false),
              Char(true, false, false, false, false, false, true, false),
              Char(false, true, false, false, true, true, true, false),
              Char(false, true, false, false, true, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(true, false, false, true, true, true, true, false),
              Char(true, true, false, true, true, false, true, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, true, true, true, false, true, false, false),
              Char(false, true, false, false, false, false, true, false),
              Char(true, false, false, true, true, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(true, false, true, true, true, false, true, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, false, true, true, true, true, false, false),
              Char(false, true, true, true, true, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, true, true, true, false, true, false, false),
              Char(true, false, false, true, false, false, true, false),
              Char(false, true, true, true, false, true, true, false),
              Char(false, false, true, false, true, true, true, false)),
        List(Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, false, false, true, false, true, false, false),
              Char(false, true, false, true, true, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, true, true, true, false, false, true, false),
              Char(false, false, false, false, true, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(true, false, false, true, false, true, true, false),
              Char(true, true, true, true, false, true, true, false),
              Char(false, true, true, true, false, true, true, false),
              Char(true, true, false, true, true, false, true, false),
              Char(false, false, true, false, false, false, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(true, false, false, true, false, true, true, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, false, false, true, false, true, true, false),
              Char(true, true, true, true, false, true, true, false),
              Char(false, true, true, true, false, true, true, false),
              Char(true, false, true, true, true, false, true, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, false, true, true, true, true, false, false)),
        List(Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, true, true, false, true, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, true, true, false, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(true, true, false, false, true, true, true, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, false, true, true, true, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, true, true, true, false, true, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(true, true, true, false, true, true, true, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, true, true, true, false, true, false, false),
              Char(true, false, false, false, false, false, true, false),
              Char(false, true, false, false, true, true, true, false),
              Char(false, true, false, false, true, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(true, false, false, true, true, true, true, false),
              Char(true, true, false, true, true, false, true, false),
              Char(true, true, false, false, true, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, true, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, true, true, true, false, true, false, false),
              Char(false, true, false, false, false, false, true, false),
              Char(true, false, false, true, true, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(true, false, true, true, true, false, true, false),
              Char(false, false, false, true, false, true, false, false)) ++
          (decimal(size_list[block](filter[block](((a : block) =>
            equal_block(ReadBit(), a)),
           program(cs)))) ++
            List(Char(true, false, false, true, false, true, false, false)))) ++
    (flag_lines(zero_nat(), cs) ++
      (List(List(Char(false, false, false, false, false, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(false, false, false, true, false, true, false, false),
                  Char(true, true, false, false, true, true, true, false),
                  Char(true, false, true, false, false, true, true, false),
                  Char(false, false, true, true, false, true, true, false),
                  Char(true, false, true, false, false, true, true, false),
                  Char(true, true, false, false, false, true, true, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(false, false, false, true, false, true, false, false),
                  Char(false, true, true, false, false, true, true, false),
                  Char(true, false, false, false, false, true, true, false),
                  Char(true, true, false, false, false, true, true, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(true, true, false, false, true, true, true, false),
                  Char(true, false, false, true, false, true, false, false),
                  Char(false, false, true, true, false, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(false, false, false, false, true, true, true, false),
                  Char(false, true, false, false, true, true, true, false),
                  Char(true, false, true, false, false, true, true, false),
                  Char(false, true, true, false, true, true, true, false),
                  Char(true, false, false, true, false, true, true, false),
                  Char(true, true, true, true, false, true, true, false),
                  Char(true, false, true, false, true, true, true, false),
                  Char(true, true, false, false, true, true, true, false),
                  Char(false, false, true, true, false, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(true, false, false, true, false, true, true, false),
                  Char(false, true, true, true, false, true, true, false),
                  Char(false, false, false, false, true, true, true, false),
                  Char(true, false, true, false, true, true, true, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(true, false, false, true, false, true, false, false),
                  Char(false, false, false, false, false, true, false, false),
                  Char(true, false, true, true, false, true, true, false),
                  Char(true, false, false, false, false, true, true, false),
                  Char(false, false, true, false, true, true, true, false),
                  Char(true, true, false, false, false, true, true, false),
                  Char(false, false, false, true, false, true, true, false))) ++
        action_lines(zero_nat(), cs, d)))

def lower[A, B, C, D](x0 : List[instruction[A, B, C, D]]) : List[row[A, B, C]] =
  x0 match {
  case Nil => Nil
  case Expect(s, gs, a, b) :: rs => lower[A, B, C, D](rs)
  case Handle(s, ts, a, b) :: rs =>
    Branch[A, B, C](s, ts, a) ::
      (b match {
         case None => lower[A, B, C, D](rs)
         case Some(alt) => Branch[A, B, C](s, Nil, alt) :: lower[A, B, C, D](rs)
       })
}

def dropWhile[A](p : A => Boolean, x1 : List[A]) : List[A] = (p, x1) match {
  case (p, Nil) => Nil
  case (p, x :: xs) =>
    (p(x) match { case true => dropWhile[A](p, xs) case false => x :: xs })
}

def units(x : List[CodeUnit]) : List[CodeUnit] =
  {
    val ds =
      dropWhile[CodeUnit](((a : CodeUnit) =>
                            equal_chara(Char(false, false, false, false, true,
      true, false, false),
 a)),
                           filter[CodeUnit](((c : CodeUnit) =>
      ! (equal_chara(c, Char(false, true, true, true, false, true, false,
                              false)))),
     x)) : (List[CodeUnit]);
    (nulla[CodeUnit](ds) match {
      case true => List(Char(false, false, false, false, true, true, false,
                              false))
      case false => ds })
  }

def is_none[A](x0 : Option[A]) : Boolean = x0 match {
  case None => true
  case Some(x) => false
}

def of_bool[A : zero_neq_one](x0 : Boolean) : A = x0 match {
  case false => zero[A]
  case true => one[A]
}

def integer_of_char(x0 : CodeUnit) : BigInt = x0 match {
  case Char(b0, b1, b2, b3, b4, b5, b6, b7) =>
    ((((((of_bool[BigInt](b7) * BigInt(2) + of_bool[BigInt](b6)) * BigInt(2) +
          of_bool[BigInt](b5)) *
          BigInt(2) +
         of_bool[BigInt](b4)) *
         BigInt(2) +
        of_bool[BigInt](b3)) *
        BigInt(2) +
       of_bool[BigInt](b2)) *
       BigInt(2) +
      of_bool[BigInt](b1)) *
      BigInt(2) +
      of_bool[BigInt](b0)
}

def implode(cs : List[CodeUnit]) : String =
  Str_Literal.literalOfAsciis(map[CodeUnit,
                                   BigInt](((a : CodeUnit) =>
     integer_of_char(a)),
    cs))

def guards(x0 : List[condition[(expr,
                                 (List[CodeUnit],
                                   expr))]]) : List[List[CodeUnit]]
  =
  x0 match {
  case Nil => Nil
  case List(t) =>
    List(scala_test(t) ++
           List(Char(false, false, false, false, false, true, false, false),
                 Char(true, false, true, true, true, true, false, false),
                 Char(false, true, true, true, true, true, false, false)))
  case t :: u :: ts =>
    scala_test(t) ++
      List(Char(false, false, false, false, false, true, false, false),
            Char(false, true, true, false, false, true, false, false),
            Char(false, true, true, false, false, true, false, false)) ::
      guards(u :: ts)
}

def lookup[A : equal, B](xa0 : List[(A, B)], x : A, d : B) : B = (xa0, x, d)
  match {
  case (Nil, x, d) => d
  case ((y, v) :: rest, x, d) =>
    (eq[A](x, y) match { case true => v case false => lookup[A, B](rest, x, d)
      })
}

def map_option[A, B](f : A => B, x1 : Option[A]) : Option[B] = (f, x1) match {
  case (f, None) => None
  case (f, Some(x2)) => Some[B](f(x2))
}

def kind_of(env : List[(List[CodeUnit], (expr, (List[CodeUnit], Boolean)))],
             x1 : operand) : Option[(List[CodeUnit], Boolean)]
  =
  (env, x1) match {
  case (env, Word(x)) =>
    map_option[(expr, (List[CodeUnit], Boolean)),
                (List[CodeUnit],
                  Boolean)](((a : (expr, (List[CodeUnit], Boolean))) =>
                              snd[expr, (List[CodeUnit], Boolean)](a)),
                             map_of[List[CodeUnit],
                                     (expr, (List[CodeUnit], Boolean))](env, x))
  case (env, Sequence(uu)) => None
}

def read_arg(env : List[(List[CodeUnit], (expr, (List[CodeUnit], Boolean)))],
              x1 : (List[CodeUnit], Boolean), x2 : operand) : expr
  =
  (env, x1, x2) match {
  case (env, (ty, opt), Sequence(xs)) =>
    Items(List(Char(true, false, false, true, false, false, true, false),
                Char(false, false, true, false, true, true, true, false),
                Char(true, false, true, false, false, true, true, false),
                Char(true, false, true, true, false, true, true, false),
                Char(true, true, true, true, true, false, true, false)) ++
            ty,
           opt, xs)
  case (env, (ty, opt), Word(x)) =>
    (map_of[List[CodeUnit], (expr, (List[CodeUnit], Boolean))](env, x) match {
       case None =>
         (member[List[CodeUnit]](List(List(Char(false, false, false, false,
         true, true, false, false)),
                                       List(Char(true, false, false, false,
          true, true, false, false)),
                                       List(Char(false, true, false, false,
          true, true, false, false)),
                                       List(Char(true, true, false, false, true,
          true, false, false)),
                                       List(Char(false, false, true, false,
          true, true, false, false)),
                                       List(Char(true, false, true, false, true,
          true, false, false)),
                                       List(Char(false, true, true, false, true,
          true, false, false)),
                                       List(Char(true, true, true, false, true,
          true, false, false)),
                                       List(Char(false, false, false, true,
          true, true, false, false)),
                                       List(Char(true, false, false, true, true,
          true, false, false))),
                                  take[CodeUnit](one_nat, x)) match {
           case true => Numeric(units(x)) case false => Member(ty, x) })
       case Some(a) => fst[expr, (List[CodeUnit], Boolean)](a)
     })
}

def the[A](x0 : Option[A]) : A = x0 match {
  case Some(x) => x
  case None =>
    { sys.error("Missing binding in resolved program");
      (((_ : Unit) => the[A](None))).apply(()) }
}

def read_guard(env : List[(List[CodeUnit], (expr, (List[CodeUnit], Boolean)))],
                x1 : (operand,
                       (List[CodeUnit],
                         operand))) : (expr, (List[CodeUnit], expr))
  =
  (env, x1) match {
  case (env, (a, (cmp, b))) =>
    {
      val ty =
        (kind_of(env, a) match {
           case None => the[(List[CodeUnit], Boolean)](kind_of(env, b))
           case Some(t) => t
         }) : ((List[CodeUnit], Boolean));
      (read_arg(env, ty, a), (cmp, read_arg(env, ty, b)))
    }
}

def read_rhs(env : List[(List[CodeUnit], (expr, (List[CodeUnit], Boolean)))],
              ty : (List[CodeUnit], Boolean), x2 : rhs) : expr
  =
  (env, ty, x2) match {
  case (env, ty, Value(x)) => read_arg(env, ty, x)
  case (env, ty, Arithmetic(a, opn, b)) =>
    Calculate(read_arg(env, ty, a), opn, read_arg(env, ty, b))
  case (env, ty, Conditional(c, x, y)) =>
    {
      val (a, (cmp, b)) = read_guard(env, c) : ((expr, (List[CodeUnit], expr)));
      Choose(a, cmp, b, read_arg(env, ty, x), read_arg(env, ty, y))
    }
}

def read_output(fields : List[(List[CodeUnit],
                                List[(List[CodeUnit],
                                       (List[CodeUnit],
 (List[CodeUnit], Boolean)))])],
                 env : List[(List[CodeUnit],
                              (expr, (List[CodeUnit], Boolean)))],
                 x2 : (List[CodeUnit],
                        List[(List[CodeUnit],
                               Option[rhs])])) : (List[CodeUnit], List[expr])
  =
  (fields, env, x2) match {
  case (fields, env, (name, args)) =>
    (tag.apply(name),
      map[(List[CodeUnit], (List[CodeUnit], (List[CodeUnit], Boolean))),
           expr](((a : (List[CodeUnit],
                         (List[CodeUnit], (List[CodeUnit], Boolean))))
                    =>
                   {
                     val (x, (_, (ty, opt))) =
                       a : ((List[CodeUnit],
                             (List[CodeUnit], (List[CodeUnit], Boolean))));
                     read_rhs(env, (ty, opt),
                               (lookup[List[CodeUnit],
Option[rhs]](args, x, None)
                                  match {
                                  case None => Value(Word(x))
                                  case Some(e) => e
                                }))
                   }),
                  lookup[List[CodeUnit],
                          List[(List[CodeUnit],
                                 (List[CodeUnit],
                                   (List[CodeUnit],
                                     Boolean)))]](fields, name, Nil)))
}

def read_answer(states : List[(List[CodeUnit],
                                List[(List[CodeUnit],
                                       (List[CodeUnit],
 (List[CodeUnit], Boolean)))])],
                 sinks : List[(List[CodeUnit],
                                List[(List[CodeUnit],
                                       (List[CodeUnit],
 (List[CodeUnit], Boolean)))])],
                 env : List[(List[CodeUnit],
                              (expr, (List[CodeUnit], Boolean)))],
                 x3 : answer) : result
  =
  (states, sinks, env, x3) match {
  case (states, sinks, env, Deny(code)) => Reject(code)
  case (states, sinks, env, Move(s, rs)) =>
    Commit(read_output(states, env, s),
            map[(List[CodeUnit], List[(List[CodeUnit], Option[rhs])]),
                 (List[CodeUnit],
                   List[expr])](((a : (List[CodeUnit],
List[(List[CodeUnit], Option[rhs])]))
                                   =>
                                  read_output(sinks, env, a)),
                                 rs))
}

def read_field(env : List[(List[CodeUnit], (expr, (List[CodeUnit], Boolean)))],
                x : List[CodeUnit]) : expr
  =
  fst[expr,
       (List[CodeUnit],
         Boolean)](the[(expr,
                         (List[CodeUnit],
                           Boolean))](map_of[List[CodeUnit],
      (expr, (List[CodeUnit], Boolean))](env, x)))

def read_choices(states : List[(List[CodeUnit],
                                 List[(List[CodeUnit],
(List[CodeUnit], (List[CodeUnit], Boolean)))])],
                  sinks : List[(List[CodeUnit],
                                 List[(List[CodeUnit],
(List[CodeUnit], (List[CodeUnit], Boolean)))])],
                  env : List[(List[CodeUnit],
                               (expr, (List[CodeUnit], Boolean)))],
                  r : (Option[(List[CodeUnit], Boolean)],
                        (List[CodeUnit], Boolean)),
                  pre : List[condition[(expr, (List[CodeUnit], expr))]],
                  x5 : answers) : List[instruction[(Option[(List[CodeUnit],
                     Boolean)],
             (List[CodeUnit], Boolean)),
            condition[(expr, (List[CodeUnit], expr))], result,
            (expr, (List[CodeUnit], expr))]]
  =
  (states, sinks, env, r, pre, x5) match {
  case (states, sinks, env, r, pre, Direct(a)) =>
    List(Handle[(Option[(List[CodeUnit], Boolean)], (List[CodeUnit], Boolean)),
                 condition[(expr, (List[CodeUnit], expr))], result,
                 (expr,
                   (List[CodeUnit],
                     expr))](r, pre, read_answer(states, sinks, env, a), None))
  case (states, sinks, env, r, pre, Conditions(arms, other)) =>
    maps[(List[(operand, (List[CodeUnit], operand))], answer),
          instruction[(Option[(List[CodeUnit], Boolean)],
                        (List[CodeUnit], Boolean)),
                       condition[(expr, (List[CodeUnit], expr))], result,
                       (expr,
                         (List[CodeUnit],
                           expr))]](((a : (List[(operand,
          (List[CodeUnit], operand))],
    answer))
                                       =>
                                      {
val (gs, aa) = a : ((List[(operand, (List[CodeUnit], operand))], answer))
val tests =
  map[(operand, (List[CodeUnit], operand)),
       (expr,
         (List[CodeUnit],
           expr))](((ab : (operand, (List[CodeUnit], operand))) =>
                     read_guard(env, ab)),
                    gs) : (List[(expr, (List[CodeUnit], expr))]);
Handle[(Option[(List[CodeUnit], Boolean)], (List[CodeUnit], Boolean)),
        condition[(expr, (List[CodeUnit], expr))], result,
        (expr,
          (List[CodeUnit],
            expr))](r, pre ++
                         map[(expr, (List[CodeUnit], expr)),
                              condition[(expr,
  (List[CodeUnit],
    expr))]](((ab : (expr, (List[CodeUnit], expr))) =>
               Guard[(expr, (List[CodeUnit], expr))](ab)),
              tests),
                     read_answer(states, sinks, env, aa), None) ::
  (other match {
     case None => Nil
     case Some(b) =>
       List(Handle[(Option[(List[CodeUnit], Boolean)],
                     (List[CodeUnit], Boolean)),
                    condition[(expr, (List[CodeUnit], expr))], result,
                    (expr,
                      (List[CodeUnit],
                        expr))](r, pre ++
                                     List(Unless[(expr,
           (List[CodeUnit], expr))](tests)),
                                 read_answer(states, sinks, env, b), None))
   })
                                      }),
                                     arms)
  case (states, sinks, env, r, pre, Cases(x, args, ty, arms)) =>
    {
      val arg =
        (nulla[List[CodeUnit]](args) match { case true => read_field(env, x)
          case false => Invoke(x, map[List[CodeUnit],
                                       expr](((a : List[CodeUnit]) =>
       read_field(env, a)),
      args))
          }) : expr;
      maps[(List[List[CodeUnit]], answer),
            instruction[(Option[(List[CodeUnit], Boolean)],
                          (List[CodeUnit], Boolean)),
                         condition[(expr, (List[CodeUnit], expr))], result,
                         (expr,
                           (List[CodeUnit],
                             expr))]](((a : (List[List[CodeUnit]], answer)) =>
{
  val (labels, aa) = a : ((List[List[CodeUnit]], answer));
  map[List[CodeUnit],
       instruction[(Option[(List[CodeUnit], Boolean)],
                     (List[CodeUnit], Boolean)),
                    condition[(expr, (List[CodeUnit], expr))], result,
                    (expr,
                      (List[CodeUnit],
                        expr))]](((v : List[CodeUnit]) =>
                                   Handle[(Option[(List[CodeUnit], Boolean)],
    (List[CodeUnit], Boolean)),
   condition[(expr, (List[CodeUnit], expr))], result,
   (expr,
     (List[CodeUnit],
       expr))](r, pre ++
                    List(Guard[(expr,
                                 (List[CodeUnit],
                                   expr))]((arg,
     (List(Char(true, false, true, true, true, true, false, false),
            Char(true, false, true, true, true, true, false, false)),
       Member(ty, v))))),
                read_answer(states, sinks, env, aa), None)),
                                  labels)
}),
                                       arms)
    }
}

def bind_fields(fields : List[(List[CodeUnit],
                                List[(List[CodeUnit],
                                       (List[CodeUnit],
 (List[CodeUnit], Boolean)))])],
                 saved : Boolean,
                 x2 : (List[CodeUnit],
                        List[(List[CodeUnit],
                               Option[List[CodeUnit]])])) : List[(List[CodeUnit],
                           (expr, (List[CodeUnit], Boolean)))]
  =
  (fields, saved, x2) match {
  case (fields, saved, (name, args)) =>
    map[(List[CodeUnit], (List[CodeUnit], (List[CodeUnit], Boolean))),
         (List[CodeUnit],
           (expr,
             (List[CodeUnit],
               Boolean)))](((a : (List[CodeUnit],
                                   (List[CodeUnit], (List[CodeUnit], Boolean))))
                              =>
                             {
                               val (x, (y, (ty, opt))) =
                                 a : ((List[CodeUnit],
                                       (List[CodeUnit],
 (List[CodeUnit], Boolean))));
                               ((lookup[List[CodeUnit],
 Option[List[CodeUnit]]](args, x, None)
                                   match {
                                   case None => x
                                   case Some(z) => z
                                 }),
                                 (Ref(saved, y), (ty, opt)))
                             }),
                            lookup[List[CodeUnit],
                                    List[(List[CodeUnit],
   (List[CodeUnit], (List[CodeUnit], Boolean)))]](fields, name, Nil))
}

def variant_of(fields : List[(List[CodeUnit],
                               List[(List[CodeUnit],
                                      (List[CodeUnit],
(List[CodeUnit], Boolean)))])],
                x1 : (List[CodeUnit],
                       List[(List[CodeUnit],
                              Option[List[CodeUnit]])])) : (List[CodeUnit],
                     Boolean)
  =
  (fields, x1) match {
  case (fields, (name, args)) =>
    (tag.apply(name),
      ! (nulla[(List[CodeUnit],
                 (List[CodeUnit],
                   (List[CodeUnit],
                     Boolean)))](lookup[List[CodeUnit],
 List[(List[CodeUnit],
        (List[CodeUnit], (List[CodeUnit], Boolean)))]](fields, name, Nil))))
}

def read_rule(states : List[(List[CodeUnit],
                              List[(List[CodeUnit],
                                     (List[CodeUnit],
                                       (List[CodeUnit], Boolean)))])],
               events : List[(List[CodeUnit],
                               List[(List[CodeUnit],
                                      (List[CodeUnit],
(List[CodeUnit], Boolean)))])],
               sinks : List[(List[CodeUnit],
                              List[(List[CodeUnit],
                                     (List[CodeUnit],
                                       (List[CodeUnit], Boolean)))])],
               fallback : List[CodeUnit],
               saved : Option[(List[CodeUnit],
                                List[(List[CodeUnit],
                                       Option[List[CodeUnit]])])],
               x5 : statement) : List[instruction[(Option[(List[CodeUnit],
                    Boolean)],
            (List[CodeUnit], Boolean)),
           condition[(expr, (List[CodeUnit], expr))], result,
           (expr, (List[CodeUnit], expr))]]
  =
  (states, events, sinks, fallback, saved, x5) match {
  case (states, events, sinks, fallback, saved, Rule(assertion, e, gs, a, b)) =>
    {
      val env =
        (saved match {
           case None => Nil
           case Some(aa) => bind_fields(states, true, aa)
         }) ++
          bind_fields(events, false,
                       e) : (List[(List[CodeUnit],
                                    (expr, (List[CodeUnit], Boolean)))])
      val r =
        (map_option[(List[CodeUnit],
                      List[(List[CodeUnit], Option[List[CodeUnit]])]),
                     (List[CodeUnit],
                       Boolean)](((aa : (List[CodeUnit],
  List[(List[CodeUnit], Option[List[CodeUnit]])]))
                                    =>
                                   variant_of(states, aa)),
                                  saved),
          variant_of(events,
                      e)) : ((Option[(List[CodeUnit], Boolean)],
                              (List[CodeUnit], Boolean)))
      val tests =
        map[(operand, (List[CodeUnit], operand)),
             (expr,
               (List[CodeUnit],
                 expr))](((aa : (operand, (List[CodeUnit], operand))) =>
                           read_guard(env, aa)),
                          gs) : (List[(expr, (List[CodeUnit], expr))])
      val action = read_answer(states, sinks, env, a) : result
      val other =
        map_option[answer,
                    result](((aa : answer) =>
                              read_answer(states, sinks, env, aa)),
                             b) : Option[result];
      List((assertion &&
              ! (is_none[(List[CodeUnit],
                           List[(List[CodeUnit],
                                  Option[List[CodeUnit]])])](saved)) match {
             case true => Expect[(Option[(List[CodeUnit], Boolean)],
                                   (List[CodeUnit], Boolean)),
                                  (expr, (List[CodeUnit], expr)), result,
                                  condition[(expr,
      (List[CodeUnit], expr))]](r, tests, action, other)
             case false => Handle[(Option[(List[CodeUnit], Boolean)],
                                    (List[CodeUnit], Boolean)),
                                   condition[(expr, (List[CodeUnit], expr))],
                                   result,
                                   (expr,
                                     (List[CodeUnit],
                                       expr))](r,
        map[(expr, (List[CodeUnit], expr)),
             condition[(expr,
                         (List[CodeUnit],
                           expr))]](((aa : (expr, (List[CodeUnit], expr))) =>
                                      Guard[(expr,
      (List[CodeUnit], expr))](aa)),
                                     tests),
        action, other)
             }))
    }
  case (states, events, sinks, fallback, saved,
         Group(e, fields, wrong, gs, denied, arms))
    => {
         val previous =
           bind_fields(states, true,
                        the[(List[CodeUnit],
                              List[(List[CodeUnit],
                                     Option[List[CodeUnit]])])](saved)) : (List[(List[CodeUnit],
  (expr, (List[CodeUnit], Boolean)))])
         val incoming =
           bind_fields(events, false,
                        (fst[List[CodeUnit],
                              List[(List[CodeUnit],
                                     Option[List[CodeUnit]])]](e),
                          snd[List[CodeUnit],
                               List[(List[CodeUnit],
                                      Option[List[CodeUnit]])]](e) ++
                            map[List[CodeUnit],
                                 (List[CodeUnit],
                                   Option[List[CodeUnit]])](((x : List[CodeUnit])
                       =>
                      (x, Some[List[CodeUnit]](List(Char(false, false, false,
                  false, true, true, true, false),
             Char(true, false, false, false, false, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(false, true, false, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, true, true, true, true, false, true, false)) ++
         x))),
                     fields))) : (List[(List[CodeUnit],
 (expr, (List[CodeUnit], Boolean)))])
         val env =
           previous ++
             incoming : (List[(List[CodeUnit],
                                (expr, (List[CodeUnit], Boolean)))])
         val same =
           map[List[CodeUnit],
                (expr,
                  (List[CodeUnit],
                    expr))](((x : List[CodeUnit]) =>
                              (read_field(incoming,
   List(Char(false, false, false, false, true, true, true, false),
         Char(true, false, false, false, false, true, true, false),
         Char(true, false, false, true, false, true, true, false),
         Char(false, true, false, false, true, true, true, false),
         Char(true, false, true, false, false, true, true, false),
         Char(false, false, true, false, false, true, true, false),
         Char(true, true, true, true, true, false, true, false)) ++
     x),
                                (List(Char(true, false, true, true, true, true,
    false, false),
                                       Char(true, false, true, true, true, true,
     false, false)),
                                  read_field(previous, x)))),
                             fields) : (List[(expr, (List[CodeUnit], expr))])
         val tests =
           map[(operand, (List[CodeUnit], operand)),
                (expr,
                  (List[CodeUnit],
                    expr))](((a : (operand, (List[CodeUnit], operand))) =>
                              read_guard(env, a)),
                             gs) : (List[(expr, (List[CodeUnit], expr))])
         val r =
           (map_option[(List[CodeUnit],
                         List[(List[CodeUnit], Option[List[CodeUnit]])]),
                        (List[CodeUnit],
                          Boolean)](((a : (List[CodeUnit],
    List[(List[CodeUnit], Option[List[CodeUnit]])]))
                                       =>
                                      variant_of(states, a)),
                                     saved),
             variant_of(events,
                         e)) : ((Option[(List[CodeUnit], Boolean)],
                                 (List[CodeUnit], Boolean)));
         (nulla[List[CodeUnit]](fields) match { case true => Nil
           case false => List(Handle[(Option[(List[CodeUnit], Boolean)],
                                       (List[CodeUnit], Boolean)),
                                      condition[(expr, (List[CodeUnit], expr))],
                                      result,
                                      (expr,
(List[CodeUnit],
  expr))](r, List(Unless[(expr, (List[CodeUnit], expr))](same)),
           Reject((wrong match {
                     case None => fallback
                     case Some(code) => code
                   })),
           None))
           }) ++
           ((denied match {
               case None => Nil
               case Some(code) =>
                 List(Handle[(Option[(List[CodeUnit], Boolean)],
                               (List[CodeUnit], Boolean)),
                              condition[(expr, (List[CodeUnit], expr))], result,
                              (expr,
                                (List[CodeUnit],
                                  expr))](r,
   map[(expr, (List[CodeUnit], expr)),
        condition[(expr,
                    (List[CodeUnit],
                      expr))]](((a : (expr, (List[CodeUnit], expr))) =>
                                 Guard[(expr, (List[CodeUnit], expr))](a)),
                                same) ++
     List(Unless[(expr, (List[CodeUnit], expr))](tests)),
   Reject(code), None))
             }) ++
             read_choices(states, sinks, env, r,
                           map[(expr, (List[CodeUnit], expr)),
                                condition[(expr,
    (List[CodeUnit],
      expr))]](((a : (expr, (List[CodeUnit], expr))) =>
                 Guard[(expr, (List[CodeUnit], expr))](a)),
                same ++ tests),
                           arms))
       }
}

def list_all[A](p : A => Boolean, x1 : List[A]) : Boolean = (p, x1) match {
  case (p, Nil) => true
  case (p, x :: xs) => p(x) && list_all[A](p, xs)
}

def conditions[A](positive : List[A], negative : List[A]) : List[condition[A]] =
  map[A, condition[A]](((a : A) => Guard[A](a)), positive) ++
    (nulla[A](negative) match { case true => Nil
      case false => List(Unless[A](negative)) })

def equal_result(x0 : result, x1 : result) : Boolean = (x0, x1) match {
  case (Reject(x1), Commit(x21, x22)) => false
  case (Commit(x21, x22), Reject(x1)) => false
  case (Commit(x21, x22), Commit(y21, y22)) =>
    equal_proda[List[CodeUnit], List[expr]](x21, y21) &&
      equal_lista[(List[CodeUnit], List[expr])](x22, y22)
  case (Reject(x1), Reject(y1)) => equal_lista[CodeUnit](x1, y1)
}

def failure_facts(x0 : List[condition[(expr,
(List[CodeUnit], expr))]]) : List[(Boolean, (expr, (List[CodeUnit], expr)))]
  =
  x0 match {
  case List(Guard(g)) => List((false, g))
  case List(Unless(gs)) =>
    map[(expr, (List[CodeUnit], expr)),
         (Boolean,
           (expr,
             (List[CodeUnit],
               expr)))](((a : (expr, (List[CodeUnit], expr))) => (true, a)), gs)
  case Nil => Nil
  case Unless(vb) :: v :: vc => Nil
  case v :: vb :: vc => Nil
}

def known_value(x0 : List[(Boolean, (expr, (List[CodeUnit], expr)))],
                 a : expr) : expr
  =
  (x0, a) match {
  case (Nil, a) => a
  case ((sign, (x, (opn, y))) :: fs, a) =>
    (sign &&
       (equal_lista[CodeUnit](opn, List(Char(true, false, true, true, true,
      true, false, false),
 Char(true, false, true, true, true, true, false, false))) &&
         equal_expra(x, a)) match {
      case true => y case false => known_value(fs, a) })
}

def different(uu : expr, uv : expr) : Boolean = (uu, uv) match {
  case (Member(t, a), Member(u, b)) =>
    equal_lista[CodeUnit](t, u) && ! (equal_lista[CodeUnit](a, b))
  case (Ref(v, va), uv) => false
  case (Numeric(v), uv) => false
  case (Items(v, va, vb), uv) => false
  case (Calculate(v, va, vb), uv) => false
  case (Choose(v, va, vb, vc, vd), uv) => false
  case (Invoke(v, va), uv) => false
  case (uu, Ref(v, va)) => false
  case (uu, Numeric(v)) => false
  case (uu, Items(v, va, vb)) => false
  case (uu, Calculate(v, va, vb)) => false
  case (uu, Choose(v, va, vb, vc, vd)) => false
  case (uu, Invoke(v, va)) => false
}

def reversed(x0 : relation3) : relation3 = x0 match {
  case Below() => Above()
  case EqualTo() => EqualTo()
  case Above() => Below()
}

def equal_relation3(x0 : relation3, x1 : relation3) : Boolean = (x0, x1) match {
  case (EqualTo(), Above()) => false
  case (Above(), EqualTo()) => false
  case (Below(), Above()) => false
  case (Above(), Below()) => false
  case (Below(), EqualTo()) => false
  case (EqualTo(), Below()) => false
  case (Above(), Above()) => true
  case (EqualTo(), EqualTo()) => true
  case (Below(), Below()) => true
}

def accepts(opn : List[CodeUnit], c : relation3) : Boolean =
  (equal_lista[CodeUnit](opn, List(Char(true, false, true, true, true, true,
 false, false),
                                    Char(true, false, true, true, true, true,
  false, false))) match {
    case true => equal_relation3(c, EqualTo())
    case false => (equal_lista[CodeUnit](opn,
  List(Char(true, false, false, false, false, true, false, false),
        Char(true, false, true, true, true, true, false, false))) match {
                    case true => ! (equal_relation3(c, EqualTo()))
                    case false => (equal_lista[CodeUnit](opn,
                  List(Char(false, false, true, true, true, true, false,
                             false))) match {
                                    case true => equal_relation3(c, Below())
                                    case false => (equal_lista[CodeUnit](opn,
                                  List(Char(false, false, true, true, true,
     true, false, false),
Char(true, false, true, true, true, true, false, false))) match {
            case true => ! (equal_relation3(c, Above()))
            case false => (equal_lista[CodeUnit](opn,
          List(Char(false, true, true, true, true, true, false, false))) match {
                            case true => equal_relation3(c, Above())
                            case false => equal_lista[CodeUnit](opn,
                         List(Char(false, true, true, true, true, true, false,
                                    false),
                               Char(true, false, true, true, true, true, false,
                                     false))) &&
    ! (equal_relation3(c, Below()))
                            })
            })
                                    })
                    })
    })

def entails(x0 : (Boolean, (expr, (List[CodeUnit], expr))), goal : Boolean,
             x2 : (expr, (List[CodeUnit], expr))) : Boolean
  =
  (x0, goal, x2) match {
  case ((sign, (x, (opn, y))), goal, (a, (cmp, b))) =>
    (equal_expra(x, a) && equal_expra(y, b) match {
      case true => list_all[relation3](((c : relation3) =>
 (equal_boola(accepts(opn, c), sign) match {
   case true => equal_boola(accepts(cmp, c), goal) case false => true })),
List(Below(), EqualTo(), Above()))
      case false => equal_expra(x, b) &&
                      (equal_expra(y, a) &&
                        list_all[relation3](((c : relation3) =>
      (equal_boola(accepts(opn, c), sign) match {
        case true => equal_boola(accepts(cmp, reversed(c)), goal)
        case false => true })),
     List(Below(), EqualTo(), Above())))
      })
}

def derived(fs : List[(Boolean, (expr, (List[CodeUnit], expr)))],
             goal : Boolean, x2 : (expr, (List[CodeUnit], expr))) : Boolean
  =
  (fs, goal, x2) match {
  case (fs, goal, (a, (cmp, b))) =>
    list_ex[(Boolean,
              (expr,
                (List[CodeUnit],
                  expr)))](((f : (Boolean, (expr, (List[CodeUnit], expr)))) =>
                             entails(f, goal, (a, (cmp, b)))),
                            fs) ||
      different(known_value(fs, a), known_value(fs, b)) &&
        (equal_boola(accepts(cmp, Below()), goal) &&
          equal_boola(accepts(cmp, Above()), goal))
}

def forced(fs : List[(Boolean, (expr, (List[CodeUnit], expr)))], goal : Boolean,
            x2 : condition[(expr, (List[CodeUnit], expr))]) : Boolean
  =
  (fs, goal, x2) match {
  case (fs, goal, Guard(g)) => derived(fs, goal, g)
  case (fs, goal, Unless(gs)) =>
    (goal match {
      case true => list_ex[(expr,
                             (List[CodeUnit],
                               expr))](((a : (expr, (List[CodeUnit], expr))) =>
 derived(fs, false, a)),
gs)
      case false => list_all[(expr,
                               (List[CodeUnit],
                                 expr))](((a : (expr, (List[CodeUnit], expr)))
    =>
   derived(fs, true, a)),
  gs)
      })
}

def agrees(x0 : List[row[(Option[(List[CodeUnit], Boolean)],
                           (List[CodeUnit], Boolean)),
                          condition[(expr, (List[CodeUnit], expr))], result]],
            r : (Option[(List[CodeUnit], Boolean)], (List[CodeUnit], Boolean)),
            fs : List[(Boolean, (expr, (List[CodeUnit], expr)))], want : result,
            d : result) : Boolean
  =
  (x0, r, fs, want, d) match {
  case (Nil, r, fs, want, d) => equal_result(want, d)
  case (Branch(s, ts, a) :: cs, r, fs, want, d) =>
    (! (equal_proda[Option[(List[CodeUnit], Boolean)],
                     (List[CodeUnit], Boolean)](r, s)) ||
       list_ex[condition[(expr,
                           (List[CodeUnit],
                             expr))]](((aa : condition[(expr,
                 (List[CodeUnit], expr))])
 =>
forced(fs, false, aa)),
                                       ts) match {
      case true => agrees(cs, r, fs, want, d)
      case false => equal_result(a, want) &&
                      {
                        val rest =
                          filter[condition[(expr,
     (List[CodeUnit],
       expr))]](((t : condition[(expr, (List[CodeUnit], expr))]) =>
                  ! (forced(fs, true, t))),
                 ts) : (List[condition[(expr, (List[CodeUnit], expr))]]);
                        nulla[condition[(expr,
  (List[CodeUnit], expr))]](rest) ||
                          agrees(cs, r, failure_facts(rest) ++ fs, want, d)
                      }
      })
}

def first_match[A, B,
                 C](matches : A => Boolean, p : B => Boolean,
                     x2 : List[row[A, B, C]]) : Option[C]
  =
  (matches, p, x2) match {
  case (matches, p, Nil) => None
  case (matches, p, Branch(s, ts, a) :: cs) =>
    (matches(s) && list_all[B](p, ts) match { case true => Some[C](a)
      case false => first_match[A, B, C](matches, p, cs) })
}

def guard_holds[A](p : A => Boolean, x1 : condition[A]) : Boolean = (p, x1)
  match {
  case (p, Guard(t)) => p(t)
  case (p, Unless(ts)) => ! (list_all[A](p, ts))
}

def eval_numeric(xa0 : operator, x : BigInt, y : BigInt) : BigInt = (xa0, x, y)
  match {
  case (Plus(), x, y) => x + y
  case (Minus(), x, y) => x - y
  case (Times(), x, y) => x * y
}

def nested_branch(header : List[CodeUnit],
                   body : List[List[CodeUnit]]) : List[List[CodeUnit]]
  =
  header :: body

def branch_lines(params : List[(List[CodeUnit],
                                 (List[CodeUnit],
                                   (List[CodeUnit], List[CodeUnit])))],
                  ty : List[CodeUnit], pad : List[CodeUnit],
                  x3 : policy_tree) : List[List[CodeUnit]]
  =
  (params, ty, pad, x3) match {
  case (params, ty, pad, Yield(v)) =>
    List(pad ++
           (ty ++
             (List(Char(false, true, true, true, false, true, false, false)) ++
               v)))
  case (params, ty, pad, Switch(x, arms)) =>
    {
      val (_, (arg, kind)) =
        the[(List[CodeUnit],
              (List[CodeUnit],
                List[CodeUnit]))](map_of[List[CodeUnit],
  (List[CodeUnit],
    (List[CodeUnit],
      List[CodeUnit]))](params,
                         x)) : ((List[CodeUnit],
                                 (List[CodeUnit], List[CodeUnit])));
      pad ++
        (arg ++
          List(Char(false, false, false, false, false, true, false, false),
                Char(true, false, true, true, false, true, true, false),
                Char(true, false, false, false, false, true, true, false),
                Char(false, false, true, false, true, true, true, false),
                Char(true, true, false, false, false, true, true, false),
                Char(false, false, false, true, false, true, true, false))) ::
        maps[(List[List[CodeUnit]], policy_tree),
              List[CodeUnit]](((a : (List[List[CodeUnit]], policy_tree)) =>
                                {
                                  val (labels, child) =
                                    a : ((List[List[CodeUnit]], policy_tree))
                                  val variants =
                                    map[List[CodeUnit],
 List[CodeUnit]](((l : List[CodeUnit]) =>
                   kind ++
                     (List(Char(false, true, true, true, false, true, false,
                                 false)) ++
                       l)),
                  labels) : (List[List[CodeUnit]])
                                  val header =
                                    pad ++
                                      (List(Char(false, false, false, false,
          false, true, false, false),
     Char(false, false, false, false, false, true, false, false),
     Char(true, true, false, false, false, true, true, false),
     Char(true, false, false, false, false, true, true, false),
     Char(true, true, false, false, true, true, true, false),
     Char(true, false, true, false, false, true, true, false),
     Char(false, false, false, false, false, true, false, false)) ++
(concat[CodeUnit](interpose[List[CodeUnit]](List(Char(false, false, false,
               false, false, true, false, false),
          Char(false, false, true, true, true, true, true, false),
          Char(false, false, false, false, false, true, false, false)),
     variants)) ++
  List(Char(false, false, false, false, false, true, false, false),
        Char(true, false, true, true, true, true, false, false),
        Char(false, true, true, true, true, true, false,
              false)))) : (List[CodeUnit]);
                                  (child match {
                                     case Yield(v) =>
                                       List(header ++
      (List(Char(false, false, false, false, false, true, false, false)) ++
        (ty ++
          (List(Char(false, true, true, true, false, true, false, false)) ++
            v))))
                                     case Switch(_, _) =>
                                       nested_branch(header,
              branch_lines(params, ty,
                            pad ++
                              List(Char(false, false, false, false, false, true,
 false, false),
                                    Char(false, false, false, false, false,
  true, false, false),
                                    Char(false, false, false, false, false,
  true, false, false),
                                    Char(false, false, false, false, false,
  true, false, false)),
                            child))
                                   })
                                }),
                               arms)
    }
}

def constructor_line(x0 : (List[CodeUnit],
                            List[(List[CodeUnit],
                                   (List[CodeUnit],
                                     (List[CodeUnit],
                                       Boolean)))])) : List[CodeUnit]
  =
  x0 match {
  case (name, fields) =>
    List(Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(false, false, false, false, false, true, false, false),
          Char(true, true, false, false, false, true, true, false),
          Char(true, false, false, false, false, true, true, false),
          Char(true, true, false, false, true, true, true, false),
          Char(true, false, true, false, false, true, true, false),
          Char(false, false, false, false, false, true, false, false)) ++
      call(tag.apply(name),
            map[(List[CodeUnit], (List[CodeUnit], (List[CodeUnit], Boolean))),
                 List[CodeUnit]](((a : (List[CodeUnit],
 (List[CodeUnit], (List[CodeUnit], Boolean))))
                                    =>
                                   {
                                     val (_, (x, (ty, _))) =
                                       a : ((List[CodeUnit],
     (List[CodeUnit], (List[CodeUnit], Boolean))));
                                     x ++ (List(Char(false, true, false, true,
              true, true, false, false),
         Char(false, false, false, false, false, true, false, false)) ++
    ty)
                                   }),
                                  fields))
}

def constructors(type_name : List[CodeUnit],
                  variants : List[(List[CodeUnit],
                                    List[(List[CodeUnit],
   (List[CodeUnit], (List[CodeUnit], Boolean)))])]) : List[List[CodeUnit]]
  =
  (nulla[(List[CodeUnit],
           List[(List[CodeUnit],
                  (List[CodeUnit],
                    (List[CodeUnit], Boolean)))])](variants) match {
    case true => List(List(Char(false, false, false, false, false, true, false,
                                 false),
                            Char(false, false, false, false, false, true, false,
                                  false),
                            Char(true, true, false, false, true, true, true,
                                  false),
                            Char(true, false, true, false, false, true, true,
                                  false),
                            Char(true, false, false, false, false, true, true,
                                  false),
                            Char(false, false, true, true, false, true, true,
                                  false),
                            Char(true, false, true, false, false, true, true,
                                  false),
                            Char(false, false, true, false, false, true, true,
                                  false),
                            Char(false, false, false, false, false, true, false,
                                  false),
                            Char(false, false, true, false, true, true, true,
                                  false),
                            Char(false, true, false, false, true, true, true,
                                  false),
                            Char(true, false, false, false, false, true, true,
                                  false),
                            Char(true, false, false, true, false, true, true,
                                  false),
                            Char(false, false, true, false, true, true, true,
                                  false),
                            Char(false, false, false, false, false, true, false,
                                  false)) ++
                        (type_name ++
                          List(Char(false, false, false, false, false, true,
                                     false, false),
                                Char(false, false, true, false, false, true,
                                      true, false),
                                Char(true, false, true, false, false, true,
                                      true, false),
                                Char(false, true, false, false, true, true,
                                      true, false),
                                Char(true, false, false, true, false, true,
                                      true, false),
                                Char(false, true, true, false, true, true, true,
                                      false),
                                Char(true, false, true, false, false, true,
                                      true, false),
                                Char(true, true, false, false, true, true, true,
                                      false),
                                Char(false, false, false, false, false, true,
                                      false, false),
                                Char(true, true, false, false, false, false,
                                      true, false),
                                Char(true, false, false, false, false, true,
                                      true, false),
                                Char(false, true, true, true, false, true, true,
                                      false),
                                Char(true, false, true, false, false, false,
                                      true, false),
                                Char(true, false, false, false, true, true,
                                      true, false),
                                Char(true, false, true, false, true, true, true,
                                      false),
                                Char(true, false, false, false, false, true,
                                      true, false),
                                Char(false, false, true, true, false, true,
                                      true, false))))
    case false => List(Char(false, false, false, false, false, true, false,
                             false),
                        Char(false, false, false, false, false, true, false,
                              false),
                        Char(true, false, true, false, false, true, true,
                              false),
                        Char(false, true, true, true, false, true, true, false),
                        Char(true, false, true, false, true, true, true, false),
                        Char(true, false, true, true, false, true, true, false),
                        Char(false, false, false, false, false, true, false,
                              false)) ++
                    (type_name ++
                      List(Char(false, false, false, false, false, true, false,
                                 false),
                            Char(false, false, true, false, false, true, true,
                                  false),
                            Char(true, false, true, false, false, true, true,
                                  false),
                            Char(false, true, false, false, true, true, true,
                                  false),
                            Char(true, false, false, true, false, true, true,
                                  false),
                            Char(false, true, true, false, true, true, true,
                                  false),
                            Char(true, false, true, false, false, true, true,
                                  false),
                            Char(true, true, false, false, true, true, true,
                                  false),
                            Char(false, false, false, false, false, true, false,
                                  false),
                            Char(true, true, false, false, false, false, true,
                                  false),
                            Char(true, false, false, false, false, true, true,
                                  false),
                            Char(false, true, true, true, false, true, true,
                                  false),
                            Char(true, false, true, false, false, false, true,
                                  false),
                            Char(true, false, false, false, true, true, true,
                                  false),
                            Char(true, false, true, false, true, true, true,
                                  false),
                            Char(true, false, false, false, false, true, true,
                                  false),
                            Char(false, false, true, true, false, true, true,
                                  false),
                            Char(false, true, false, true, true, true, false,
                                  false))) ::
                    map[(List[CodeUnit],
                          List[(List[CodeUnit],
                                 (List[CodeUnit], (List[CodeUnit], Boolean)))]),
                         List[CodeUnit]](((a : (List[CodeUnit],
         List[(List[CodeUnit], (List[CodeUnit], (List[CodeUnit], Boolean)))]))
    =>
   constructor_line(a)),
  variants)
    })

def obligation_of(every : Boolean) : obligation =
  (every match { case true => Eventual() case false => Safety() })

def render_branch(x0 : row[(Option[(List[CodeUnit], Boolean)],
                             (List[CodeUnit], Boolean)),
                            condition[(expr, (List[CodeUnit], expr))],
                            result]) : List[List[CodeUnit]]
  =
  x0 match {
  case Branch(s, ts, a) =>
    (guards(ts) match {
       case Nil =>
         List(scala_route(s) ++
                List(Char(false, false, false, false, false, true, false,
                           false),
                      Char(true, false, true, true, true, true, false, false),
                      Char(false, true, true, true, true, true, false, false)))
       case x :: xs =>
         scala_route(s) ::
           List(Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(true, false, false, true, false, true, true, false),
                 Char(false, true, true, false, false, true, true, false),
                 Char(false, false, false, false, false, true, false, false)) ++
             x ::
             map[List[CodeUnit],
                  List[CodeUnit]](((aa : List[CodeUnit]) =>
                                    List(Char(false, false, false, false, false,
       true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false),
  Char(false, false, false, false, false, true, false, false)) ++
                                      aa),
                                   xs)
     }) ++
      List(List(Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false)) ++
             scala_result(a))
}

def render_policy(x0 : (List[CodeUnit],
                         (List[(List[CodeUnit],
                                 (List[CodeUnit],
                                   (List[CodeUnit], List[CodeUnit])))],
                           (List[CodeUnit],
                             (List[CodeUnit],
                               (policy_tree,
                                 Boolean)))))) : List[List[CodeUnit]]
  =
  x0 match {
  case (n, (params, (t, (ty, (tree, used))))) =>
    (used match {
      case true => List(Char(false, false, false, false, false, true, false,
                              false),
                         Char(false, false, false, false, false, true, false,
                               false),
                         Char(false, false, false, false, true, true, true,
                               false),
                         Char(false, true, false, false, true, true, true,
                               false),
                         Char(true, false, false, true, false, true, true,
                               false),
                         Char(false, true, true, false, true, true, true,
                               false),
                         Char(true, false, false, false, false, true, true,
                               false),
                         Char(false, false, true, false, true, true, true,
                               false),
                         Char(true, false, true, false, false, true, true,
                               false),
                         Char(false, false, false, false, false, true, false,
                               false),
                         Char(false, false, true, false, false, true, true,
                               false),
                         Char(true, false, true, false, false, true, true,
                               false),
                         Char(false, true, true, false, false, true, true,
                               false),
                         Char(false, false, false, false, false, true, false,
                               false)) ++
                     (call(List(Char(false, false, false, false, true, true,
                                      true, false),
                                 Char(true, true, true, true, false, true, true,
                                       false),
                                 Char(false, false, true, true, false, true,
                                       true, false),
                                 Char(true, false, false, true, false, true,
                                       true, false),
                                 Char(true, true, false, false, false, true,
                                       true, false),
                                 Char(true, false, false, true, true, true,
                                       true, false),
                                 Char(true, true, true, true, true, false, true,
                                       false)) ++
                             n,
                            map[(List[CodeUnit],
                                  (List[CodeUnit],
                                    (List[CodeUnit], List[CodeUnit]))),
                                 List[CodeUnit]](((a : (List[CodeUnit],
                 (List[CodeUnit], (List[CodeUnit], List[CodeUnit]))))
            =>
           {
             val (_, (_, (x, k))) =
               a : ((List[CodeUnit],
                     (List[CodeUnit], (List[CodeUnit], List[CodeUnit]))));
             x ++ (List(Char(false, true, false, true, true, true, false,
                              false),
                         Char(false, false, false, false, false, true, false,
                               false)) ++
                    k)
           }),
          params)) ++
                       (List(Char(false, true, false, true, true, true, false,
                                   false),
                              Char(false, false, false, false, false, true,
                                    false, false)) ++
                         (ty ++
                           List(Char(false, false, false, false, false, true,
                                      false, false),
                                 Char(true, false, true, true, true, true,
                                       false, false))))) ::
                     branch_lines(params, ty,
                                   List(Char(false, false, false, false, false,
      true, false, false),
 Char(false, false, false, false, false, true, false, false),
 Char(false, false, false, false, false, true, false, false),
 Char(false, false, false, false, false, true, false, false)),
                                   tree)
      case false => Nil })
}

def resolve_rules(states : List[(List[CodeUnit],
                                  List[(List[CodeUnit],
 (List[CodeUnit], (List[CodeUnit], Boolean)))])],
                   events : List[(List[CodeUnit],
                                   List[(List[CodeUnit],
  (List[CodeUnit], (List[CodeUnit], Boolean)))])],
                   sinks : List[(List[CodeUnit],
                                  List[(List[CodeUnit],
 (List[CodeUnit], (List[CodeUnit], Boolean)))])],
                   x3 : (statement,
                          (List[(List[(List[CodeUnit],
List[(List[CodeUnit], Option[List[CodeUnit]])])],
                                  List[statement])],
                            List[CodeUnit]))) : List[instruction[(Option[(List[CodeUnit],
                                   Boolean)],
                           (List[CodeUnit], Boolean)),
                          condition[(expr, (List[CodeUnit], expr))], result,
                          (expr, (List[CodeUnit], expr))]]
  =
  (states, events, sinks, x3) match {
  case (states, events, sinks, (first, (blocks, d))) =>
    read_rule(states, events, sinks, d, None, first) ++
      maps[(List[(List[CodeUnit],
                   List[(List[CodeUnit], Option[List[CodeUnit]])])],
             List[statement]),
            instruction[(Option[(List[CodeUnit], Boolean)],
                          (List[CodeUnit], Boolean)),
                         condition[(expr, (List[CodeUnit], expr))], result,
                         (expr,
                           (List[CodeUnit],
                             expr))]](((a : (List[(List[CodeUnit],
            List[(List[CodeUnit], Option[List[CodeUnit]])])],
      List[statement]))
 =>
{
  val (ss, rs) =
    a : ((List[(List[CodeUnit],
                 List[(List[CodeUnit], Option[List[CodeUnit]])])],
          List[statement]));
  maps[(List[CodeUnit], List[(List[CodeUnit], Option[List[CodeUnit]])]),
        instruction[(Option[(List[CodeUnit], Boolean)],
                      (List[CodeUnit], Boolean)),
                     condition[(expr, (List[CodeUnit], expr))], result,
                     (expr,
                       (List[CodeUnit],
                         expr))]](((s : (List[CodeUnit],
  List[(List[CodeUnit], Option[List[CodeUnit]])]))
                                     =>
                                    maps[statement,
  instruction[(Option[(List[CodeUnit], Boolean)], (List[CodeUnit], Boolean)),
               condition[(expr, (List[CodeUnit], expr))], result,
               (expr,
                 (List[CodeUnit],
                   expr))]](((aa : statement) =>
                              read_rule(states, events, sinks, d,
 Some[(List[CodeUnit], List[(List[CodeUnit], Option[List[CodeUnit]])])](s),
 aa)),
                             rs)),
                                   ss)
}),
                                       blocks)
}

def bit_cut_integer(k : BigInt) : (BigInt, Boolean) =
  (k == BigInt(0) match { case true => (BigInt(0), false)
    case false => {
                    val (r, s) =
                      ((k: BigInt) => (l: BigInt) =>
                        l == 0 match { case true => (BigInt(0), k) case false => (k.abs /% l.abs) }).apply(k).apply(BigInt(2)) : ((BigInt,
           BigInt));
                    ((BigInt(0) < k match { case true => r
                       case false => (- r) - s }),
                      s == BigInt(1))
                  }
    })

def char_of_integer(k : BigInt) : CodeUnit =
  {
    val (q0, b0) = bit_cut_integer(k) : ((BigInt, Boolean))
    val (q1, b1) = bit_cut_integer(q0) : ((BigInt, Boolean))
    val (q2, b2) = bit_cut_integer(q1) : ((BigInt, Boolean))
    val (q3, b3) = bit_cut_integer(q2) : ((BigInt, Boolean))
    val (q4, b4) = bit_cut_integer(q3) : ((BigInt, Boolean))
    val (q5, b5) = bit_cut_integer(q4) : ((BigInt, Boolean))
    val (q6, b6) = bit_cut_integer(q5) : ((BigInt, Boolean))
    val (_, a) = bit_cut_integer(q6) : ((BigInt, Boolean));
    Char(b0, b1, b2, b3, b4, b5, b6, a)
  }

def explode(s : String) : List[CodeUnit] =
  map[BigInt,
       CodeUnit](((a : BigInt) => char_of_integer(a)),
                  Str_Literal.asciisOfLiteral(s))

def compile_bridge(rules : List[instruction[(Option[(List[CodeUnit], Boolean)],
      (List[CodeUnit], Boolean)),
     condition[(expr, (List[CodeUnit], expr))], result,
     (expr, (List[CodeUnit], expr))]],
                    reason : List[CodeUnit]) : List[List[CodeUnit]]
  =
  bridge(lower[(Option[(List[CodeUnit], Boolean)], (List[CodeUnit], Boolean)),
                condition[(expr, (List[CodeUnit], expr))], result,
                (expr, (List[CodeUnit], expr))](rules),
          Reject(reason))

def render_decision(cs : List[row[(Option[(List[CodeUnit], Boolean)],
                                    (List[CodeUnit], Boolean)),
                                   condition[(expr, (List[CodeUnit], expr))],
                                   result]],
                     fallback : List[CodeUnit]) : List[List[CodeUnit]]
  =
  List(List(Char(false, false, false, false, false, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, true, true, false, false, true, true, false),
             Char(false, false, false, false, false, true, false, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(true, true, false, false, false, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(false, false, true, false, false, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, false, false, true, false, true, false, false),
             Char(false, false, false, false, true, true, true, false),
             Char(false, true, false, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, true, true, false, true, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(true, true, true, true, false, true, true, false),
             Char(true, false, true, false, true, true, true, false),
             Char(true, true, false, false, true, true, true, false),
             Char(false, true, false, true, true, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, true, true, true, false, false, true, false),
             Char(false, false, false, false, true, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(true, true, true, true, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(true, true, false, true, true, false, true, false),
             Char(true, true, false, false, true, false, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, false, false, false, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(true, false, true, true, true, false, true, false),
             Char(false, false, true, true, false, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, false, false, true, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(false, false, false, false, true, true, true, false),
             Char(true, false, true, false, true, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(false, true, false, true, true, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, false, true, false, false, false, true, false),
             Char(false, true, true, false, true, true, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(false, false, true, false, true, true, true, false),
             Char(true, false, false, true, false, true, false, false),
             Char(false, true, false, true, true, true, false, false),
             Char(false, false, false, false, false, true, false, false),
             Char(false, false, true, false, false, false, true, false),
             Char(true, false, true, false, false, true, true, false),
             Char(true, true, false, false, false, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(true, true, false, false, true, true, true, false),
             Char(true, false, false, true, false, true, true, false),
             Char(true, true, true, true, false, true, true, false),
             Char(false, true, true, true, false, true, true, false),
             Char(false, false, false, false, false, true, false, false),
             Char(true, false, true, true, true, true, false, false)),
        List(Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(false, false, false, true, false, true, false, false),
              Char(false, false, false, false, true, true, true, false),
              Char(false, true, false, false, true, true, true, false),
              Char(true, false, true, false, false, true, true, false),
              Char(false, true, true, false, true, true, true, false),
              Char(true, false, false, true, false, true, true, false),
              Char(true, true, true, true, false, true, true, false),
              Char(true, false, true, false, true, true, true, false),
              Char(true, true, false, false, true, true, true, false),
              Char(false, false, true, true, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, false, false, true, false, true, true, false),
              Char(false, true, true, true, false, true, true, false),
              Char(false, false, false, false, true, true, true, false),
              Char(true, false, true, false, true, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(true, false, false, true, false, true, false, false),
              Char(false, false, false, false, false, true, false, false),
              Char(true, false, true, true, false, true, true, false),
              Char(true, false, false, false, false, true, true, false),
              Char(false, false, true, false, true, true, true, false),
              Char(true, true, false, false, false, true, true, false),
              Char(false, false, false, true, false, true, true, false))) ++
    (maps[row[(Option[(List[CodeUnit], Boolean)], (List[CodeUnit], Boolean)),
               condition[(expr, (List[CodeUnit], expr))], result],
           List[CodeUnit]](((a : row[(Option[(List[CodeUnit], Boolean)],
                                       (List[CodeUnit], Boolean)),
                                      condition[(expr, (List[CodeUnit], expr))],
                                      result])
                              =>
                             render_branch(a)),
                            cs) ++
      List(List(Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(true, true, false, false, false, true, true, false),
                 Char(true, false, false, false, false, true, true, false),
                 Char(true, true, false, false, true, true, true, false),
                 Char(true, false, true, false, false, true, true, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(true, true, true, true, true, false, true, false),
                 Char(false, false, false, false, false, true, false, false),
                 Char(true, false, true, true, true, true, false, false),
                 Char(false, true, true, true, true, true, false, false),
                 Char(false, false, false, false, false, true, false, false)) ++
             scala_result(Reject(fallback))))

def compile_decision(rules : List[instruction[(Option[(List[CodeUnit],
                Boolean)],
        (List[CodeUnit], Boolean)),
       condition[(expr, (List[CodeUnit], expr))], result,
       (expr, (List[CodeUnit], expr))]],
                      reason : List[CodeUnit]) : List[List[CodeUnit]]
  =
  render_decision(lower[(Option[(List[CodeUnit], Boolean)],
                          (List[CodeUnit], Boolean)),
                         condition[(expr, (List[CodeUnit], expr))], result,
                         (expr, (List[CodeUnit], expr))](rules),
                   reason)

def compile_source(state_shapes : List[(List[CodeUnit],
 List[(List[CodeUnit], (List[CodeUnit], (List[CodeUnit], Boolean)))])],
                    events : List[(List[CodeUnit],
                                    List[(List[CodeUnit],
   (List[CodeUnit], (List[CodeUnit], Boolean)))])],
                    sinks : List[(List[CodeUnit],
                                   List[(List[CodeUnit],
  (List[CodeUnit], (List[CodeUnit], Boolean)))])],
                    p : (statement,
                          (List[(List[(List[CodeUnit],
List[(List[CodeUnit], Option[List[CodeUnit]])])],
                                  List[statement])],
                            List[CodeUnit]))) : List[List[CodeUnit]]
  =
  compile_decision(resolve_rules(state_shapes, events, sinks, p),
                    snd[List[(List[(List[CodeUnit],
                                     List[(List[CodeUnit],
    Option[List[CodeUnit]])])],
                               List[statement])],
                         List[CodeUnit]](snd[statement,
      (List[(List[(List[CodeUnit],
                    List[(List[CodeUnit], Option[List[CodeUnit]])])],
              List[statement])],
        List[CodeUnit])](p)))

def accepts_guards[A](p : A => Boolean, gs : List[condition[A]]) : Boolean =
  list_all[condition[A]](((a : condition[A]) => guard_holds[A](p, a)), gs)

def discharged(cs : List[row[(Option[(List[CodeUnit], Boolean)],
                               (List[CodeUnit], Boolean)),
                              condition[(expr, (List[CodeUnit], expr))],
                              result]],
                d : result,
                x2 : instruction[(Option[(List[CodeUnit], Boolean)],
                                   (List[CodeUnit], Boolean)),
                                  condition[(expr, (List[CodeUnit], expr))],
                                  result,
                                  (expr, (List[CodeUnit], expr))]) : Boolean
  =
  (cs, d, x2) match {
  case (cs, d, Handle(r, ts, a, b)) => true
  case (cs, d, Expect(r, gs, a, b)) =>
    agrees(cs, r,
            map[(expr, (List[CodeUnit], expr)),
                 (Boolean,
                   (expr,
                     (List[CodeUnit],
                       expr)))](((aa : (expr, (List[CodeUnit], expr))) =>
                                  (true, aa)),
                                 gs),
            a, d) &&
      (b match {
         case None => true
         case Some(alt) =>
           list_all[(expr,
                      (List[CodeUnit],
                        expr))](((g : (expr, (List[CodeUnit], expr))) =>
                                  agrees(cs, r, List((false, g)), alt, d)),
                                 gs)
       })
}

def recover_verdict(every : Boolean, negated : Boolean,
                     result : Boolean) : Boolean
  =
  ! (equal_boola((every match { case true => result case false => ! result }),
                  negated))

def earlier(n : BigInt, x1 : Option[BigInt]) : Boolean = (n, x1) match {
  case (n, None) => false
  case (n, Some(m)) => BigInt(0) <= m && m < n
}

def next_vote(u : Boolean, here : Boolean, votes : List[Boolean]) : Boolean =
  (nulla[Boolean](votes) match { case true => here
    case false => (u match { case true => list_all[Boolean](id[Boolean], votes)
                    case false => list_ex[Boolean](id[Boolean], votes) })
    })

def rank_ok(u : Boolean, a : Boolean, b : Boolean, x3 : Option[BigInt],
             children : List[Option[BigInt]]) : Boolean
  =
  (u, a, b, x3, children) match {
  case (u, a, b, None, children) =>
    ! b &&
      ! (a && next_vote(u, false,
                         map[Option[BigInt],
                              Boolean](((c : Option[BigInt]) =>
 ! (is_none[BigInt](c))),
children)))
  case (u, a, b, Some(n), children) =>
    b || a && next_vote(u, false,
                         map[Option[BigInt],
                              Boolean](((aa : Option[BigInt]) =>
 earlier(n, aa)),
children))
}

def action_if[A](holds : Boolean, a : A, b : Option[A]) : Option[A] =
  (holds match { case true => Some[A](a) case false => b })

def selected[A, B, C,
              D](m : A => Boolean, p : B => Boolean,
                  x2 : List[instruction[A, B, C, D]]) : List[C]
  =
  (m, p, x2) match {
  case (m, p, Nil) => Nil
  case (m, p, Expect(uu, uv, uw, ux) :: rs) => selected[A, B, C, D](m, p, rs)
  case (m, p, Handle(r, ts, a, b) :: rs) =>
    {
      val rest = selected[A, B, C, D](m, p, rs) : (List[C]);
      (m(r) match {
        case true => (action_if[C](list_all[B](p, ts), a, b) match {
                        case None => rest
                        case Some(answer) => answer :: rest
                      })
        case false => rest })
    }
}

def compile_selector(rules : List[instruction[(Option[(List[CodeUnit],
                Boolean)],
        (List[CodeUnit], Boolean)),
       condition[(expr, (List[CodeUnit], expr))], result,
       (expr, (List[CodeUnit], expr))]]) : List[block]
  =
  Init() ::
    program(lower[(Option[(List[CodeUnit], Boolean)],
                    (List[CodeUnit], Boolean)),
                   condition[(expr, (List[CodeUnit], expr))], result,
                   (expr, (List[CodeUnit], expr))](rules))

def checked_claims(rs : List[instruction[(Option[(List[CodeUnit], Boolean)],
   (List[CodeUnit], Boolean)),
  condition[(expr, (List[CodeUnit], expr))], result,
  (expr, (List[CodeUnit], expr))]],
                    reason : List[CodeUnit]) : Boolean
  =
  list_all[instruction[(Option[(List[CodeUnit], Boolean)],
                         (List[CodeUnit], Boolean)),
                        condition[(expr, (List[CodeUnit], expr))], result,
                        (expr,
                          (List[CodeUnit],
                            expr))]](((a : instruction[(Option[(List[CodeUnit],
                         Boolean)],
                 (List[CodeUnit], Boolean)),
                condition[(expr, (List[CodeUnit], expr))], result,
                (expr, (List[CodeUnit], expr))])
=>
                                       discharged(lower[(Option[(List[CodeUnit],
                          Boolean)],
                  (List[CodeUnit], Boolean)),
                 condition[(expr, (List[CodeUnit], expr))], result,
                 (expr, (List[CodeUnit], expr))](rs),
           Reject(reason), a)),
                                      rs)

def guard_probes[A, B,
                  C](x0 : List[instruction[A, condition[B], C,
    B]]) : List[List[condition[B]]]
  =
  x0 match {
  case Nil => Nil
  case Expect(uu, gs, uv, uw) :: rs =>
    map[B, condition[B]](((a : B) => Guard[B](a)), gs) ::
      guard_probes[A, B, C](rs)
  case Handle(ux, ts, uy, uz) :: rs => ts :: guard_probes[A, B, C](rs)
}

def exclude_region[A](neg : A => A, any : (List[A]) => A,
                       observed : List[(A, Boolean)]) : A
  =
  any(map[(A, Boolean),
           A](((a : (A, Boolean)) => (a match {
case (t, true) => neg(t)
case (t, false) => t
                                      })),
               observed))

} /* object DecisionCore */
