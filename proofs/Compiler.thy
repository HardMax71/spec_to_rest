theory Compiler
  imports Expectations Arithmetic Symbolic_Check Monitor Ranked_Temporal
begin

definition compile_decision :: "handler list \<Rightarrow> string \<Rightarrow> string list" where
  "compile_decision rules reason = render_decision (lower rules) reason"

theorem compiler_correct: "implements (compile_decision rules reason) rules reason"
  unfolding compile_decision_def by (rule decision_correct) simp

definition compile_bridge :: "handler list \<Rightarrow> string \<Rightarrow> string list" where
  "compile_bridge rules reason = bridge (lower rules) (Reject reason)"

definition compile_source :: "shapes \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> source_program \<Rightarrow> string list" where
  "compile_source state_shapes events sinks p =
     compile_decision (resolve_rules state_shapes events sinks p) (snd (snd p))"

theorem source_compilation_correct:
  "source_correct (program_tokens p) state_shapes events sinks (compile_source state_shapes events sinks p)"
  unfolding compile_source_def compile_decision_def by (rule translation) simp_all

definition compile_selector :: "handler list \<Rightarrow> block list" where
  "compile_selector rules = Init # program (lower rules)"

theorem compiled_artifacts:
  fixes parsed :: source_program and state_shapes events sinks :: shapes
  defines "rules \<equiv> resolve_rules state_shapes events sinks parsed"
    and "reason \<equiv> snd (snd parsed)"
  assumes fits: "length (lower rules) < 4294967296"
  shows "source_correct (program_tokens parsed) state_shapes events sinks (compile_source state_shapes events sinks parsed)"
    and "selects platform (encode platform (compile_selector rules)) rules reason"
    and "length (flags (lower rules) r p) = length (filter ((=) ReadBit) (compile_selector rules))"
proof -
  show "source_correct (program_tokens parsed) state_shapes events sinks (compile_source state_shapes events sinks parsed)"
    by (rule source_compilation_correct)
  show "selects platform (encode platform (compile_selector rules)) rules reason"
    unfolding compile_selector_def by (rule native_selection[OF refl fits])
  show "length (flags (lower rules) r p) = length (filter ((=) ReadBit) (compile_selector rules))"
    by (simp add: compile_selector_def exact_buffer)
qed

fun eval_numeric :: "operator \<Rightarrow> integer \<Rightarrow> integer \<Rightarrow> integer" where
  "eval_numeric Plus x y = x + y"
| "eval_numeric Minus x y = x - y"
| "eval_numeric Times x y = x * y"

theorem eval_numeric_correct:
  "int_of_integer (eval_numeric opn x y) = calculate opn (int_of_integer x) (int_of_integer y)"
  by (cases opn) simp_all

theorem eval_numeric_fits:
  assumes "int_of_integer x \<in> {0..2147483647}" "int_of_integer y \<in> {0..2147483647}"
  shows "int_of_integer (eval_numeric opn x y) \<in> {-9223372036854775808..9223372036854775807}"
  by (simp only: eval_numeric_correct intermediate_fits_long[OF assms])

lemma boolean_equality [code]:
  "HOL.equal (a::bool) b = (if a then b else \<not>b)"
  by (simp add: equal_eq)

lemma resolved_binding [code]:
  "the (Some x) = x"
  by simp

lemma missing_binding [code]:
  "the None = Code.abort (STR ''Missing binding in resolved program'') (\<lambda>_. the None)"
  by (simp add: Code.abort_def)

code_identifier
  constant Num.One \<rightharpoonup> (Scala) DecisionCore.NumeralOne
| type_constructor char \<rightharpoonup> (Scala) DecisionCore.CodeUnit

export_code next_vote rank_ok guard_probes exclude_region constructors checked_claims lower first_match selected action_if conditions accepts_guards guard_holds compile_decision
  compile_bridge compile_source compile_selector resolve_rules render_policy eval_numeric
  obligation_of recover_verdict String.explode String.implode in Scala module_name DecisionCore file_prefix DecisionCore

end
