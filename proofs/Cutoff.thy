theory Cutoff
  imports Population
begin

definition holds_unit :: "nat list \<Rightarrow> demand \<Rightarrow> nat \<Rightarrow> bool" where
  "holds_unit cap u i \<longleftrightarrow> u ! i \<noteq> replicate (length cap) 0"

definition holders :: "nat list \<Rightarrow> demand \<Rightarrow> nat list \<Rightarrow> nat list" where
  "holders cap u xs = filter (holds_unit cap u) xs"

definition permitted :: "nat list \<Rightarrow> demand \<Rightarrow> nat list \<Rightarrow> nat \<Rightarrow> nat \<Rightarrow> bool" where
  "permitted cap u h i j \<longleftrightarrow>
    (\<forall>k \<in> set [0..<length cap]. load_at u h k + u ! j ! k \<le> cap ! k + u ! i ! k)"

definition can_advance :: "flow_table \<Rightarrow> nat list \<Rightarrow> demand \<Rightarrow> nat list \<Rightarrow> nat \<Rightarrow> bool" where
  "can_advance g cap u h i \<longleftrightarrow> (\<exists>j \<in> set (snd (snd (g ! i))). permitted cap u h i j)"

definition splits_of :: "nat list \<Rightarrow> (nat list \<times> nat list) list" where
  "splits_of h = map (\<lambda>k. (take k h, drop k h)) [0..<Suc (length h)]"

definition closed_row :: "flow_table \<Rightarrow> nat list \<Rightarrow> demand \<Rightarrow> nat list list \<Rightarrow> nat list \<Rightarrow> bool" where
  "closed_row g cap u rows h \<longleftrightarrow>
    (\<forall>(a, b) \<in> set (splits_of h). \<forall>i \<in> set [0..<length g].
       let rest = drop (length (holders cap u [i])) b in
       b = holders cap u [i] @ rest \<longrightarrow>
       (\<forall>j \<in> set (snd (snd (g ! i))). permitted cap u h i j \<longrightarrow>
         a @ holders cap u [j] @ rest \<in> set rows))"

definition cutoff_ok :: "flow_table \<Rightarrow> nat list \<Rightarrow> demand \<Rightarrow> nat list list \<Rightarrow> bool" where
  "cutoff_ok g cap u rows \<longleftrightarrow>
    length g = length u \<and> u ! 0 = replicate (length cap) 0 \<and> [] \<in> set rows \<and>
    (\<forall>i \<in> set [0..<length g]. graph_final g i \<or> can_advance g cap u [] i) \<and>
    (\<forall>h \<in> set rows. (h = [] \<or> (\<exists>i \<in> set h. can_advance g cap u h i)) \<and>
       closed_row g cap u rows h)"

lemma same_load:
  assumes "k < length cap"
  shows "load_at u (holders cap u xs) k = load_at u xs k"
  using assms unfolding holders_def holds_unit_def load_at_def
  by (induction xs) auto

lemma allowed_update:
  "permitted cap u (holders cap u (p @ i # q)) i j \<longleftrightarrow>
    (\<forall>k < length cap. load_at u (p @ j # q) k \<le> cap ! k)"
  unfolding permitted_def
  by (auto simp: same_load simp del: upt_Suc) (auto simp: load_at_def ac_simps)

lemma split_exists: "(a, b) \<in> set (splits_of (a @ b))"
  unfolding splits_of_def by (auto intro!: image_eqI[where x="length a"])

lemma holders_step:
  assumes closed: "closed_row g cap u rows (holders cap u xs)"
    and move: "pool_step g cap u xs ys"
  shows "holders cap u ys \<in> set rows"
proof -
  obtain p i j q where x: "xs = p @ i # q" and y: "ys = p @ j # q"
    and step: "graph_step g i j" and valid: "valid_pool g cap u ys"
    using move unfolding pool_step_def by blast
  let ?a = "holders cap u p"
  let ?b = "holders cap u [i] @ holders cap u q"
  have split: "(?a, ?b) \<in> set (splits_of (holders cap u xs))"
    using split_exists[of ?a ?b] by (cases "holds_unit cap u i") (simp_all add: x holders_def)
  have inside: "i \<in> set [0..<length g]" and edge: "j \<in> set (snd (snd (g ! i)))"
    using step by (auto simp: graph_step_def)
  have permit: "permitted cap u (holders cap u xs) i j"
    using valid unfolding x y valid_pool_def allowed_update by simp
  note inst = bspec[OF closed[unfolded closed_row_def] split]
  have "?a @ holders cap u [j] @ holders cap u q \<in> set rows"
    using bspec[OF inst[unfolded case_prod_conv] inside] edge permit
    by (simp add: Let_def)
  thus ?thesis by (cases "holds_unit cap u j") (simp_all add: y holders_def)
qed

lemma cutoff_progress:
  assumes ok: "table_ok g" and safe: "cutoff_ok g cap u rows" and valid: "valid_pool g cap u xs"
    and member: "holders cap u xs \<in> set rows"
    and unfinished: "\<exists>i \<in> set xs. \<not> graph_final g i"
  shows "\<exists>ys. pool_step g cap u xs ys"
proof -
  have "\<exists>i \<in> set xs. can_advance g cap u (holders cap u xs) i"
  proof (cases "holders cap u xs = []")
    case True
    then show ?thesis using safe unfinished valid unfolding cutoff_ok_def valid_pool_def by auto
  next
    case False
    then have "\<exists>i \<in> set (holders cap u xs). can_advance g cap u (holders cap u xs) i"
      using safe member unfolding cutoff_ok_def by blast
    then show ?thesis by (auto simp: holders_def)
  qed
  then obtain p i j q where x: "xs = p @ i # q" and edge: "j \<in> set (snd (snd (g ! i)))"
    and move: "permitted cap u (holders cap u xs) i j"
    unfolding can_advance_def by (auto dest: split_list)
  have step: "graph_step g i j" using valid edge by (auto simp: x valid_pool_def graph_step_def)
  show ?thesis unfolding x
    by (rule valid_move[OF ok valid[unfolded x] step]) (use move in \<open>simp add: x allowed_update\<close>)
qed

theorem cutoff_completion:
  assumes ok: "table_ok g" and safe: "cutoff_ok g cap u rows"
    and path: "run_steps (pool_step g cap u) (replicate m 0) n ys"
    and stop: "\<not> (\<exists>zs. pool_step g cap u ys zs)"
  shows "(\<forall>i \<in> set ys. graph_final g i) \<and> n \<le> m * fst (g ! 0)"
proof -
  let ?inv = "\<lambda>xs. valid_pool g cap u xs \<and> holders cap u xs \<in> set rows"
  have init: "?inv (replicate m 0)"
    using ok safe unfolding cutoff_ok_def table_ok_def valid_pool_def load_at_def holders_def holds_unit_def
    by (auto simp: set_replicate_conv_if sum_list_replicate filter_replicate)
  have keep: "?inv b" if "?inv a" "pool_step g cap u a b" for a b
  proof -
    have "closed_row g cap u rows (holders cap u a)" using that safe unfolding cutoff_ok_def by blast
    then show ?thesis using holders_step[OF _ that(2)] that(2)[unfolded pool_step_def] by blast
  qed
  have final: "?inv ys" using path init
  proof (induction rule: run_steps.induct)
    case empty
    then show ?case by assumption
  next
    case (more x y n z)
    then show ?case using keep[of x y] by blast
  qed
  have "n + pool_rank g ys \<le> pool_rank g (replicate m 0)"
    by (rule rank_bound[OF path pool_decreases[OF ok]])
  with final cutoff_progress[OF ok safe] stop show ?thesis
    by (auto simp: pool_rank_def sum_list_replicate)
qed

end
