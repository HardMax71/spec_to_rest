theory Symbolic_Check
  imports Decision
begin

definition action_if :: "bool \<Rightarrow> 'a \<Rightarrow> 'a option \<Rightarrow> 'a option" where
  "action_if holds a b = (if holds then Some a else b)"

fun selected :: "('r \<Rightarrow> bool) \<Rightarrow> ('g \<Rightarrow> bool) \<Rightarrow> ('r,'g,'a,'e) instruction list \<Rightarrow> 'a list" where
  "selected m p [] = []"
| "selected m p (Expect _ _ _ _ # rs) = selected m p rs"
| "selected m p (Handle r ts a b # rs) =
    (let rest = selected m p rs in if m r then
      (case action_if (list_all p ts) a b of None \<Rightarrow> rest | Some answer \<Rightarrow> answer # rest)
     else rest)"

theorem selected_dispatch:
  "(case selected (\<lambda>s. s = r) p rs of [] \<Rightarrow> d | a # _ \<Rightarrow> a) = dispatch (lower rs) r p d"
  by (induction rs rule: lower.induct)
    (auto simp: action_if_def Let_def split: option.splits)

text \<open>Observe each complete guard once. A failed conjunction has one answer,
regardless of which of its individual tests failed.\<close>

fun guard_probes :: "('r, 'g condition, 'a, 'g) instruction list \<Rightarrow> 'g condition list list" where
  "guard_probes [] = []"
| "guard_probes (Expect _ gs _ _ # rs) = map Guard gs # guard_probes rs"
| "guard_probes (Handle _ ts _ _ # rs) = ts # guard_probes rs"

lemma expectations_probed:
  "Expect r gs a b \<in> set rs \<Longrightarrow> map Guard gs \<in> set (guard_probes rs)"
  by (induction rs rule: guard_probes.induct) auto

lemma selected_agreement:
  assumes "\<And>gs. gs \<in> set (guard_probes rs) \<Longrightarrow> list_all p gs = list_all q gs"
  shows "selected m p rs = selected m q rs"
  using assms by (induction rs rule: guard_probes.induct)
    (auto simp: Let_def split: option.splits)

definition remaining :: "'x set \<Rightarrow> ('x \<Rightarrow> 's) \<Rightarrow> 'x list \<Rightarrow> 'x set" where
  "remaining D obs xs = {x \<in> D. \<forall>y\<in>set xs. obs x \<noteq> obs y}"

lemma block_class:
  "remaining D obs (y # xs) = {x \<in> remaining D obs xs. obs x \<noteq> obs y}"
  by (auto simp: remaining_def)

theorem covered_guards:
  assumes unsat: "remaining D obs xs = {}"
    and legal: "set xs \<subseteq> D"
    and determines: "\<And>x y g. x \<in> D \<Longrightarrow> y \<in> D \<Longrightarrow> obs x = obs y \<Longrightarrow> g \<in> set (guard_probes rules) \<Longrightarrow> list_all (p x) g = list_all (p y) g"
  shows "{selected m (p x) rules |x. x \<in> D} = {selected m (p x) rules |x. x \<in> set xs}"
proof (rule set_eqI, rule iffI)
  fix answers assume "answers \<in> {selected m (p x) rules |x. x \<in> D}"
  then obtain x where x: "x \<in> D" "answers = selected m (p x) rules" by blast
  obtain y where y: "y \<in> set xs" "obs x = obs y"
    using x unsat unfolding remaining_def by blast
  have good: "y \<in> D" using legal y by blast
  have "selected m (p x) rules = selected m (p y) rules"
    by (rule selected_agreement[OF determines[OF x(1) good y(2)]])
  then show "answers \<in> {selected m (p x) rules |x. x \<in> set xs}" using x y by blast
next
  fix answers assume "answers \<in> {selected m (p x) rules |x. x \<in> set xs}"
  then show "answers \<in> {selected m (p x) rules |x. x \<in> D}" using legal by blast
qed

text \<open>Use the backend's own negation and disjunction constructors. The empty
disjunction is false, which blocks the only class of a guard-free route.\<close>

definition exclude_region ::
  "('t \<Rightarrow> 't) \<Rightarrow> ('t list \<Rightarrow> 't) \<Rightarrow> ('t \<times> bool) list \<Rightarrow> 't" where
  "exclude_region neg any observed =
    any (map (\<lambda>(t, v). if v then neg t else t) observed)"

theorem exclude_region_correct:
  assumes neg: "\<And>t. eval (neg t) = (\<not> eval t)"
    and any: "\<And>ts. eval (any ts) = list_ex eval ts"
  shows "eval (exclude_region neg any observed) \<longleftrightarrow>
    map (\<lambda>(t, _). eval t) observed \<noteq> map snd observed"
  by (induction observed) (auto simp: exclude_region_def any neg list_ex_iff split: if_splits)

lemma block_valuation:
  fixes probes :: "'a list"
  assumes neg: "\<And>x t. eval x (neg t) = (\<not> eval x t)"
    and any: "\<And>x ts. eval x (any ts) = list_ex (eval x) ts"
  defines "signature \<equiv> \<lambda>x. map (eval x) probes"
  shows "{x \<in> remaining D signature xs.
    eval x (exclude_region neg any (map (\<lambda>t. (t,eval y t)) probes))} =
    remaining D signature (y # xs)"
proof -
  have truth: "eval x (exclude_region neg any ts) \<longleftrightarrow>
    map (\<lambda>(t,_). eval x t) ts \<noteq> map snd ts" for x ts
    by (rule exclude_region_correct, rule neg, rule any)
  show ?thesis by (simp only: block_class signature_def truth map_map comp_def case_prod_conv snd_conv)
qed

end
