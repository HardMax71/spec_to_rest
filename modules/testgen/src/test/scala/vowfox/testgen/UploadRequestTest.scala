package vowfox.testgen

import munit.CatsEffectSuite
import vowfox.codegen.Emit
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.Annotate

class UploadRequestTest extends CatsEffectSuite:
  test("generated multipart tests encode bytes and supply each field media type"):
    SpecFixtures.loadIR("uploads", "runtime").map: ir =>
      val profile = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val files =
        (Emit.emitProject(profile) ++ TestEmit.emit(profile)).map(f => f.path -> f.content).toMap
      val structural = Structural.emitFor(profile).file
      assert(structural.contains("_check_create_scan_ensures_1"))
      assert(structural.contains("_check_create_scan_ensures_2"))
      assert(!structural.contains("_check_create_scan_ensures_3"))
      val generated = profile.operations.flatMap: op =>
        TestFormat.inputArbs(op, ir, PythonHypothesisStrategy).toOption.toList.flatten
      assert(generated.exists((name, strategy) => name == "file" && strategy.contains("st.binary")))
      val snapshot = files("app/routers/admin.py")
      assert(snapshot.contains("row.id: _row_to_dict(row)"), snapshot)
      List("behavioral", "stateful").foreach: kind =>
        val testFile = files(s"tests/test_${kind}_archive.py")
        assert(testFile.contains("base64.b64decode(_blob)"))
        List("application/pdf", "image/png", "application/octet-stream").foreach: media =>
          assert(testFile.contains(media))
        assert(testFile.contains("import base64"))
        assert(testFile.contains("min_size=1, max_size=4"))
        assert(!testFile.contains("json="))
        assert(!testFile.contains("response_data[\"scan\"]"))
