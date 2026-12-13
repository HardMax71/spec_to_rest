theory PreservationQuery
  imports DirectSound "Vowfox_Codegen.VerifierDispatch"
begin

text \<open>The classifier and trust check share the list of assumptions used
  below. Each assumption uses the given evaluation state. The goal uses the
  post-state. Relating these formal states to a backend's declarations,
  rewriting, frame conditions and model is a separate obligation.\<close>

definition preservationCounterexample ::
  "String.literal list \<Rightarrow> operation_decl \<Rightarrow> invariant_decl \<Rightarrow> service_ir
   \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> bool"
where
  "preservationCounterexample enums op ivd ir m post env \<longleftrightarrow>
    (\<forall>e \<in> set (preservationAssumptions op ir).
       \<exists>t. translate enums e = Some t \<and> smtEval m env t = Some (SBool True)) \<and>
    (\<exists>t. translate enums (invariantBody ivd) = Some t \<and>
         smtEval post env (TNot t) = Some (SBool True))"

theorem translated_preservation_counterexample:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and sat_assms: "\<And>e. e \<in> set (preservationAssumptions op ir) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and target_eval: "eval fs ps fuel s post env (invariantBody ivd) = Some (VBool b)"
  shows "preservationCounterexample enums op ivd ir
           (correlate_model s st) (correlate_model s post) (correlate_env env)
         \<longleftrightarrow> \<not> b"
proof -
  have inputs: "\<forall>e \<in> set (preservationAssumptions op ir).
      \<exists>t. translate enums e = Some t \<and>
          smtEval (correlate_model s st) (correlate_env env) t = Some (SBool True)"
  proof
    fix e assume mem: "e \<in> set (preservationAssumptions op ir)"
    obtain t where tr: "translate enums e = Some t"
      using trusted mem unfolding preservation_trust_iff by (meson not_None_eq)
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
    by (simp add: preservationCounterexample_def inputs target result)
qed

text \<open>Absence of a counterexample is sufficient only when the searched
  models include the transition under discussion. A timeout or a missing
  transition supplies no such premise.\<close>

corollary preservation_from_no_counterexample:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and sat_assms: "\<And>e. e \<in> set (preservationAssumptions op ir) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and target_eval: "eval fs ps fuel s post env (invariantBody ivd) = Some (VBool b)"
      and covered: "(correlate_model s st, correlate_model s post, correlate_env env) \<in> models"
      and unsat: "\<And>m p a. (m, p, a) \<in> models \<Longrightarrow>
                           \<not> preservationCounterexample enums op ivd ir m p a"
  shows "b"
  using translated_preservation_counterexample[OF trusted wf reserved sat_assms target_eval]
        unsat[OF covered] by blast

end
