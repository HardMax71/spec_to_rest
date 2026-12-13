package vowfox.codegen

import scala.jdk.CollectionConverters.*

private[codegen] trait JavaValues:
  protected def arrayValue(values: Array[?]): AnyRef =
    values

  protected def productKey(key: String): Option[String] =
    Some(key)

  protected def productValue(value: Product): Option[AnyRef] =
    val out = new java.util.LinkedHashMap[String, AnyRef]()
    value.productElementNames.zip(value.productIterator).foreach: (name, field) =>
      for
        key       <- productKey(name)
        converted <- toJava(field)
      do
        val _ = out.put(key, converted)
    Some(out)

  final private[codegen] def toJava(v: Any): Option[AnyRef] = Option(v).flatMap {
    case _: None.type         => None
    case Some(x)              => toJava(x)
    case s: String            => Some(s)
    case b: Boolean           => Some(java.lang.Boolean.valueOf(b))
    case i: Int               => Some(java.lang.Integer.valueOf(i))
    case l: Long              => Some(java.lang.Long.valueOf(l))
    case d: Double            => Some(java.lang.Double.valueOf(d))
    case f: Float             => Some(java.lang.Float.valueOf(f))
    case n: java.lang.Number  => Some(n)
    case b: java.lang.Boolean => Some(b)
    case m: Map[?, ?] =>
      val out = new java.util.LinkedHashMap[String, AnyRef]()
      m.foreach: (k, v) =>
        toJava(v).foreach(ja => out.put(k.toString, ja))
      Some(out)
    case xs: Iterable[?] => Some(xs.flatMap(toJava).toList.asJava)
    case arr: Array[?]   => Some(arrayValue(arr))
    case p: Product      => productValue(p)
    case x: AnyRef       => Some(x)
    case other           => Some(other.toString)
  }
