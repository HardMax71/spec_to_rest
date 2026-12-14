package vow

import cats.effect.IO
import munit.CatsEffectSuite

class RepresentativeTest extends CatsEffectSuite:

  private def space(domain: Domain, width: Int, constants: List[Int]): Examples.Space =
    val fields = Vector.tabulate(width)(i => Field(s"n$i", "Units"))
    val input  = Shape("Read", fields)
    val schema = Schema("Id", Map("Units" -> domain), Nil, List(input), Nil)
    new Examples.Space(Route(None, input), schema, constants)

  private def profile(row: Vector[Int], pivots: List[Int]): Vector[Int] =
    // The rank of every term determines every equality and ordering test on these terms.
    val terms  = row ++ pivots
    val sorted = terms.distinct.sorted
    terms.map(sorted.indexOf(_))

  test("order and equality patterns match exhaustive enumeration across every subset of cuts"):
    IO:
      val all =
        for
          x <- 0 to 8
          y <- 0 to 8
          z <- 0 to 8
        yield Vector(x, y, z)
      List(0, 1, 4, 7, 8).toSet.subsets.foreach: subset =>
        val points = subset.toList.sorted
        val rows   = space(Domain.Range(0, 8), 3, points).cells
        assertEquals(
          rows.map(c => profile(c.values, points)).toSet,
          all.map(profile(_, points)).toSet
        )

  test("every equality pattern among three opaque keys remains observable"):
    IO:
      val samples = space(Domain.Key, 3, Nil).cells
      val patterns = samples.map: c =>
        c.values.map(v => c.values.indexOf(v))
      assertEquals(patterns.toSet.size, 5)

  test("the top of the integer domain does not wrap around"):
    IO:
      val top     = Int.MaxValue
      val samples = space(Domain.Range(top - 3, top), 1, List(top - 1, top))
      assertEquals(samples.cells.flatMap(_.values).toList, List(top - 3, top - 1, top))

  test("a high dimensional product is sized without materializing its cells"):
    IO:
      assertEquals(space(Domain.Key, 32, Nil).size, BigInt(32).pow(32))
