import vow.generated.Test.Names.AliasDecision

import scala.compiletime.testing.typeChecks

object GeneratedApi:
  def main(args: Array[String]): Unit =
    val value: Option[Int]  = AliasDecision.Count(10)
    val key: Option[String] = AliasDecision.T_String("A")
    assert(value.contains(10))
    assert(key.contains("A"))
    assert(AliasDecision.T_String("").isEmpty)
    assert(AliasDecision.Count(0).isEmpty)
    assert(AliasDecision.Count(11).isEmpty)
    assert(AliasDecision.Count(1).isDefined)

    assert(typeChecks("val ids: Option[AliasDecision.T_State] = AliasDecision.T_State(1)"))
    assert(!typeChecks("val id: AliasDecision.T_State = 1"))
    assert(!typeChecks("val ids: Option[AliasDecision.T_State] = AliasDecision.Count(1)"))
    assert(!typeChecks("val key: AliasDecision.T_String = \"raw\""))
    assert(!typeChecks("AliasDecision.T_String(\"A\").map(AliasDecision.State.Stored(_, 1))"))

    val result =
      for
        id    <- AliasDecision.T_String("A")
        count <- AliasDecision.T_State(2147483647)
      yield
        val event                             = AliasDecision.Event.Desk_Open(f_using = id, f_macro = count)
        val state: AliasDecision.State.Stored = AliasDecision.State.Stored(id, count)
        val raw: Int                          = state.f_ordinal
        assert(raw == 2147483647)
        AliasDecision.decide(None, event) == AliasDecision.Decision.Commit(state, Nil)
    assert(result.contains(true))
