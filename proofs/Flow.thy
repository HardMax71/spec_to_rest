theory Flow
  imports Main
begin

inductive run_steps :: "('a \<Rightarrow> 'a \<Rightarrow> bool) \<Rightarrow> 'a \<Rightarrow> nat \<Rightarrow> 'a \<Rightarrow> bool"
  for step where
    empty: "run_steps step x 0 x"
  | more: "step x y \<Longrightarrow> run_steps step y n z \<Longrightarrow> run_steps step x (Suc n) z"

lemma rank_bound:
  fixes rank :: "'a \<Rightarrow> nat"
  assumes path: "run_steps step x n y"
    and decreases: "\<And>a b. step a b \<Longrightarrow> rank b < rank a"
  shows "n + rank y \<le> rank x"
  using path by induction (auto dest: decreases)

lemma no_infinite_execution:
  fixes rank :: "'a \<Rightarrow> nat"
  assumes decreases: "\<And>a b. step a b \<Longrightarrow> rank b < rank a"
  shows "\<not> (\<forall>n::nat. step (f n) (f (Suc n)))"
proof
  assume chain: "\<forall>n::nat. step (f n) (f (Suc n))"
  have bound: "rank (f n) + n \<le> rank (f 0)" for n
  proof (induction n)
    case 0
    then show ?case by simp
  next
    case (Suc m)
    have "rank (f (Suc m)) < rank (f m)" using decreases chain by blast
    with Suc show ?case by arith
  qed
  show False using bound[of "Suc (rank (f 0))"] by arith
qed

lemma maximal_run_finishes:
  fixes rank :: "'a \<Rightarrow> nat"
  assumes path: "run_steps step x n y"
    and decreases: "\<And>a b. step a b \<Longrightarrow> rank b < rank a"
    and progress: "\<And>a. \<not> finish a \<Longrightarrow> \<exists>b. step a b"
    and maximal: "\<not> (\<exists>b. step y b)"
  shows "finish y \<and> n \<le> rank x"
  using rank_bound[OF path decreases] progress maximal by (auto, force)

fun batch :: "('s \<Rightarrow> 'e \<Rightarrow> ('s \<times> 'r list) option) \<Rightarrow> 's \<Rightarrow> 'e list \<Rightarrow> ('s \<times> 'r list) option"
where
  "batch step s [] = Some (s, [])"
| "batch step s (e # es) =
    (case step s e of None \<Rightarrow> None | Some (t, rs) \<Rightarrow>
      (case batch step t es of None \<Rightarrow> None | Some (u, rest) \<Rightarrow> Some (u, rs @ rest)))"

lemma batch_append:
  "batch step s (xs @ ys) =
    (case batch step s xs of None \<Rightarrow> None | Some (t, rs) \<Rightarrow>
      (case batch step t ys of None \<Rightarrow> None | Some (u, rest) \<Rightarrow> Some (u, rs @ rest)))"
  by (induction xs arbitrary: s) (auto split: option.splits prod.splits)

lemma rollback_failed_suffix:
  assumes "batch step s xs = Some (t, rs)" "batch step t ys = None"
  shows "batch step s (xs @ ys) = None"
  using assms by (simp add: batch_append)

end
