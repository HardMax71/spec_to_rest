package vow

import vow.isabelle.DecisionCore as Core

private[vow] object NativeDispatch:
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
      |local_setup \<open>read_bridge "$name.scala"\<close>
      |theorem bridge_correct: "bridge (lower rules) (Reject (snd (snd parsed))) = glue"
      |  by (unfold glue_def rules_def, code_simp)
      |
      |lemma branches: "length (lower rules) = ${plan.compiled.size}"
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

  def assembly(plan: Plan, name: String): ScalaTarget.Module =
    val symbol  = s"vow_${plan.module.text.replace('.', '_')}_${name}_select"
    val program = new DecisionSource(plan, new ScalaTarget.Names(plan, name)).selector
    val arm = program.map:
      case Core.Init()    => "    mov x9, x0\n    mov w0, #0\n"
      case Core.Mark()    => "    mov w10, #1\n"
      case Core.ReadBit() => "    ldrb w11, [x9], #1\n    and w10, w10, w11\n"
      case Core.Select()  => "    cbz w10, 1f\n    ret\n1:  add w0, w0, #1\n"
      case Core.Return()  => "    ret\n"
    val intel = program.map:
      case Core.Init()    => "    xor %eax, %eax\n"
      case Core.Mark()    => "    mov $1, %dl\n"
      case Core.ReadBit() => "    and (%rdi), %dl\n    inc %rdi\n"
      case Core.Select()  => "    test %dl, %dl\n    je 1f\n    ret\n1:  inc %eax\n"
      case Core.Return()  => "    ret\n"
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
      |${arm.mkString}#elif defined(__x86_64__) && !defined(_WIN32) && !defined(__APPLE__)
      |${intel.mkString}#else
      |#error Unsupported selector ABI
      |#endif
      |#ifdef __ELF__
      |.section .note.GNU-stack,"",%progbits
      |#endif
      |""".stripMargin
    ScalaTarget.Module(name + ".S", source)
