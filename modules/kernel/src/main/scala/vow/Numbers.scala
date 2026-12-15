package vow

private[vow] object Numbers:
  def render(n: Int, scale: Int): String =
    if scale == 0 then n.toString
    else
      val digits = n.toString.reverse.padTo(scale + 1, '0').reverse
      digits.dropRight(scale) + "." + digits.takeRight(scale)

  def parse(text: String, scale: Int): Option[Int] =
    val parts = text.split('.')
    if parts.length == 1 && scale == 0 then text.toIntOption
    else if parts.length == 2 && parts.last.length == scale then parts.mkString.toIntOption
    else None

  def eval(a: Int, op: String, b: Int): Long =
    if op == "+" then a.toLong + b
    else if op == "-" then a.toLong - b
    else a.toLong * b

  def show(domain: Domain, n: Int): String =
    domain match
      case Domain.Range(_, _, scale) => render(n, scale)
      case _                         => n.toString
