ThisBuild / scalaVersion := "3.6.3"
ThisBuild / organization := "dev.vowfox"

ThisBuild / resolvers += "Central via Apache" at "https://repo.maven.apache.org/maven2"

ThisBuild / scalacOptions ++= Seq(
  "-deprecation",
  "-feature",
  "-explain",
  "-Werror",
  "-Wunused:all",
  "-Wvalue-discard",
  "-Wnonunit-statement",
  "-Wsafe-init",
  "-Wshadow:all",
  "-Yexplicit-nulls",
  "-language:strictEquality"
)

ThisBuild / semanticdbEnabled := true

ThisBuild / scalafixDependencies ++= Seq(
  "org.typelevel" %% "typelevel-scalafix-cats-effect" % "0.5.0",
  "org.typelevel" %% "typelevel-scalafix-cats"        % "0.5.0"
)

import wartremover.Wart
import wartremover.WartRemover.autoImport.*

val strictWarts = Seq(
  Wart.GlobalExecutionContext,
  Wart.ThreadSleep,
  Wart.TripleQuestionMark,
  Wart.PlatformDefault,
  Wart.Null,
  Wart.Var,
  Wart.Return,
  Wart.OptionPartial,
  Wart.EitherProjectionPartial,
  Wart.TryPartial,
  Wart.AsInstanceOf,
  Wart.IsInstanceOf,
  Wart.JavaSerializable,
  Wart.StringPlusAny
)

ThisBuild / wartremoverErrors ++= strictWarts

val noTestWarts = Seq(
  Test / wartremoverErrors := Seq.empty,
  Test / scalacOptions := (Test / scalacOptions).value
    .filterNot(_.startsWith("-P:wartremover:"))
)

ThisBuild / coverageMinimumStmtTotal   := 85
ThisBuild / coverageMinimumBranchTotal := 75
ThisBuild / coverageFailOnMinimum      := true
ThisBuild / coverageHighlighting       := true
ThisBuild / version                    := "0.1.0"
val catsEffect = "org.typelevel" %% "cats-effect" % "3.7.1"
val antlr      = "4.13.2"
val common = noTestWarts ++ Seq(
  libraryDependencies ++= Seq(
    "org.scalameta" %% "munit"             % "1.3.6" % Test,
    "org.typelevel" %% "munit-cats-effect" % "2.2.1" % Test,
    catsEffect       % Test
  )
)

lazy val kernel = (project in file("modules/kernel"))
  .settings(common)
  .settings(
    libraryDependencies += "org.typelevel" %% "cats-core" % "2.13.0",
    Compile / sourceGenerators += Def.task {
      val source =
        baseDirectory.value.getParentFile.getParentFile / "proofs" / "generated" / "DecisionCore.scala"
      val output  = (Compile / sourceManaged).value / "vow" / "isabelle" / source.getName
      val content = "package vow.isabelle\n\n" + IO.read(source)
      if (!output.exists || IO.read(output) != content) IO.write(output, content)
      Seq(output)
    }.taskValue,
    Compile / sourceGenerators += Def.task {
      val source = (Compile / scalaSource).value / "vow" / "JournalRules.scala"
      val output = (Compile / sourceManaged).value / "vow" / "JournalSource.scala"
      val rules  = IO.read(source).stripPrefix("package vow").trim.replace("\r\n", "\n")
      val quotes = "\"" * 3
      val content =
        "package vow\nprivate[vow] object JournalSource {\n  val code = " +
          quotes + rules + quotes + "\n}\n"
      if (!output.exists || IO.read(output) != content) IO.write(output, content)
      Seq(output)
    }.taskValue
  )

lazy val syntax = (project in file("modules/syntax"))
  .dependsOn(kernel)
  .enablePlugins(Antlr4Plugin)
  .settings(common)
  .settings(
    Antlr4 / antlr4Version            := antlr,
    Antlr4 / antlr4PackageName        := Some("vow.syntax.generated"),
    Antlr4 / antlr4GenListener        := false,
    Antlr4 / antlr4GenVisitor         := false,
    libraryDependencies += "org.antlr" % "antlr4-runtime" % antlr
  )

val driverMain = "vow.driver.Main"
lazy val distribution =
  taskKey[File]("Package the compiler and verification tools with one private runtime")

lazy val driver = (project in file("modules/driver"))
  .dependsOn(syntax, kernel)
  .settings(common)
  .settings(
    name                := "vow",
    Compile / mainClass := Some(driverMain),
    libraryDependencies ++= Seq(
      catsEffect,
      "com.regblanc"    % "scala-smtlib_2.13" % "0.2.1-42-gc68dbaa",
      "com.monovore"   %% "decline"           % "2.6.2",
      "org.scala-lang" %% "scala3-compiler"   % scalaVersion.value % Test
    ),
    distribution := Distribution.build(
      (LocalRootProject / target).value,
      (Runtime / fullClasspathAsJars).value.map(_.data),
      (Compile / packageBin).value,
      driverMain
    )
  )

lazy val arch = (project in file("modules/arch"))
  .dependsOn(driver, kernel, syntax)
  .settings(publish / skip := true)
  .settings(common)
  .settings(
    libraryDependencies ++= Seq(
      "com.tngtech.archunit" % "archunit"     % "1.3.0"  % Test,
      "org.slf4j"            % "slf4j-nop"    % "2.0.20" % Test,
      "org.scalameta"       %% "scalameta"    % "4.15.2" % Test,
      "org.apache.commons"   % "commons-text" % "1.15.0" % Test
    )
  )
lazy val root = (project in file("."))
  .aggregate(kernel, syntax, driver, arch)
  .settings(name := "vowfox", publish / skip := true)

addCommandAlias("sourceQuality", "arch/Test/runMain vowfox.arch.SourceQuality")
addCommandAlias(
  "validate",
  ";scalafmtCheckAll;scalafmtSbtCheck;scalafixAll --check;sourceQuality;test"
)
