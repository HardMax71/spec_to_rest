package vowfox.arch

import cats.effect.IO
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import munit.CatsEffectSuite

class ArchitectureTest extends CatsEffectSuite:
  private lazy val classes =
    ClassFileImporter()
      .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
      .importPackages("vow")

  test("the decision kernel does not depend on parsing, effects or external systems"):
    IO.blocking:
      noClasses().that().resideInAPackage("vow")
        .should().dependOnClassesThat().resideInAnyPackage(
          "vow.syntax..",
          "vow.driver..",
          "java.nio.file..",
          "java.net..",
          "java.sql..",
          "java.time..",
          "org.antlr..",
          "cats.effect.."
        ).check(classes)

  test("parsing never needs the driver"):
    IO.blocking:
      noClasses().that().resideInAPackage("vow.syntax..")
        .should().dependOnClassesThat().resideInAPackage("vow.driver..").check(classes)
