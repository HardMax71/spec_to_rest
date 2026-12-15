theory Temporal
  imports Main
begin

type_synonym model = "(nat list \<times> string list) list"

datatype formula = Label string | Neg formula | Both formula formula
  | NextStep bool formula | StrongUntil bool formula formula

definition states :: "model \<Rightarrow> nat list" where
  "states g = [0..<length g]"

definition succs :: "model \<Rightarrow> nat \<Rightarrow> nat list" where
  "succs g i = (let js = fst (g ! i) in if js = [] then [i] else js)"

definition pre :: "model \<Rightarrow> bool \<Rightarrow> nat set \<Rightarrow> nat \<Rightarrow> bool" where
  "pre g universal X i = (if universal then (\<forall>j \<in> set (succs g i). j \<in> X)
                         else (\<exists>j \<in> set (succs g i). j \<in> X))"

definition advance :: "model \<Rightarrow> bool \<Rightarrow> nat set \<Rightarrow> nat set \<Rightarrow> nat set \<Rightarrow> nat set" where
  "advance g u A B X = {i \<in> set (states g). i \<in> B \<or> i \<in> A \<and> pre g u X i}"

lemma mono_advance: "mono (advance g u A B)"
  unfolding mono_def advance_def pre_def by auto

primrec meaning :: "model \<Rightarrow> formula \<Rightarrow> nat set" where
  "meaning g (Label p) = {i \<in> set (states g). p \<in> set (snd (g ! i))}"
| "meaning g (Neg a) = set (states g) - meaning g a"
| "meaning g (Both a b) = meaning g a \<inter> meaning g b"
| "meaning g (NextStep u a) = {i \<in> set (states g). pre g u (meaning g a) i}"
| "meaning g (StrongUntil u a b) = lfp (advance g u (meaning g a) (meaning g b))"

fun settle :: "nat \<Rightarrow> (nat list \<Rightarrow> nat list) \<Rightarrow> nat list \<Rightarrow> nat list option" where
  "settle 0 f xs = None"
| "settle (Suc k) f xs = (let ys = f xs in if ys = xs then Some xs else settle k f ys)"

lemma settle_correct:
  assumes mono: "mono F"
    and step: "\<And>xs. set (f xs) = F (set xs)"
    and start: "set xs \<subseteq> lfp F"
    and result: "settle k f xs = Some ys"
  shows "set ys = lfp F"
  using start result
proof (induction k arbitrary: xs)
  case 0
  then show ?case by simp
next
  case (Suc k)
  show ?case
  proof (cases "f xs = xs")
    case True
    have "F (set xs) \<subseteq> set xs" using step[of xs] True by simp
    hence "lfp F \<subseteq> set xs" by (rule lfp_lowerbound)
    moreover have "ys = xs" using True Suc.prems(2) by simp
    ultimately show ?thesis using Suc.prems(1) by blast
  next
    case False
    have "set (f xs) \<subseteq> lfp F"
      using monoD[OF mono Suc.prems(1)] lfp_unfold[OF mono] step[of xs] by blast
    moreover have "settle k f (f xs) = Some ys"
      using Suc.prems(2) False by (simp add: Let_def)
    ultimately show ?thesis by (rule Suc.IH)
  qed
qed

definition grow :: "model \<Rightarrow> bool \<Rightarrow> nat list \<Rightarrow> nat list \<Rightarrow> nat list \<Rightarrow> nat list" where
  "grow g u a b xs = filter (\<lambda>i. i \<in> set b \<or> i \<in> set a \<and> pre g u (set xs) i) (states g)"

lemma grow_step: "set (grow g u a b xs) = advance g u (set a) (set b) (set xs)"
  by (auto simp: grow_def advance_def)

fun checked :: "model \<Rightarrow> formula \<Rightarrow> nat list option" where
  "checked g (Label p) = Some (filter (\<lambda>i. p \<in> set (snd (g ! i))) (states g))"
| "checked g (Neg a) = map_option (\<lambda>xs. filter (\<lambda>i. i \<notin> set xs) (states g)) (checked g a)"
| "checked g (Both a b) = (case (checked g a, checked g b) of
     (Some xs, Some ys) \<Rightarrow> Some (filter (\<lambda>i. i \<in> set ys) xs) | _ \<Rightarrow> None)"
| "checked g (NextStep u a) = map_option (\<lambda>xs. filter (pre g u (set xs)) (states g)) (checked g a)"
| "checked g (StrongUntil u a b) = (case (checked g a, checked g b) of
     (Some xs, Some ys) \<Rightarrow> settle (Suc (length g)) (grow g u xs ys) [] | _ \<Rightarrow> None)"

theorem checked_sound:
  assumes "checked g p = Some xs"
  shows "set xs = meaning g p"
  using assms
proof (induction p arbitrary: xs)
  case (StrongUntil u a b)
  then obtain as bs where x: "checked g a = Some as" and y: "checked g b = Some bs"
    and r: "settle (Suc (length g)) (grow g u as bs) [] = Some xs"
    by (cases "checked g a"; cases "checked g b"; auto)
  have "set xs = lfp (advance g u (set as) (set bs))"
    by (rule settle_correct[OF mono_advance grow_step _ r]) simp
  thus ?case by (simp only: meaning.simps StrongUntil.IH(1)[OF x] StrongUntil.IH(2)[OF y])
qed (auto split: option.splits simp: set_eq_iff pre_def)

end
