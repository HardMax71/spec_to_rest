import scala.jdk.CollectionConverters.*

ThisBuild / scalaVersion := "3.6.3"
ThisBuild / organization := "dev.vowfox"

// Hosted builds occasionally get 429 responses from repo1 when fetching SQLite JDBC.
ThisBuild / resolvers += "Central via Apache" at "https://repo.maven.apache.org/maven2"

ThisBuild / scalacOptions ++= Seq(
  "-deprecation",
  "-feature",
  "-explain",
  "-Wunused:all",
  "-Wvalue-discard",
  "-Wnonunit-statement",
  "-Wsafe-init",
  "-Wshadow:all",
  "-Yexplicit-nulls",
  "-language:strictEquality"
) ++ (if (sys.env.contains("CI")) Seq("-Werror") else Seq.empty)

ThisBuild / semanticdbEnabled := true

ThisBuild / scalafixDependencies ++= Seq(
  "org.typelevel" %% "typelevel-scalafix-cats-effect" % "0.5.0",
  "org.typelevel" %% "typelevel-scalafix-cats"        % "0.5.0"
)

// Skip scalafix on Isabelle/ANTLR-generated sources — hand-written lint rules don't apply
// to mechanically-generated code (mirrors the coverageExcludedPackages exclusion below).
// Applied per-project where the generated/ directory exists.
val skipGeneratedScalafix = Seq(
  Compile / scalafix / unmanagedSources :=
    (Compile / scalafix / unmanagedSources).value
      .filterNot(_.toPath.iterator.asScala.exists(_.toString == "generated"))
)

import wartremover.Wart
import wartremover.WartRemover.autoImport.*

val strictWarts = Seq(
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

ThisBuild / coverageMinimumStmtTotal   := 50
ThisBuild / coverageMinimumBranchTotal := 50
ThisBuild / coverageFailOnMinimum      := true
ThisBuild / coverageHighlighting       := true
ThisBuild / coverageExcludedPackages := List(
  "vowfox\\.parser\\.generated\\..*",
  "vowfox\\.ir\\.generated\\..*",
  ".*\\.bench\\..*"
).mkString(";")

val circeVersion            = "0.14.17"
val munitVersion            = "1.3.6"
val munitCEVersion          = "2.2.1"
val scalacheckEffectVersion = "2.1.0"
val antlrVersion            = "4.13.2"
val z3TurnkeyVersion        = "4.13.0.1"
val alloyVersion            = "6.2.0"
val handlebarsVersion       = "4.6.0"
val declineVersion          = "2.6.2"
val apispecVersion          = "0.11.10"
val sqliteJdbcVersion       = "3.55.0.0"
val snakeYamlVersion        = "2.7"
val catsEffectVersion       = "3.7.1"
val jacksonVersion          = "2.18.12"
val jlineVersion            = "3.30.17"
val slf4jVersion            = "2.0.20"
val anthropicJavaVersion    = "2.30.0"
val openaiJavaVersion       = "4.35.0"

// The Scala toolchain and Alloy still pull in older versions of these libraries.
ThisBuild / dependencyOverrides ++= Seq(
  "com.fasterxml.jackson.core"        % "jackson-core"       % jacksonVersion,
  "com.fasterxml.jackson.core"        % "jackson-databind"   % jacksonVersion,
  "org.apache.httpcomponents.client5" % "httpclient5"        % "5.6.6",
  "org.jline"                         % "jline-reader"       % jlineVersion,
  "org.jline"                         % "jline-terminal"     % jlineVersion,
  "org.jline"                         % "jline-terminal-jni" % jlineVersion,
  "org.jsoup"                         % "jsoup"              % "1.24.1"
)

lazy val commonMainDeps = Seq(
  "org.typelevel" %% "cats-effect" % catsEffectVersion
)

// Alloy core bundles SLF4J 1.7 classes. Put the API used by Handlebars first.
val slf4jApi = "org.slf4j" % "slf4j-api" % slf4jVersion
lazy val alloyDeps = Seq(
  slf4jApi,
  "org.alloytools" % "org.alloytools.alloy.application" % alloyVersion,
  "org.alloytools" % "org.alloytools.alloy.core"        % alloyVersion,
  "org.alloytools" % "org.alloytools.pardinus.core"     % alloyVersion,
  "org.alloytools" % "org.alloytools.pardinus.native"   % alloyVersion
)

lazy val commonTestDeps = Seq(
  "org.scalameta" %% "munit"             % munitVersion   % Test,
  "org.typelevel" %% "munit-cats-effect" % munitCEVersion % Test,
  "org.slf4j"      % "slf4j-nop"         % slf4jVersion   % Test
)

// The `dependsOn` graph below is the module architecture; it is asserted explicitly by
// modules/arch/ArchitectureTest (`sbt arch/test`). Adding a module or changing a `dependsOn`
// requires updating that test's layeredArchitecture rule. See CONTRIBUTING.md.
lazy val ir = (project in file("modules/ir"))
  .settings(noTestWarts *)
  .settings(skipGeneratedScalafix *)
  .settings(
    name := "vowfox-ir",
    libraryDependencies ++= Seq(
      "io.circe" %% "circe-core"    % circeVersion,
      "io.circe" %% "circe-generic" % circeVersion,
      "io.circe" %% "circe-parser"  % circeVersion
    ) ++ commonMainDeps ++ commonTestDeps
  )

lazy val parser = (project in file("modules/parser"))
  .settings(noTestWarts *)
  .settings(skipGeneratedScalafix *)
  .dependsOn(ir)
  .enablePlugins(Antlr4Plugin)
  .settings(
    name                       := "vowfox-parser",
    Antlr4 / antlr4Version     := antlrVersion,
    Antlr4 / antlr4PackageName := Some("vowfox.parser.generated"),
    Antlr4 / antlr4GenListener := false,
    Antlr4 / antlr4GenVisitor  := true,
    libraryDependencies ++= Seq(
      "org.antlr" % "antlr4-runtime" % antlrVersion
    ) ++ commonMainDeps ++ commonTestDeps
  )

lazy val convention = (project in file("modules/convention"))
  .settings(noTestWarts *)
  .dependsOn(ir, parser % "test->test")
  .settings(
    name := "vowfox-convention",
    libraryDependencies ++= commonMainDeps ++ commonTestDeps
  )

// Dafny codegen is its own module (not under `convention`) so `synth`/`cli` use it
// without depending on the REST/SQL convention engine; shared utilities `Naming`/
// `Builtins` likewise live in `ir` (the foundation), not `convention`. `Schema`/
// `Classify` deliberately stay in `convention` — moving them would create a
// `profile`/`codegen` dependency cycle. Main deps are `ir` only; the golden tests
// reuse the parser's `SpecFixtures` in test scope.
lazy val dafny = (project in file("modules/dafny"))
  .settings(noTestWarts *)
  .dependsOn(ir, parser % "test->test")
  .settings(
    name := "vowfox-dafny",
    libraryDependencies ++= commonMainDeps ++ commonTestDeps
  )

lazy val lint = (project in file("modules/lint"))
  .settings(noTestWarts *)
  .dependsOn(ir, convention, parser % "test->test")
  .settings(
    name := "vowfox-lint",
    libraryDependencies ++= commonMainDeps ++ commonTestDeps
  )

lazy val profile = (project in file("modules/profile"))
  .settings(noTestWarts *)
  .dependsOn(ir, convention, parser % "test->test")
  .settings(
    name := "vowfox-profile",
    libraryDependencies ++= commonMainDeps ++ commonTestDeps
  )

lazy val verify = (project in file("modules/verify"))
  .settings(noTestWarts *)
  .dependsOn(ir, parser % "test->test")
  .settings(
    name := "vowfox-verify",
    libraryDependencies ++= Seq(
      "tools.aqua"     % "z3-turnkey"              % z3TurnkeyVersion,
      "io.circe"      %% "circe-core"              % circeVersion,
      "org.typelevel" %% "scalacheck-effect-munit" % scalacheckEffectVersion % Test
    ) ++ alloyDeps ++ commonMainDeps ++ commonTestDeps
  )

lazy val codegen = (project in file("modules/codegen"))
  .settings(noTestWarts *)
  .dependsOn(ir, convention, profile, parser % "test->test")
  .settings(
    name := "vowfox-codegen",
    libraryDependencies ++= Seq(
      // We use JVM helpers only. Nashorn's dynamic call sites break GraalVM native-image.
      ("com.github.jknack" % "handlebars" % handlebarsVersion)
        .exclude("org.openjdk.nashorn", "nashorn-core"),
      "com.softwaremill.sttp.apispec" %% "openapi-model" % apispecVersion,
      "org.xerial"                     % "sqlite-jdbc"   % sqliteJdbcVersion % Test,
      "org.yaml"                       % "snakeyaml"     % snakeYamlVersion,
      "io.circe"                      %% "circe-core"    % circeVersion,
      "io.circe"                      %% "circe-generic" % circeVersion,
      "io.circe"                      %% "circe-parser"  % circeVersion
    ) ++ commonMainDeps ++ commonTestDeps
  )

lazy val synth = (project in file("modules/synth"))
  .settings(noTestWarts *)
  .dependsOn(ir, dafny, convention % Test, parser % Test)
  .settings(
    name := "vowfox-synth",
    libraryDependencies ++= Seq(
      "com.anthropic" % "anthropic-java" % anthropicJavaVersion,
      "com.openai"    % "openai-java"    % openaiJavaVersion,
      "io.circe"     %% "circe-core"     % circeVersion,
      "io.circe"     %% "circe-generic"  % circeVersion,
      "io.circe"     %% "circe-parser"   % circeVersion
    ) ++ commonMainDeps ++ commonTestDeps
  )

lazy val testgen = (project in file("modules/testgen"))
  .settings(noTestWarts *)
  .dependsOn(ir, convention, profile, codegen, parser % "test->test")
  .settings(
    name := "vowfox-testgen",
    libraryDependencies ++= Seq(
      "io.circe" %% "circe-core"   % circeVersion,
      "io.circe" %% "circe-parser" % circeVersion % Test
    ) ++ commonMainDeps ++ commonTestDeps
  )

// Keep the editor classpath independent of the solvers and synthesis providers.
lazy val lsp = (project in file("modules/lsp"))
  .settings(noTestWarts *)
  .dependsOn(ir, parser, lint)
  .settings(
    name                := "vowfox-lsp",
    Compile / mainClass := Some("vowfox.lsp.Main"),
    libraryDependencies ++= Seq(
      "org.eclipse.lsp4j" % "org.eclipse.lsp4j" % "1.0.0"
    ) ++ commonMainDeps ++ commonTestDeps
  )

lazy val bench = (project in file("modules/bench"))
  .dependsOn(ir, parser, verify)
  .enablePlugins(JmhPlugin)
  .settings(
    name           := "vowfox-bench",
    publish / skip := true,
    // JMH @State fields need default-initialization (`_` / `uninitialized`); drop
    // explicit-nulls for the bench module to keep state classes idiomatic.
    scalacOptions   := scalacOptions.value.filterNot(Set("-Yexplicit-nulls", "-Wnonunit-statement")),
    coverageEnabled := false,
    libraryDependencies ++= commonMainDeps
  )

lazy val cli = (project in file("modules/cli"))
  .settings(noTestWarts *)
  .dependsOn(ir, parser, convention, dafny, profile, verify, codegen, testgen, lint, synth)
  .enablePlugins(NativeImagePlugin)
  .settings(
    name                := "vowfox",
    Compile / mainClass := Some("vowfox.cli.Main"),
    libraryDependencies ++= Seq(
      "com.monovore" %% "decline"        % declineVersion,
      "com.monovore" %% "decline-effect" % declineVersion,
      "org.xerial"    % "sqlite-jdbc"    % sqliteJdbcVersion % Test
    ) ++ alloyDeps ++ commonMainDeps ++ commonTestDeps,
    nativeImageInstalled := true,
    nativeImageOptions ++= Seq(
      "--no-fallback",
      // PR #377 (Int/Real lift) added ubiquitous tiny rational/Real helpers;
      // the builder's pre-analysis inliner (InlineBeforeAnalysis, depth 20)
      // expands them into every call site of the big extracted match methods
      // (smtEval alone is ~32 KB bytecode), blowing flow-graph construction
      // up 13x in time and ~3x in heap - OOMing 16 GB CI runners. Disabling
      // it restores the pre-#377 profile (analysis 46 s / 4 GB, peak RSS
      // ~8 GB) with an unchanged-to-slightly-smaller binary.
      "-H:-InlineBeforeAnalysis",
      // Required by GraalVM 23+ for the -H: options below; on 21 it's
      // accepted as a no-op and silences the "experimental option" warnings.
      "-H:+UnlockExperimentalVMOptions",
      "-H:+ReportExceptionStackTraces",
      // Bundle z3-turnkey's native libraries so libz3.so / libz3java.so can be
      // extracted at runtime on the target OS. Pattern covers linux + osx + windows.
      "-H:IncludeResources=com/microsoft/z3/linux/amd64/.*",
      "-H:IncludeResources=com/microsoft/z3/linux/aarch64/.*",
      "-H:IncludeResources=com/microsoft/z3/osx/amd64/.*",
      "-H:IncludeResources=com/microsoft/z3/osx/aarch64/.*",
      "-H:IncludeResources=com/microsoft/z3/windows/amd64/.*",
      // Z3's Native class uses JNI + reflection. Initialize at runtime so the
      // shared library can be loaded per-execution (build-time init fails since
      // the .so isn't available until the binary extracts it on first call).
      "--initialize-at-run-time=com.microsoft.z3.Native",
      "--initialize-at-run-time=com.microsoft.z3.Version",
      // openai-java-core ships agent-dumped native-image configs captured
      // during its own Gradle test run: the proxy/serialization entries
      // reference byte-buddy, gradle test workers, and junit - none on this
      // classpath, so they can never apply and only emit ~46 build warnings.
      // jni/reflect/resource configs stay (synth needs them at runtime).
      // Still unfixed upstream as of openai-java 4.39.1.
      "--exclude-config",
      ".*openai-java-core.*\\.jar",
      "META-INF/native-image/proxy-config\\.json",
      "--exclude-config",
      ".*openai-java-core.*\\.jar",
      "META-INF/native-image/serialization-config\\.json"
    )
  )

// Test-only module: depends on every other module so ArchUnit can analyze the whole
// codebase's bytecode in one place and assert the module layering (mirrors the
// `dependsOn` graph above) + package-cycle-freedom. No main sources.
lazy val arch = (project in file("modules/arch"))
  .settings(noTestWarts *)
  .dependsOn(
    ir,
    parser,
    convention,
    dafny,
    profile,
    verify,
    codegen,
    synth,
    testgen,
    lint,
    bench,
    lsp,
    cli
  )
  .settings(
    name            := "vowfox-arch",
    publish / skip  := true,
    coverageEnabled := false,
    libraryDependencies ++= Seq(
      slf4jApi               % Test,
      "com.tngtech.archunit" % "archunit"     % "1.3.0"  % Test,
      "org.scalameta"       %% "scalameta"    % "4.15.2" % Test,
      "org.apache.commons"   % "commons-text" % "1.15.0" % Test
    ) ++ commonMainDeps ++ commonTestDeps
  )

lazy val root = (project in file("."))
  .aggregate(
    ir,
    parser,
    convention,
    dafny,
    profile,
    verify,
    codegen,
    testgen,
    lint,
    synth,
    cli,
    bench,
    lsp,
    arch
  )
  .settings(
    name           := "vowfox-root",
    publish / skip := true
  )

addCommandAlias("sourceQuality", "arch/Test/runMain vowfox.arch.SourceQuality")
