theory Expectations
  imports Native
begin

text \<open>All comparisons of the same two operands must agree on their order.
Different members of the same enumeration are distinct. No assumptions about
how arithmetic or policies are evaluated are needed for branch selection.\<close>

type_synonym valuation = "expr \<Rightarrow> int"

definition distinct_members :: "valuation \<Rightarrow> bool" where
  "distinct_members v \<longleftrightarrow> (\<forall>t x y. v (Member t x) = v (Member t y) \<longrightarrow> x = y)"

datatype relation3 = Below | EqualTo | Above

fun compare_values :: "int \<Rightarrow> int \<Rightarrow> relation3" where
  "compare_values a b = (if a < b then Below else if a = b then EqualTo else Above)"

definition accepts :: "string \<Rightarrow> relation3 \<Rightarrow> bool" where
  "accepts opn c = (if opn = ''=='' then c = EqualTo
    else if opn = ''!='' then c \<noteq> EqualTo
    else if opn = ''<'' then c = Below
    else if opn = ''<='' then c \<noteq> Above
    else if opn = ''>'' then c = Above
    else opn = ''>='' \<and> c \<noteq> Below)"

fun holds :: "valuation \<Rightarrow> comparison \<Rightarrow> bool" where
  "holds v (x,opn,y) = accepts opn (compare_values (v x) (v y))"

abbreviation passes :: "valuation \<Rightarrow> test \<Rightarrow> bool" where
  "passes v \<equiv> guard_holds (holds v)"

type_synonym fact = "bool \<times> comparison"

fun different :: "expr \<Rightarrow> expr \<Rightarrow> bool" where
  "different (Member t a) (Member u b) = (t = u \<and> a \<noteq> b)"
| "different _ _ = False"

lemma distinct_values:
  "distinct_members v \<Longrightarrow> different a b \<Longrightarrow> v a \<noteq> v b"
  by (cases a; cases b; auto simp: distinct_members_def)

fun reversed :: "relation3 \<Rightarrow> relation3" where
  "reversed Below = Above"
| "reversed EqualTo = EqualTo"
| "reversed Above = Below"

lemma reverse_comparison: "compare_values y x = reversed (compare_values x y)"
  by auto

fun entails :: "fact \<Rightarrow> bool \<Rightarrow> comparison \<Rightarrow> bool" where
  "entails (sign,x,opn,y) goal (a,cmp,b) =
     (if x = a \<and> y = b then
       list_all (\<lambda>c. accepts opn c = sign \<longrightarrow> accepts cmp c = goal) [Below, EqualTo, Above]
     else x = b \<and> y = a \<and>
       list_all (\<lambda>c. accepts opn c = sign \<longrightarrow> accepts cmp (reversed c) = goal) [Below, EqualTo, Above])"

fun true_fact :: "valuation \<Rightarrow> fact \<Rightarrow> bool" where
  "true_fact v (sign,g) = (holds v g = sign)"

lemma entails_sound:
  assumes "true_fact v f" "entails f goal g"
  shows "holds v g = goal"
proof -
  obtain sign x opn y a cmp b where f: "f = (sign,x,opn,y)" and g: "g = (a,cmp,b)"
    by (cases f; cases g; auto)
  show ?thesis
    using assms reverse_comparison[of "v b" "v a"]
    by (cases "compare_values (v a) (v b)"; auto simp: f g simp del: compare_values.simps split: if_splits)
qed

fun known_value :: "fact list \<Rightarrow> expr \<Rightarrow> expr" where
  "known_value [] a = a"
| "known_value ((sign,x,opn,y) # fs) a =
    (if sign \<and> opn = ''=='' \<and> x = a then y else known_value fs a)"

lemma value_preserved:
  "list_all (true_fact v) fs \<Longrightarrow> v (known_value fs a) = v a"
  by (induction fs a rule: known_value.induct) (auto split: if_splits simp: accepts_def[of "''==''"])

fun derived :: "fact list \<Rightarrow> bool \<Rightarrow> comparison \<Rightarrow> bool" where
  "derived fs goal (a,cmp,b) =
     (list_ex (\<lambda>f. entails f goal (a,cmp,b)) fs \<or>
       (different (known_value fs a) (known_value fs b) \<and>
        accepts cmp Below = goal \<and> accepts cmp Above = goal))"

lemma derived_sound:
  assumes distinct: "distinct_members v" and facts: "list_all (true_fact v) fs"
    and known: "derived fs goal g"
  shows "holds v g = goal"
proof (cases "list_ex (\<lambda>f. entails f goal g) fs")
  case True
  with facts show ?thesis unfolding list_ex_iff list_all_iff using entails_sound by blast
next
  case False
  obtain a cmp b where g: "g = (a,cmp,b)" by (cases g; auto)
  with False known have "different (known_value fs a) (known_value fs b)" by simp
  then have "v (known_value fs a) \<noteq> v (known_value fs b)" by (rule distinct_values[OF distinct])
  then have "v a \<noteq> v b" by (simp add: value_preserved[OF facts])
  with False known show ?thesis by (auto simp: g split: if_splits)
qed

fun forced :: "fact list \<Rightarrow> bool \<Rightarrow> test \<Rightarrow> bool" where
  "forced fs goal (Guard g) = derived fs goal g"
| "forced fs goal (Unless gs) =
    (if goal then list_ex (derived fs False) gs else list_all (derived fs True) gs)"

lemma forced_sound:
  assumes "distinct_members v" "list_all (true_fact v) fs" "forced fs goal t"
  shows "passes v t = goal"
  using assms(3) derived_sound[OF assms(1,2)]
  by (cases t; cases goal; simp only: forced.simps guard_holds.simps if_True if_False list_ex_iff list_all_iff; blast)

text \<open>A row can be skipped if one test is impossible. Otherwise it must
return the requested action, including every request in order. If exactly one
test is undecided, the next row may assume that test failed.\<close>

fun failure_facts :: "test list \<Rightarrow> fact list" where
  "failure_facts [Guard g] = [(False,g)]"
| "failure_facts [Unless gs] = map (Pair True) gs"
| "failure_facts _ = []"

lemma failure_sound:
  "\<not> list_all (passes v) ts \<Longrightarrow> list_all (true_fact v) (failure_facts ts)"
  by (induction ts rule: failure_facts.induct) (auto simp: list_all_iff)

fun agrees :: "clause list \<Rightarrow> route \<Rightarrow> fact list \<Rightarrow> result \<Rightarrow> result \<Rightarrow> bool" where
  "agrees [] r fs want d = (want = d)"
| "agrees (Branch s ts a # cs) r fs want d =
   (if r \<noteq> s \<or> list_ex (forced fs False) ts then agrees cs r fs want d
    else a = want \<and> (let rest = filter (\<lambda>t. \<not> forced fs True t) ts in
      rest = [] \<or> agrees cs r (failure_facts rest @ fs) want d))"

lemma agrees_sound:
  assumes distinct: "distinct_members v"
    and facts: "list_all (true_fact v) fs"
    and agreement: "agrees cs r fs want d"
  shows "dispatch cs r (passes v) d = want"
  using facts agreement
proof (induction cs arbitrary: fs)
  case Nil
  then show ?case by simp
next
  case (Cons c cs)
  obtain s ts a where c: "c = Branch s ts a" by (cases c; auto)
  have sound: "\<And>b t. forced fs b t \<Longrightarrow> passes v t = b"
    by (rule forced_sound[OF distinct Cons.prems(1)])
  show ?case
  proof (cases "r \<noteq> s \<or> list_ex (forced fs False) ts")
    case True
    then have "s \<noteq> r \<or> \<not> list_all (passes v) ts"
      using sound[of False] by (auto simp: list_ex_iff list_all_iff)
    with Cons True show ?thesis by (auto simp: c)
  next
    case possible: False
    let ?rest = "filter (\<lambda>t. \<not> forced fs True t) ts"
    show ?thesis
    proof (cases "list_all (passes v) ts")
      case True
      with possible Cons.prems show ?thesis by (simp add: c)
    next
      case False
      then have missing: "\<not> list_all (passes v) ?rest"
        using sound[of True] by (auto simp: list_all_iff)
      then have nonempty: "?rest \<noteq> []" by auto
      have "dispatch cs r (passes v) d = want"
      proof (rule Cons.IH[where fs="failure_facts ?rest @ fs"])
        show "list_all (true_fact v) (failure_facts ?rest @ fs)"
          using failure_sound[OF missing] Cons.prems(1) by (auto simp: list_all_iff)
        show "agrees cs r (failure_facts ?rest @ fs) want d"
          using Cons.prems possible nonempty by (simp add: c Let_def)
      qed
      with False show ?thesis by (simp add: c)
    qed
  qed
qed

fun is_claim :: "handler \<Rightarrow> bool" where
  "is_claim (Expect r gs a b) = True"
| "is_claim (Handle r ts a b) = False"

fun discharged :: "clause list \<Rightarrow> result \<Rightarrow> handler \<Rightarrow> bool" where
  "discharged cs d (Handle r ts a b) = True"
| "discharged cs d (Expect r gs a b) =
    (agrees cs r (map (Pair True) gs) a d \<and>
      (case b of None \<Rightarrow> True | Some alt \<Rightarrow> list_all (\<lambda>g. agrees cs r [(False,g)] alt d) gs))"

definition checked_claims :: "handler list \<Rightarrow> string \<Rightarrow> bool" where
  "checked_claims rs reason = list_all (discharged (lower rs) (Reject reason)) rs"

definition asserts :: "handler list \<Rightarrow> route \<Rightarrow> valuation \<Rightarrow> result \<Rightarrow> bool" where
  "asserts rs r v want \<longleftrightarrow> (\<exists>gs a b. Expect r gs a b \<in> set rs \<and>
    (if list_all (holds v) gs then want = a else b = Some want))"

theorem expectations_sound:
  assumes checked: "checked_claims rs reason"
      and valid: "distinct_members v"
      and claim: "asserts rs r v want"
  shows "choose_rule rs r (passes v) (Reject reason) = want"
proof -
  obtain gs a b where member: "Expect r gs a b \<in> set rs"
    and goal: "if list_all (holds v) gs then want = a else b = Some want"
    using claim unfolding asserts_def by blast
  have agreement: "discharged (lower rs) (Reject reason) (Expect r gs a b)"
    using checked member unfolding checked_claims_def list_all_iff by blast
  show ?thesis
  proof (cases "list_all (holds v) gs")
    case True
    have facts: "list_all (true_fact v) (map (Pair True) gs)"
      using True by (simp add: list_all_iff)
    show ?thesis unfolding lowering_correct[symmetric]
      by (rule agrees_sound[OF valid facts]; use True goal agreement in simp)
  next
    case False
    then obtain g where g: "g \<in> set gs" "\<not> holds v g" by (auto simp: list_all_iff)
    then have facts: "list_all (true_fact v) [(False,g)]" by simp
    have "b = Some want" using False goal by simp
    then have "agrees (lower rs) r [(False,g)] want (Reject reason)"
      using agreement g by (auto simp: list_all_iff)
    then show ?thesis using agrees_sound[OF valid facts] lowering_correct by metis
  qed
qed

theorem selected_expectation:
  assumes selector: "selects arch code rs reason"
      and checked: "checked_claims rs reason"
      and valid: "distinct_members v"
      and claim: "asserts rs r v want"
      and bytes: "encode arch ops = code"
  shows "\<exists>k. execute ops (flags (lower rs) r (passes v)) False 0 = Some k \<and>
    k \<le> length (lower rs) \<and> actions (lower rs) (Reject reason) ! k = want"
  using selector bytes expectations_sound[OF checked valid claim]
  unfolding selects_def Let_def by metis

end
