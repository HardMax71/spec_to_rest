from unittest import TestCase

from werkzeug.test import Client

from website.playground import ROOT
from website.playground import SLOTS
from website.server import application

SOURCE = (ROOT / "examples/refunds.vow").read_text()


class PlaygroundTest(TestCase):
    def setUp(self):
        self.client = Client(application)

    def test_pages_preflight_allows_only_json_posts(self):
        response = self.client.options("/api/compile", headers={
            "Origin": "https://hardmax71.github.io",
            "Access-Control-Request-Method": "POST",
            "Access-Control-Request-Headers": "content-type",
        })
        self.assertEqual(response.status_code, 204)
        self.assertEqual(response.headers["Access-Control-Allow-Origin"], "https://hardmax71.github.io")
        self.assertEqual(response.headers["Access-Control-Allow-Methods"], "POST")
        self.assertEqual(response.headers["Access-Control-Allow-Headers"], "Content-Type")
        self.assertNotIn("Access-Control-Allow-Credentials", response.headers)

    def test_foreign_origins_cannot_start_a_browser_check(self):
        for method in ("OPTIONS", "POST"):
            with self.subTest(method=method):
                response = self.client.open(
                    "/api/compile", method=method, headers={"Origin": "https://example.github.io"},
                    json={"action": "check", "source": SOURCE},
                )
                self.assertEqual(response.status_code, 403)
                self.assertNotIn("Access-Control-Allow-Origin", response.headers)

    def test_same_origin_and_fly_behind_https_proxy(self):
        for origin in ("http://localhost", "https://vowfox-site.fly.dev"):
            with self.subTest(origin=origin):
                response = self.client.post("/api/compile", headers={"Origin": origin}, json={})
                self.assertEqual(response.status_code, 400)
                self.assertNotIn("Access-Control-Allow-Origin", response.headers)

    def test_build_uses_the_packaged_compiler(self):
        self.assertEqual(self.client.get("/api/health").status_code, 200)
        response = self.client.post(
            "/api/compile", headers={"Origin": "https://hardmax71.github.io"},
            json={"action": "build", "source": SOURCE},
        )
        self.assertEqual(response.headers["Access-Control-Allow-Origin"], "https://hardmax71.github.io")
        self.assertEqual(response.status_code, 200, response.json)
        for name in ("RefundDecision", "RefundDecisionChecks"):
            self.assertIn("object " + name, response.json["files"][name + ".scala"])

    def test_failed_build_includes_the_source_location_and_no_files(self):
        broken = SOURCE.replace("amount < limit", "amount <= limit")
        response = self.client.post(
            "/api/compile", json={"action": "build", "source": broken, "name": "refunds.vow"}
        )
        self.assertEqual(response.status_code, 422)
        self.assertIn("V204", response.json["output"])
        self.assertIn("refunds.vow:18:12", response.json["output"])
        self.assertEqual(response.json["files"], {})

    def test_refund_walkthrough_matches_the_packaged_compiler(self):
        self.assertIn(SOURCE, (ROOT / "docs/language.md").read_text())
        walkthrough = (ROOT / "docs/install.md").read_text()
        broken = SOURCE.replace("amount < limit", "amount <= limit")
        for name, source, status, message in [
            ("refunds.vow", SOURCE, 200, "PASS  Shop.Returns"),
            ("mistake.vow", broken, 422, "ERROR V204"),
        ]:
            with self.subTest(name=name):
                response = self.client.post(
                    "/api/compile", headers={"Origin": "https://hardmax71.github.io"},
                    json={"action": "check", "source": source, "name": name},
                )
                self.assertEqual(response.headers["Access-Control-Allow-Origin"], "https://hardmax71.github.io")
                self.assertEqual(response.status_code, status, response.json)
                self.assertEqual(response.json["files"], {})
                self.assertIn(message, response.json["output"])
                self.assertIn(response.json["output"].strip(), walkthrough)

    def test_syntax_only_check_and_unsupported_build_keep_the_cli_explanation(self):
        events = (ROOT / "examples/refund-events.vow").read_text()
        check = self.client.post("/api/compile", json={"action": "check", "source": events})
        self.assertTrue(check.json["output"].startswith("LIMITED"))
        build = self.client.post("/api/compile", json={"action": "build", "source": events})
        self.assertEqual(build.status_code, 422)
        self.assertIn("Cannot build", build.json["output"])

    def test_bounds_and_command_allowlist(self):
        for change, expected in [
            ({"source": ""}, 400),
            ({"action": "run"}, 400),
            ({"name": "../x.vow"}, 400),
            ({"source": "a" * 32769}, 413),
            ({"source": "a" * 100000}, 413),
        ]:
            with self.subTest(expected=expected):
                body = {"action": "check", "source": SOURCE, **change}
                self.assertEqual(self.client.post("/api/compile", json=body).status_code, expected)

    def test_busy_server_does_not_queue_another_process(self):
        with SLOTS, SLOTS:
            response = self.client.post("/api/compile", json={"action": "check", "source": SOURCE})
            self.assertEqual(response.status_code, 429)
