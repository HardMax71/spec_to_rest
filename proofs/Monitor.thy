theory Monitor
  imports Main
begin

datatype stage = Waiting | Reached | Missed

fun observe :: "stage \<Rightarrow> bool \<Rightarrow> bool \<Rightarrow> stage" where
  "observe Waiting guard goal = (if goal then Reached else if guard then Waiting else Missed)"
| "observe Reached _ _ = Reached"
| "observe Missed _ _ = Missed"

fun progress :: "(nat \<Rightarrow> bool) \<Rightarrow> (nat \<Rightarrow> bool) \<Rightarrow> nat \<Rightarrow> stage" where
  "progress a b 0 = observe Waiting (a 0) (b 0)"
| "progress a b (Suc n) = observe (progress a b n) (a (Suc n)) (b (Suc n))"

lemma pending:
  "progress a b n = Waiting \<longleftrightarrow> (\<forall>i\<le>n. a i \<and> \<not>b i)"
proof (induction n)
  case 0
  then show ?case by simp
next
  case (Suc n)
  then show ?case by (cases "progress a b n") (auto simp: le_Suc_eq)
qed

lemma reached_step:
  "observe s a b = Reached \<longleftrightarrow> s = Reached \<or> s = Waiting \<and> b"
  by (cases s) auto

lemma through_suc:
  "(\<exists>i\<le>Suc n. P i) \<longleftrightarrow> ((\<exists>i\<le>n. P i) \<or> P (Suc n))"
  by (auto simp: le_Suc_eq)

lemma reached:
  "progress a b n = Reached \<longleftrightarrow> (\<exists>i\<le>n. b i \<and> (\<forall>j<i. a j \<and> \<not>b j))"
proof (induction n)
  case 0
  then show ?case by simp
next
  case (Suc n)
  show ?case by (simp only: progress.simps(2) reached_step pending through_suc Suc.IH less_Suc_eq_le conj_commute)
qed

theorem until_monitor:
  "(\<exists>n. progress a b n = Reached) \<longleftrightarrow> (\<exists>i. b i \<and> (\<forall>j<i. a j))"
proof
  assume "\<exists>n. progress a b n = Reached"
  then show "\<exists>i. b i \<and> (\<forall>j<i. a j)" by (auto simp: reached)
next
  assume "\<exists>i. b i \<and> (\<forall>j<i. a j)"
  then obtain i where i: "b i" "\<forall>j<i. a j" by blast
  let ?k = "LEAST k. b k"
  have first: "b ?k" using i(1) by (rule LeastI)
  have bound: "?k \<le> i" using i(1) by (rule Least_le)
  have prior: "\<forall>j<?k. a j \<and> \<not>b j"
  proof (intro allI impI)
    fix j assume j: "j < ?k"
    have "j < i" by (rule less_le_trans[OF j bound])
    then have "a j" using i(2) by blast
    moreover have "\<not>b j" using j by (rule not_less_Least)
    ultimately show "a j \<and> \<not>b j" by (rule conjI)
  qed
  show "\<exists>n. progress a b n = Reached"
    by (rule exI[of _ ?k], rule reached[THEN iffD2], rule exI[of _ ?k],
        rule conjI[OF order_refl], rule conjI[OF first prior])
qed

text \<open>The extra pulse changes on every accepted step, including a retry that leaves
the positions unchanged. At a terminal state the successor is the same position.
The next action is therefore always enabled. Weak fairness of that action gives
unbounded progress without requiring fairness of any individual input.\<close>

lemma visits_all:
  fixes ticks :: "nat \<Rightarrow> nat"
  assumes start: "ticks 0 = 0"
    and step: "\<And>n. ticks (Suc n) \<le> Suc (ticks n)"
    and progress: "\<And>i. \<exists>n. i \<le> ticks n"
  shows "surj ticks"
  unfolding surj_def
proof (rule allI)
  fix i
  let ?n = "LEAST n. i \<le> ticks n"
  have lower: "i \<le> ticks ?n" by (rule LeastI_ex[OF progress])
  show "\<exists>n. i = ticks n"
  proof (rule exI[of _ ?n], rule antisym[OF lower])
    show "ticks ?n \<le> i"
    proof (cases ?n)
      case 0
      then show ?thesis using start by simp
    next
      case (Suc k)
      then have "k < ?n" by simp
      then have "\<not> i \<le> ticks k" by (rule not_less_Least)
      then show ?thesis using step[of k] Suc by simp
    qed
  qed
qed

theorem stuttering_monitor:
  assumes "surj ticks"
  shows "(\<exists>n. progress a b (ticks n) = Reached) \<longleftrightarrow> (\<exists>i. b i \<and> (\<forall>j<i. a j))"
  using assms until_monitor[of a b] unfolding surj_def by metis

datatype obligation = Safety | Eventual

definition obligation_of :: "bool \<Rightarrow> obligation" where
  "obligation_of every = (if every then Eventual else Safety)"

definition recover_verdict :: "bool \<Rightarrow> bool \<Rightarrow> bool \<Rightarrow> bool" where
  "recover_verdict every negated result = ((if every then result else \<not>result) \<noteq> negated)"

definition checked_paths :: "obligation \<Rightarrow> 'p set \<Rightarrow> ('p \<Rightarrow> nat \<Rightarrow> stage) \<Rightarrow> bool" where
  "checked_paths task paths monitor = (case task of
     Eventual \<Rightarrow> (\<forall>p\<in>paths. \<exists>n. monitor p n = Reached)
   | Safety \<Rightarrow> (\<forall>p\<in>paths. \<forall>n. monitor p n \<noteq> Reached))"

theorem until_translation:
  "recover_verdict every negated
     (checked_paths (obligation_of every) paths (\<lambda>p. progress (a p) (b p))) =
   ((if every then (\<forall>p\<in>paths. \<exists>i. b p i \<and> (\<forall>j<i. a p j))
     else (\<exists>p\<in>paths. \<exists>i. b p i \<and> (\<forall>j<i. a p j))) \<noteq> negated)"
  by (cases every) (simp_all add: recover_verdict_def checked_paths_def obligation_of_def until_monitor)

definition next_stage :: "bool \<Rightarrow> nat \<Rightarrow> stage" where
  "next_stage b n = (if n = 0 then Waiting else observe Waiting False b)"

lemma next_hits: "(\<exists>n. next_stage b n = Reached) \<longleftrightarrow> b"
  unfolding next_stage_def by (cases b) auto

theorem next_translation:
  "recover_verdict every negated
     (checked_paths (obligation_of every) paths (\<lambda>p. next_stage (goal p (1::nat)))) =
   ((if every then (\<forall>p\<in>paths. goal p 1) else (\<exists>p\<in>paths. goal p 1)) \<noteq> negated)"
  by (cases every) (simp_all add: recover_verdict_def checked_paths_def obligation_of_def next_hits)

end
