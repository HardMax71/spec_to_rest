theory PreservationQuery
  imports DirectSound "Vowfox_Codegen.VerifierDispatch"
begin

text \<open>The reference evaluator uses one state and erases prime and pre.
  Facts hold in both states. Invariants and requirements constrain the initial state.
  Only requirements and the transition see operation inputs. State rules
  use an empty local environment, even if a parameter shares a field name.
  The caller supplies a relation on both models for the postconditions.
  Showing that the backend implements this relation, including frames,
  is a separate obligation.\<close>

definition preservationCounterexample ::
  "(expr list \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> bool)
   \<Rightarrow> String.literal list \<Rightarrow> operation_decl \<Rightarrow> invariant_decl \<Rightarrow> service_ir
   \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> bool"
where
  "preservationCounterexample transition enums op ivd ir m post env \<longleftrightarrow>
    (\<forall>e \<in> set (stateAssumptions ir).
       \<exists>t. translate enums e = Some t \<and> smtEval m [] t = Some (SBool True)) \<and>
    (\<forall>e \<in> set (operationRequires op).
       \<exists>t. translate enums e = Some t \<and> smtEval m env t = Some (SBool True)) \<and>
    (\<forall>e \<in> set (factBodies ir).
       \<exists>t. translate enums e = Some t \<and> smtEval post [] t = Some (SBool True)) \<and>
    transition (operationEnsures op) m post env \<and>
    (\<exists>t. translate enums (invariantBody ivd) = Some t \<and>
         smtEval post [] (TNot t) = Some (SBool True))"

theorem translated_preservation_counterexample:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and pre_rules: "\<And>e. e \<in> set (stateAssumptions ir) \<Longrightarrow>
                        eval fs ps fuel s st [] e = Some (VBool True)"
      and requirements: "\<And>e. e \<in> set (operationRequires op) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and post_facts: "\<And>e. e \<in> set (factBodies ir) \<Longrightarrow>
                         eval fs ps fuel s post [] e = Some (VBool True)"
      and step: "transition (operationEnsures op) (correlate_model s st)
                       (correlate_model s post) (correlate_env env)"
      and target_eval: "eval fs ps fuel s post [] (invariantBody ivd) = Some (VBool b)"
  shows "preservationCounterexample transition enums op ivd ir
           (correlate_model s st) (correlate_model s post) (correlate_env env)
         \<longleftrightarrow> \<not> b"
proof -
  have translated_all: "\<forall>e \<in> set es.
      \<exists>t. translate enums e = Some t \<and>
          smtEval (correlate_model s state) (correlate_env bindings) t = Some (SBool True)"
    if member: "set es \<subseteq> set (preservationAssumptions op ir)"
      and holds: "\<And>e. e \<in> set es \<Longrightarrow> eval fs ps fuel s state bindings e = Some (VBool True)"
    for es state bindings
  proof
    fix e assume mem: "e \<in> set es"
    obtain t where tr: "translate enums e = Some t"
      using trusted member mem unfolding preservation_trust_iff by (meson not_None_eq subsetD)
    have "smtEval (correlate_model s state) (correlate_env bindings) t = Some (SBool True)"
      using translate_soundness_standalone[OF holds[OF mem] tr wf reserved] by simp
    then show "\<exists>t. translate enums e = Some t \<and>
                    smtEval (correlate_model s state) (correlate_env bindings) t = Some (SBool True)"
      using tr by blast
  qed
  have state_set: "set (stateAssumptions ir) \<subseteq> set (preservationAssumptions op ir)"
    by (auto simp: preservationAssumptions_def)
  have pre_set: "set (operationRequires op) \<subseteq>
                  set (preservationAssumptions op ir)"
    by (auto simp: preservationAssumptions_def)
  have post_set: "set (factBodies ir) \<subseteq> set (preservationAssumptions op ir)"
    by (auto simp: preservationAssumptions_def stateAssumptions_def)
  note initial = translated_all[OF state_set pre_rules]
  note inputs = translated_all[OF pre_set requirements]
  note outputs = translated_all[OF post_set post_facts]
  obtain t where target: "translate enums (invariantBody ivd) = Some t"
    using trusted unfolding preservation_trust_iff by (meson not_None_eq)
  have result: "smtEval (correlate_model s post) [] t = Some (SBool b)"
    using translate_soundness_standalone[OF target_eval target wf reserved] by simp
  have violation: "(\<exists>t. translate enums (invariantBody ivd) = Some t \<and>
                     smtEval (correlate_model s post) [] (TNot t) =
                       Some (SBool True)) \<longleftrightarrow> \<not> b"
    by (simp add: target result)
  show ?thesis
    unfolding preservationCounterexample_def
    using initial inputs outputs step violation by auto
qed

text \<open>Absence of a counterexample is sufficient only when the searched
  models include the transition under discussion. A timeout or a missing
  transition supplies no such premise.\<close>

corollary preservation_from_no_counterexample:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and pre_rules: "\<And>e. e \<in> set (stateAssumptions ir) \<Longrightarrow>
                        eval fs ps fuel s st [] e = Some (VBool True)"
      and requirements: "\<And>e. e \<in> set (operationRequires op) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and post_facts: "\<And>e. e \<in> set (factBodies ir) \<Longrightarrow>
                         eval fs ps fuel s post [] e = Some (VBool True)"
      and step: "transition (operationEnsures op) (correlate_model s st)
                       (correlate_model s post) (correlate_env env)"
      and target_eval: "eval fs ps fuel s post [] (invariantBody ivd) = Some (VBool b)"
      and covered: "(correlate_model s st, correlate_model s post, correlate_env env) \<in> models"
      and unsat: "\<And>m p a. (m, p, a) \<in> models \<Longrightarrow>
                           \<not> preservationCounterexample transition enums op ivd ir m p a"
  shows "b"
  using translated_preservation_counterexample[where transition=transition,
          OF trusted wf reserved pre_rules requirements post_facts step target_eval]
        unsat[OF covered] by blast

definition trueIn ::
  "String.literal list \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> expr \<Rightarrow> bool"
where
  "trueIn enums m env e \<longleftrightarrow>
    (\<exists>t. translate enums e = Some t \<and> smtEval m env t = Some (SBool True))"

fun clauseHolds ::
  "(expr list \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env \<Rightarrow> bool)
   \<Rightarrow> String.literal list \<Rightarrow> smt_model \<Rightarrow> smt_model \<Rightarrow> smt_env
   \<Rightarrow> preservation_clause \<Rightarrow> bool"
where
  "clauseHolds step enums m p a (PreFacts fs) =
     list_all (trueIn enums m []) (map fctBody fs)"
| "clauseHolds step enums m p a (PostFacts fs) =
     list_all (trueIn enums p []) (map fctBody fs)"
| "clauseHolds step enums m p a (PreInvariants es) = list_all (trueIn enums m []) es"
| "clauseHolds step enums m p a (Preconditions es) = list_all (trueIn enums m a) es"
| "clauseHolds step enums m p a (StepWithFrame op) = step (operationEnsures op) m p a"
| "clauseHolds step enums m p a (NegatedPost ivd) =
     (\<exists>t. translate enums (invariantBody ivd) = Some t \<and>
          smtEval p [] (TNot t) = Some (SBool True))"

lemma plan_iff_counterexample:
  "list_all (clauseHolds step enums m p a) (preservationPlan op ivd ir)
    \<longleftrightarrow> preservationCounterexample step enums op ivd ir m p a"
  by (auto simp: preservationPlan_def preservationCounterexample_def stateAssumptions_def
                 factBodies_def list_all_iff trueIn_def)

text \<open>The bridge must preserve each clause and cover the corresponding models.
  Solver soundness is needed only in the UNSAT direction. No inference is made
  from an undecided query or from failure to translate.\<close>

theorem preservation_from_reported_pass:
  assumes trusted: "trustPreservation enums op ivd ir = TlSound"
      and wf: "enums_wf s enums"
      and reserved: "builtins_reserved fs ps"
      and pre_rules: "\<And>e. e \<in> set (stateAssumptions ir) \<Longrightarrow>
                        eval fs ps fuel s st [] e = Some (VBool True)"
      and requirements: "\<And>e. e \<in> set (operationRequires op) \<Longrightarrow>
                        eval fs ps fuel s st env e = Some (VBool True)"
      and post_facts: "\<And>e. e \<in> set (factBodies ir) \<Longrightarrow>
                         eval fs ps fuel s post [] e = Some (VBool True)"
      and step: "transition (operationEnsures op) (correlate_model s st)
                       (correlate_model s post) (correlate_env env)"
      and target_eval: "eval fs ps fuel s post [] (invariantBody ivd) = Some (VBool b)"
      and covered: "(correlate_model s st, correlate_model s post, correlate_env env) \<in> models"
      and bridge: "\<And>m p a. (m, p, a) \<in> models \<Longrightarrow>
          list_all (clauseHolds transition enums m p a) (preservationPlan op ivd ir)
          \<Longrightarrow> encoded m p a"
      and solver: "raw = Some False \<Longrightarrow> \<forall>(m, p, a) \<in> models. \<not> encoded m p a"
      and passed: "checkVerdict True raw = Some True"
  shows "b"
proof -
  have absent: "\<And>m p a. (m, p, a) \<in> models \<Longrightarrow>
                         \<not> preservationCounterexample transition enums op ivd ir m p a"
    using solver[OF counterexample_pass_iff[THEN iffD1, OF passed]] bridge
    by (auto simp: plan_iff_counterexample)
  show ?thesis
    by (rule preservation_from_no_counterexample[OF trusted wf reserved pre_rules requirements
                                                   post_facts step target_eval covered absent])
qed

end
