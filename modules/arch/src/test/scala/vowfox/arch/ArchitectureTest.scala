package vowfox.arch

import cats.effect.IO
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.Architectures.layeredArchitecture
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import munit.CatsEffectSuite

class ArchitectureTest extends CatsEffectSuite:

  private lazy val classes =
    ClassFileImporter()
      .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
      .importPackages("vowfox")

  private def check(rule: ArchRule): IO[Unit] =
    IO(rule.check(classes))

  test("module dependencies follow the declared layering (mirrors build.sbt dependsOn)"):
    check(
      layeredArchitecture()
        .consideringOnlyDependenciesInLayers()
        .layer("ir").definedBy("vowfox.ir..")
        .layer("parser").definedBy("vowfox.parser..")
        .layer("convention").definedBy("vowfox.convention..")
        .layer("dafny").definedBy("vowfox.dafny..")
        .layer("profile").definedBy("vowfox.profile..")
        .layer("verify").definedBy("vowfox.verify..")
        .layer("codegen").definedBy("vowfox.codegen..")
        .layer("synth").definedBy("vowfox.synth..")
        .layer("testgen").definedBy("vowfox.testgen..")
        .layer("lint").definedBy("vowfox.lint..")
        .layer("bench").definedBy("vowfox.bench..")
        .layer("cli").definedBy("vowfox.cli..")
        .layer("lsp").definedBy("vowfox.lsp..")
        .whereLayer("parser").mayOnlyBeAccessedByLayers("bench", "cli", "lsp")
        .whereLayer("convention").mayOnlyBeAccessedByLayers(
          "profile",
          "codegen",
          "testgen",
          "lint",
          "cli"
        )
        .whereLayer("dafny").mayOnlyBeAccessedByLayers("synth", "cli")
        .whereLayer("profile").mayOnlyBeAccessedByLayers("codegen", "testgen", "cli")
        .whereLayer("verify").mayOnlyBeAccessedByLayers("bench", "cli")
        .whereLayer("codegen").mayOnlyBeAccessedByLayers("testgen", "cli")
        .whereLayer("synth").mayOnlyBeAccessedByLayers("cli")
        .whereLayer("testgen").mayOnlyBeAccessedByLayers("cli")
        .whereLayer("lint").mayOnlyBeAccessedByLayers("cli", "lsp")
        .whereLayer("lsp").mayNotBeAccessedByAnyLayer()
        .whereLayer("bench").mayNotBeAccessedByAnyLayer()
        .whereLayer("cli").mayNotBeAccessedByAnyLayer()
    )

  test("the vowfox package graph is free of cycles"):
    check(slices().matching("vowfox.(*)..").should().beFreeOfCycles())

  test("verify (the trusted soundness core) must not depend on downstream layers"):
    check(
      noClasses()
        .that()
        .resideInAPackage("vowfox.verify..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
          "vowfox.convention..",
          "vowfox.codegen..",
          "vowfox.testgen..",
          "vowfox.synth..",
          "vowfox.cli..",
          "vowfox.profile..",
          "vowfox.lint..",
          "vowfox.dafny.."
        )
    )

  test("convention must not reach into downstream layers"):
    check(
      noClasses()
        .that()
        .resideInAPackage("vowfox.convention..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(
          "vowfox.profile..",
          "vowfox.codegen..",
          "vowfox.testgen..",
          "vowfox.synth..",
          "vowfox.cli..",
          "vowfox.dafny..",
          "vowfox.lint.."
        )
    )
