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

type_synonym flow_table = "(nat \<times> bool \<times> nat list) list"

definition table_ok :: "flow_table \<Rightarrow> bool" where
  "table_ok g \<longleftrightarrow> g \<noteq> [] \<and>
    (\<forall>(r,f,js) \<in> set g. (f \<longleftrightarrow> js = []) \<and> (\<forall>j \<in> set js. j < length g \<and> fst (g ! j) < r))"

definition graph_step :: "flow_table \<Rightarrow> nat \<Rightarrow> nat \<Rightarrow> bool" where
  "graph_step g i j \<longleftrightarrow> i < length g \<and> j \<in> set (snd (snd (g ! i)))"

definition graph_final :: "flow_table \<Rightarrow> nat \<Rightarrow> bool" where
  "graph_final g i \<longleftrightarrow> i < length g \<and> fst (snd (g ! i))"

lemma checked_row:
  assumes "table_ok g" "i < length g"
  shows "(fst (snd (g ! i)) \<longleftrightarrow> snd (snd (g ! i)) = []) \<and>
    (\<forall>j \<in> set (snd (snd (g ! i))). j < length g \<and> fst (g ! j) < fst (g ! i))"
proof -
  obtain r f js where row: "g ! i = (r, f, js)" by (cases "g ! i") auto
  have "(r, f, js) \<in> set g" using nth_mem[OF assms(2)] by (simp add: row)
  with assms(1) show ?thesis unfolding table_ok_def by (auto simp: row)
qed

lemma graph_decreases:
  assumes "table_ok g" "graph_step g i j"
  shows "fst (g ! j) < fst (g ! i)"
  using assms checked_row unfolding graph_step_def by blast

lemma graph_finite:
  assumes "table_ok g"
  shows "\<not> (\<forall>n::nat. graph_step g (f n) (f (Suc n)))"
  by (rule no_infinite_execution[where rank="\<lambda>i. fst (g ! i)", OF graph_decreases[OF assms]])

lemma valid_destination:
  assumes ok: "table_ok g" and path: "run_steps (graph_step g) x n y" and start: "x < length g"
  shows "y < length g"
  using path start by induction (auto dest: checked_row[OF ok] simp: graph_step_def)

lemma graph_completion:
  assumes ok: "table_ok g" and path: "run_steps (graph_step g) 0 n y"
    and stop: "\<not> (\<exists>j. graph_step g y j)"
  shows "graph_final g y \<and> n \<le> fst (g ! 0)"
proof -
  have start: "0 < length g" using ok unfolding table_ok_def by simp
  have inside: "y < length g" by (rule valid_destination[OF ok path start])
  have end_node: "graph_final g y"
    using checked_row[OF ok inside] inside stop
    unfolding graph_step_def graph_final_def by auto
  have "n + fst (g ! y) \<le> fst (g ! 0)"
    by (rule rank_bound[where rank="\<lambda>i. fst (g ! i)", OF path graph_decreases[OF ok]])
  with end_node show ?thesis by auto
qed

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

text \<open>Number the committed versions in the store's serialization order.
Each proposal carries the version and bytes read by a worker and its event.
A conflict or refused proposal publishes no work.\<close>

fun install :: "('s \<Rightarrow> 'e \<Rightarrow> ('s \<times> 'r list) option) \<Rightarrow> nat \<Rightarrow> 's \<Rightarrow>
    (nat \<times> 's \<times> 'e) list \<Rightarrow> ('s \<times> 'r list \<times> (nat \<times> 'e) list)" where
  "install step n s [] = (s, [], [])"
| "install step n s ((v, old, e) # ps) =
    (if v = n \<and> old = s then
      (case step old e of None \<Rightarrow> install step n s ps
       | Some (t, rs) \<Rightarrow>
          (case install step (Suc n) t ps of
            (u, work, won) \<Rightarrow> (u, rs @ work, (v, e) # won)))
     else install step n s ps)"

theorem conditional_writes_serialize:
  assumes "install step n s proposals = (t, work, won)"
  shows "batch step s (map snd won) = Some (t, work) \<and>
         map fst won = [n..<n + length won]"
  using assms
proof (induction proposals arbitrary: n s t work won)
  case Nil
  then show ?case by simp
next
  case (Cons p ps)
  obtain v old e where p: "p = (v, old, e)" by (cases p) auto
  show ?case
  proof (cases "v = n \<and> old = s \<and> step s e \<noteq> None")
    case False
    then have "install step n s ps = (t, work, won)"
      using Cons.prems by (auto simp: p split: if_splits option.splits)
    then show ?thesis by (rule Cons.IH)
  next
    case True
    then obtain u rs where move: "step s e = Some (u, rs)" by auto
    obtain last rest wins where tail: "install step (Suc n) u ps = (last, rest, wins)"
      by (cases "install step (Suc n) u ps") auto
    have result: "last = t" "work = rs @ rest" "won = (n, e) # wins"
      using Cons.prems True by (auto simp: p move tail)
    show ?thesis using Cons.IH[OF tail] by (simp add: result move upt_conv_Cons del: upt_Suc)
  qed
qed

corollary at_most_one_winner_per_version:
  "install step n s proposals = (t, work, won) \<Longrightarrow> distinct (map fst won)"
  by (simp add: conditional_writes_serialize)

end
