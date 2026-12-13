package vowfox.codegen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.openapi.SOBBool
import vowfox.codegen.openapi.SOBSchema
import vowfox.codegen.openapi.SchemaObject

class JavaValuesTest extends CatsEffectSuite:

  private case object Marker

  test("template arrays omit missing elements and render zero-field products by name"):
    IO:
      val engine = new TemplateEngine
      val values = Array(Some(Marker), None, Some("tail"))
      assertEquals(engine.toJava(values), Some(java.util.List.of("Marker", "tail")))
      assertEquals(engine.toJava(Array(1, 2)), Some(java.util.List.of(1, 2)))

  test("OpenAPI conversion unwraps schema alternatives and renames only product fields"):
    IO:
      val target = SchemaObject(ref = Some("#/components/schemas/Item"), includeNullInEnum = true)
      val schema = SchemaObject(additionalProperties = Some(SOBSchema(target)))
      val expected = java.util.Map.of(
        "ref",
        java.util.Map.of(
          "additionalProperties",
          java.util.Map.of("$ref", "#/components/schemas/Item")
        )
      )
      assertEquals(OpenApi.toJava(Map("ref" -> schema)), Some(expected))
      assertEquals(OpenApi.toJava(SOBBool(false)), Some(java.lang.Boolean.FALSE))

  test("templates preserve product keys and omit absent schema fields"):
    IO:
      val engine = new TemplateEngine
      val schema = SchemaObject(ref = Some("Item"), includeNullInEnum = true)
      assertEquals(
        engine.render("{{ref}} {{includeNullInEnum}} [{{minLength}}]", schema),
        "Item true []"
      )
