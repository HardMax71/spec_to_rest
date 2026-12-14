package vowfox.testgen

import munit.CatsEffectSuite
import vowfox.codegen.Emit
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.Annotate

class UploadRequestTest extends CatsEffectSuite:
  test("multipart behavioral and stateful tests send bytes and compare with Base64"):
    SpecFixtures.loadIR("uploads", "runtime").map: ir =>
      val profile = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val files =
        (Emit.emitProject(profile) ++ TestEmit.emit(profile)).map(f => f.path -> f.content).toMap
      val snapshot = files("app/routers/admin.py")
      assert(snapshot.contains("row.id: _row_to_dict(row)"), snapshot)
      List("behavioral", "stateful").foreach: kind =>
        val testFile = files(s"tests/test_${kind}_archive.py")
        assert(testFile.contains("base64.b64decode(_blob)"))
        assert(testFile.contains("import base64"))
        assert(testFile.contains("min_size=1, max_size=4"))
        assert(!testFile.contains("json="))
        assert(!testFile.contains("response_data[\"scan\"]"))
