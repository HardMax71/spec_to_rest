package vow.driver

import cats.effect.IO
import cats.effect.Resource
import vow.Plan
import vow.Problem
import vow.Resolve
import vow.Verify
import vow.syntax.Parser

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.util.Using

object Samples:
  val first  = "examples/freight/v1.vow"
  val second = "examples/freight/v2.vow"

  def read(path: String): IO[String] =
    IO.blocking(Files.readString(Path.of(path)))

  def plan(text: String): Either[List[Problem], Plan] =
    Parser.parse(text).flatMap(Resolve.apply)

  def check(text: String): Either[List[Problem], Verify.Checked] =
    plan(text).flatMap(Verify(_))

  def corpus: IO[List[String]] =
    read("modules/driver/src/test/resources/processes.txt").map(
      _.split("(?m)(?=^edition 1)").toList.filter(_.trim.nonEmpty)
    )

  def scratch: Resource[IO, Path] =
    Resource.make(IO.blocking(Files.createTempDirectory("vow-tests"))): folder =>
      IO.blocking:
        Using.resource(Files.walk(folder)): paths =>
          paths.iterator().asScala.toList.reverse.foreach(Files.delete(_))
