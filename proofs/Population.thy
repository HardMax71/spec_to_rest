theory Population
  imports Flow
begin

type_synonym demand = "nat list list"

fun fits :: "nat list \<Rightarrow> nat list \<Rightarrow> bool" where
  "fits [] [] = True"
| "fits (x # xs) (y # ys) = (x \<le> y \<and> fits xs ys)"
| "fits _ _ = False"

lemma fits_nth:
  "fits xs ys \<Longrightarrow> k < length ys \<Longrightarrow> xs ! k \<le> ys ! k"
  by (induction xs ys arbitrary: k rule: fits.induct) (auto simp: nth_Cons split: nat.splits)

definition resources_ok :: "flow_table \<Rightarrow> nat list \<Rightarrow> demand \<Rightarrow> bool" where
  "resources_ok g cap u \<longleftrightarrow> length u = length g \<and> u ! 0 = replicate (length cap) 0 \<and>
    (\<forall>(node, row) \<in> set (zip g u). fits row cap \<and>
       (row = replicate (length cap) 0 \<or> (\<exists>j \<in> set (snd (snd node)). fits (u ! j) row)))"

definition load_at :: "demand \<Rightarrow> nat list \<Rightarrow> nat \<Rightarrow> nat" where
  "load_at u xs k = sum_list (map (\<lambda>i. u ! i ! k) xs)"

definition valid_pool :: "flow_table \<Rightarrow> nat list \<Rightarrow> demand \<Rightarrow> nat list \<Rightarrow> bool" where
  "valid_pool g cap u xs \<longleftrightarrow> (\<forall>i \<in> set xs. i < length g) \<and>
     (\<forall>k < length cap. load_at u xs k \<le> cap ! k)"

definition pool_step :: "flow_table \<Rightarrow> nat list \<Rightarrow> demand \<Rightarrow> nat list \<Rightarrow> nat list \<Rightarrow> bool" where
  "pool_step g cap u xs ys \<longleftrightarrow> valid_pool g cap u ys \<and>
    (\<exists>p i j q. xs = p @ i # q \<and> ys = p @ j # q \<and> graph_step g i j)"

definition pool_rank :: "flow_table \<Rightarrow> nat list \<Rightarrow> nat" where
  "pool_rank g xs = sum_list (map (\<lambda>i. fst (g ! i)) xs)"

lemma pool_decreases:
  assumes "table_ok g" "pool_step g cap u xs ys"
  shows "pool_rank g ys < pool_rank g xs"
  using assms unfolding pool_rank_def pool_step_def by (auto dest: graph_decreases)

theorem pool_finite:
  assumes "table_ok g"
  shows "\<not> (\<forall>n::nat. pool_step g cap u (f n) (f (Suc n)))"
  by (rule no_infinite_execution[OF pool_decreases[OF assms]])

lemma available:
  assumes res: "resources_ok g cap u" and i: "i < length g"
  shows "fits (u ! i) cap \<and>
     (u ! i = replicate (length cap) 0 \<or> (\<exists>j. graph_step g i j \<and> fits (u ! j) (u ! i)))"
proof -
  have "(g ! i, u ! i) \<in> set (zip g u)"
    using res i unfolding resources_ok_def by (auto simp: in_set_zip intro!: exI[where x=i])
  with res i show ?thesis unfolding resources_ok_def graph_step_def by auto
qed

lemma valid_move:
  assumes ok: "table_ok g" and valid: "valid_pool g cap u (p @ i # q)"
    and step: "graph_step g i j"
    and legal: "\<And>k. k < length cap \<Longrightarrow> load_at u (p @ j # q) k \<le> cap ! k"
  shows "\<exists>ys. pool_step g cap u (p @ i # q) ys"
proof -
  have inside: "j < length g" using step checked_row[OF ok] unfolding graph_step_def by blast
  have v: "valid_pool g cap u (p @ j # q)"
    using inside legal valid unfolding valid_pool_def by auto
  show ?thesis unfolding pool_step_def
    by (rule exI[where x="p @ j # q"], rule conjI, rule v, rule exI[where x=p],
        rule exI[where x=i], rule exI[where x=j], rule exI[where x=q], simp add: step)
qed

lemma fits_length: "fits xs ys \<Longrightarrow> length xs = length ys"
  by (induction xs ys rule: fits.induct) auto

lemma pool_progress:
  assumes ok: "table_ok g" and res: "resources_ok g cap u" and valid: "valid_pool g cap u xs"
    and open_case: "\<exists>i \<in> set xs. \<not> graph_final g i"
  shows "\<exists>ys. pool_step g cap u xs ys"
proof (cases "\<exists>i \<in> set xs. u ! i \<noteq> replicate (length cap) 0")
  case True
  then obtain i p q where holder: "u ! i \<noteq> replicate (length cap) 0" and xs: "xs = p @ i # q"
    by (auto dest: split_list)
  have i: "i < length g" using valid unfolding xs valid_pool_def by simp
  obtain j where step: "graph_step g i j" and fits: "fits (u ! j) (u ! i)"
    using available[OF res i] holder by blast
  have len: "length (u ! i) = length cap" using available[OF res i] fits_length by blast
  show ?thesis unfolding xs
  proof (rule valid_move[OF ok valid[unfolded xs] step])
    fix k assume k: "k < length cap"
    have "u ! j ! k \<le> u ! i ! k" by (rule fits_nth[OF fits]) (simp add: len k)
    then have "load_at u (p @ j # q) k \<le> load_at u xs k" unfolding load_at_def xs by simp
    thus "load_at u (p @ j # q) k \<le> cap ! k" using valid k unfolding valid_pool_def by force
  qed
next
  case False
  obtain i p q where unfinished: "\<not> graph_final g i" and xs: "xs = p @ i # q"
    using open_case by (auto dest: split_list)
  have i: "i < length g" using valid unfolding xs valid_pool_def by simp
  obtain j where step: "graph_step g i j"
    using checked_row[OF ok i] i unfinished unfolding graph_final_def graph_step_def by (cases "snd (snd (g ! i))") auto
  have j: "j < length g" using checked_row[OF ok i] step unfolding graph_step_def by auto
  show ?thesis unfolding xs
  proof (rule valid_move[OF ok valid[unfolded xs] step])
    fix k assume k: "k < length cap"
    have empty: "\<And>i. i \<in> set xs \<Longrightarrow> u ! i ! k = 0"
      using False k by auto
    have "load_at u (p @ j # q) k = u ! j ! k"
      using empty[unfolded xs] unfolding load_at_def by auto
    thus "load_at u (p @ j # q) k \<le> cap ! k"
      using available[OF res j] fits_nth[OF _ k] by simp
  qed
qed

theorem pool_completion:
  assumes ok: "table_ok g" and res: "resources_ok g cap u"
    and path: "run_steps (pool_step g cap u) (replicate m 0) n ys"
    and stop: "\<not> (\<exists>zs. pool_step g cap u ys zs)"
  shows "(\<forall>i \<in> set ys. graph_final g i) \<and> n \<le> m * fst (g ! 0)"
proof -
  have init: "valid_pool g cap u (replicate m 0)"
    using ok res unfolding valid_pool_def resources_ok_def table_ok_def load_at_def
    by (auto simp: set_replicate_conv_if sum_list_replicate)
  have valid: "valid_pool g cap u ys"
    using path init by (induction rule: run_steps.induct) (auto simp: pool_step_def)
  have "n + pool_rank g ys \<le> pool_rank g (replicate m 0)"
    by (rule rank_bound[OF path pool_decreases[OF ok]])
  with pool_progress[OF ok res valid] stop show ?thesis
    by (auto simp: pool_rank_def sum_list_replicate)
qed

end
