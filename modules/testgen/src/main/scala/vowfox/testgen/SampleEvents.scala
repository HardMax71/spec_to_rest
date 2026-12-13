package vowfox.testgen

// Keep the event stream independent of stdout, shrinking and runner-specific
// report formats. Only test identifiers and outcomes cross this boundary.
private[testgen] object SampleEvents:
  val python: String =
    """|import os
       |from functools import wraps
       |from hypothesis.errors import UnsatisfiedAssumption
       |
       |
       |def _sampled(fn):
       |    path = os.environ.get("VOWFOX_COVERAGE_EVENTS")
       |    if not path:
       |        return fn
       |
       |    def record(outcome):
       |        with open(path, "a", encoding="utf-8") as events:
       |            events.write(fn.__name__ + "\t" + outcome + "\n")
       |
       |    @wraps(fn)
       |    def run(*args, **kwargs):
       |        try:
       |            result = fn(*args, **kwargs)
       |        except UnsatisfiedAssumption:
       |            record("filtered")
       |            raise
       |        except Exception:
       |            record("failed")
       |            raise
       |        record("executed")
       |        return result
       |
       |    return run
       |
       |
       |""".stripMargin

  val go: String =
    """|func recordSample(name, outcome string) {
       |    path := os.Getenv("VOWFOX_COVERAGE_EVENTS")
       |    if path == "" { return }
       |    events, err := os.OpenFile(path, os.O_APPEND|os.O_WRONLY, 0600)
       |    if err != nil { panic(err) }
       |    _, writeErr := events.WriteString(name + "\t" + outcome + "\n")
       |    closeErr := events.Close()
       |    if writeErr != nil { panic(writeErr) }
       |    if closeErr != nil { panic(closeErr) }
       |}
       |
       |""".stripMargin

  val ts: String =
    """|import { appendFileSync } from "node:fs";
       |
       |function recordSample(name: string, outcome: string): void {
       |  const path = process.env.VOWFOX_COVERAGE_EVENTS;
       |  if (path) appendFileSync(path, name + "\t" + outcome + "\n");
       |}
       |
       |""".stripMargin
