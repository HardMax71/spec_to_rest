package vow

private[vow] object NativeDispatch:
  final case class Branch(route: String, tests: List[String], action: String):
    def direct: String =
      val guard =
        if tests.isEmpty then "" else tests.mkString("\n          if ", " &&\n             ", "")
      s"      case ($route)$guard =>\n" + action.linesIterator.map("        " + _).mkString("\n")

    def width: Int =
      1 + tests.size

    def write(start: Int): List[String] =
      val conditions = tests.zipWithIndex.map: (test, i) =>
        s"        facts(${start + i + 1}) = (if $test then 1 else 0).toByte"
      List(
        "    (previous, input) match",
        s"      case ($route) =>",
        s"        facts($start) = 1"
      ) ++
        conditions ++ List("      case _ => ()")

  def bridge(branches: List[Branch], fallback: String): List[String] =
    val offsets = branches.scanLeft(0)((i, b) => i + b.width)
    val writes  = branches.zip(offsets).flatMap((b, i) => b.write(i))
    val results = branches.zipWithIndex.map: (b, i) =>
      s"      case ($i, ${b.route}) => Some(${b.action})"
    List(
      "",
      "  def decideWith(previous: Option[State], input: Event)(",
      "      select: scala.Array[scala.Byte] => scala.Int",
      "  ): Option[Decision] =",
      s"    val facts = new scala.Array[scala.Byte](${offsets.last})"
    ) ++ writes ++ List("    (select(facts), previous, input) match") ++ results ++ List(
      s"""      case (${branches.size}, _, _) => Some(Decision.Reject("$fallback"))""",
      "      case _ => None"
    )

  def certificate(name: String, plan: Plan): ScalaTarget.Module =
    val base   = "Vow_" + name
    val target = base + "_Native"
    def selector(arch: String): String =
      val file = s"$name.$arch.bin"
      val code = "code_" + arch
      raw"""external_file "$file"
        |local_setup \<open>read_machine "$code" "$file"\<close>
        |
        |theorem selects_$arch: "selects $arch $code rules (snd (snd parsed))"
        |  by (rule native_selection[OF _ fits], unfold ${code}_def rules_def, code_simp)
        |""".stripMargin
    val text = raw"""theory $target
      |  imports Native $base
      |begin
      |
      |definition rules :: "handler list" where "rules = resolve_rules states events sinks parsed"
      |
      |local_setup \<open>read_bridge "$name.scala"\<close>
      |theorem bridge_correct: "bridge (lower rules) (Reject (snd (snd parsed))) = glue"
      |  by (unfold glue_def rules_def, code_simp)
      |
      |lemma branches: "length (lower rules) = ${widths(plan).size}"
      |  by code_simp
      |
      |lemma fits: "length (lower rules) < 4294967296"
      |  by (simp add: branches)
      |
      |${selector("AMD64")}
      |${selector("AArch64")}
      |end
      |""".stripMargin
    ScalaTarget.Module(target + ".thy", text)

  private def widths(plan: Plan): List[Int] =
    plan.rules.filterNot(_.expectation).flatMap: rule =>
      (rule.tests.size + 1 + rule.unless.take(1).size) :: Option.when(rule.alternative.isDefined)(1).toList
  def assembly(plan: Plan, name: String): ScalaTarget.Module =
    val symbol  = s"vow_${plan.module.text.replace('.', '_')}_${name}_select"
    val lengths = widths(plan)
    val arm = lengths.map: width =>
      "    mov w10, #1\n" + ("    ldrb w11, [x9], #1\n    and w10, w10, w11\n" * width) +
        "    cbz w10, 1f\n    ret\n1:  add w0, w0, #1\n"
    val intel = lengths.map: width =>
      "    mov $1, %dl\n" + ("    and (%rdi), %dl\n    inc %rdi\n" * width) +
        "    test %dl, %dl\n    je 1f\n    ret\n1:  inc %eax\n"
    val source = s"""#ifdef __APPLE__
      |#define SELECT _$symbol
      |#else
      |#define SELECT $symbol
      |#endif
      |.text
      |.p2align 2
      |.globl SELECT
      |SELECT:
      |#if defined(__aarch64__)
      |    mov x9, x0
      |    mov w0, #0
      |${arm.mkString}    ret
      |#elif defined(__x86_64__) && !defined(_WIN32) && !defined(__APPLE__)
      |    xor %eax, %eax
      |${intel.mkString}    ret
      |#else
      |#error Unsupported selector ABI
      |#endif
      |#ifdef __ELF__
      |.section .note.GNU-stack,"",%progbits
      |#endif
      |""".stripMargin
    ScalaTarget.Module(name + ".S", source)
