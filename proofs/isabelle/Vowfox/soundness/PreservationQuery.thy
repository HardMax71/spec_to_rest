theory PreservationQuery
  imports DirectSound "Vowfox_Codegen.VerifierDispatch"
begin

text \<open>The reference evaluator uses one state and erases prime and pre.
  Only invariants and requirements are evaluated in the initial state.
  The caller supplies a relation on both models for the postconditions.
  Showing that the backend implements this relation, including frames,
  is a separate obligation.\<close>

definition preservationCounterexample ::
  "(expr list \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> bool)
   \<Rightarrow> String.literal list \<Rightarrow> operation_decl \<Rightarrow> invariant_decl \<Rightarrow> service_ir
   \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> bool"
where
  "preservationCounterexample transition enums op ivd ir m post env \<longleftrightarrow>
    (\<forall>e \<in> set (invariantBodies ir @ operationRequires op).
       \<exists>t. translate enums e = Some t \<and> smtEval m env t = Some (SBool True)) \<and>
    transition (operationEnsures op) m post env \<and>
    (\<exists>t. translate enums (invariantBody ivd) = Some t \<and>
         smtEval post env (TNot t) = Some (SBool True))"

theorem translated_preservation_counterexample:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and sat_assms: "\<And>e. e \<in> set (invariantBodies ir @ operationRequires op) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and step: "transition (operationEnsures op) (correlate_model s st)
                       (correlate_model s post) (correlate_env env)"
      and target_eval: "eval fs ps fuel s post env (invariantBody ivd) = Some (VBool b)"
  shows "preservationCounterexample transition enums op ivd ir
           (correlate_model s st) (correlate_model s post) (correlate_env env)
         \<longleftrightarrow> \<not> b"
proof -
  have inputs: "\<forall>e \<in> set (invariantBodies ir @ operationRequires op).
      \<exists>t. translate enums e = Some t \<and>
          smtEval (correlate_model s st) (correlate_env env) t = Some (SBool True)"
  proof
    fix e assume mem: "e \<in> set (invariantBodies ir @ operationRequires op)"
    have member: "e \<in> set (preservationAssumptions op ir)"
      using mem by (auto simp: preservationAssumptions_def)
    obtain t where tr: "translate enums e = Some t"
      using trusted member unfolding preservation_trust_iff by (meson not_None_eq)
    have "smtEval (correlate_model s st) (correlate_env env) t = Some (SBool True)"
      using translate_soundness_standalone[OF sat_assms[OF mem] tr wf reserved] by simp
    then show "\<exists>t. translate enums e = Some t \<and>
                    smtEval (correlate_model s st) (correlate_env env) t = Some (SBool True)"
      using tr by blast
  qed
  obtain t where target: "translate enums (invariantBody ivd) = Some t"
    using trusted unfolding preservation_trust_iff by (meson not_None_eq)
  have result: "smtEval (correlate_model s post) (correlate_env env) t = Some (SBool b)"
    using translate_soundness_standalone[OF target_eval target wf reserved] by simp
  show ?thesis
    by (simp add: preservationCounterexample_def inputs step target result)
qed

text \<open>Absence of a counterexample is sufficient only when the searched
  models include the transition under discussion. A timeout or a missing
  transition supplies no such premise.\<close>

corollary preservation_from_no_counterexample:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and sat_assms: "\<And>e. e \<in> set (invariantBodies ir @ operationRequires op) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and step: "transition (operationEnsures op) (correlate_model s st)
                       (correlate_model s post) (correlate_env env)"
      and target_eval: "eval fs ps fuel s post env (invariantBody ivd) = Some (VBool b)"
      and covered: "(correlate_model s st, correlate_model s post, correlate_env env) \<in> models"
      and unsat: "\<And>m p a. (m, p, a) \<in> models \<Longrightarrow>
                           \<not> preservationCounterexample transition enums op ivd ir m p a"
  shows "b"
  using translated_preservation_counterexample[where transition=transition,
          OF trusted wf reserved sat_assms step target_eval]
        unsat[OF covered] by blast

end
