package vow

import vow.FlowNames.Variants
import vow.FlowNames.call
import vow.ScalaTarget.fieldName

final private[vow] class FlowSamples(
    suite: ScalaChecks.Suite,
    api: FlowNames,
    alias: String,
    keys: Vector[String]
):
  private val data = api.actors.map: (id, actor) =>
    id -> new suite.Data(actor.plan, id, alias, keys, Some(api.names(id)))
  .toMap

  def record(id: String, group: Variants, value: Record): String =
    val args = value.shape.fields.zip(value.values).map: (field, scalar) =>
      s"${fieldName(field)} = ${data(id).scalar(field.kind, scalar)}"
    alias + "." + group(id, value.shape, args)

  def state(saved: Flow.State): String =
    val fields = saved.toList.sortBy((id, _) => id).map: (id, value) =>
      val item    = record(id, api.states(id), value)
      val present = call("Some", List(item), 60)
      s"${api.fields(id)} = $present"
    call(alias + ".State", fields, 60)

  def event(message: Flow.Message): String =
    record(message.actor, api.events, message.data)
