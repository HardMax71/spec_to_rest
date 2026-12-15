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
          rows.map(c =>
            profile(
              c.values.map {
                case Scalar.Number(value) => value
                case other                => fail(s"Expected a number, got $other")
              },
              points
            )
          ).toSet,
          all.map(profile(_, points)).toSet
        )

  test(
    "instant representatives preserve orderings and ties for sample timestamps through Long.MaxValue"
  ):
    IO:
      val samples = space(Domain.Instant, 3, List(1, 8))
      val values  = List(0L, 1L, 1700000000000L, Long.MaxValue - 1, Long.MaxValue)
      val expected =
        for
          due   <- values
          stamp <- values
          now   <- values
        yield Vector(stamp <= due, now <= due, now <= stamp, due <= stamp, due <= now, stamp <= now)
      val actual = samples.cells.map: cell =>
        def le(a: Int, b: Int): Boolean =
          Comparison.Le.holds(cell.values(a), cell.values(b))
        Vector(le(1, 0), le(2, 0), le(2, 1), le(0, 1), le(0, 2), le(1, 2))
      assertEquals(samples.size, BigInt(27))
      assertEquals(actual.toSet, expected.toSet)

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
      assertEquals(
        samples.cells.flatMap(_.values).toList,
        List(top - 3, top - 1, top).map(Scalar.Number.apply)
      )

  test("every combination of named choices is present regardless of numeric cuts"):
    IO:
      val options  = Vector("First", "Second", "Third")
      val values   = options.map(Scalar.Member.apply)
      val expected = for a <- values; b <- values yield Vector(a, b)
      val rows     = space(Domain.Choice(options), 2, List(1, 8))
      assertEquals(rows.size, BigInt(9))
      assertEquals(rows.cells.map(_.values).toVector, expected)

  test("a high dimensional product is sized without materializing its cells"):
    IO:
      assertEquals(space(Domain.Key, 32, Nil).size, BigInt(32).pow(32))
