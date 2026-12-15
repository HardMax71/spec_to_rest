theory Host
  imports Population
begin

text \<open>The host reads the current aggregate at the point of commit.
The old and new contributions belong to the same case. Other cases
need not share its representation or be loaded by the application.\<close>

definition reserve :: "nat \<Rightarrow> nat \<Rightarrow> nat \<Rightarrow> nat \<Rightarrow> nat option" where
  "reserve cap used old new =
    (if old \<le> used \<and> used \<le> cap \<and> used - old + new \<le> cap
     then Some (used - old + new) else None)"

lemma exact_replacement:
  assumes "load_at u (p @ i # q) k \<le> limit"
  shows "reserve limit (load_at u (p @ i # q) k) (u ! i ! k) (u ! j ! k) =
    (if load_at u (p @ j # q) k \<le> limit then Some (load_at u (p @ j # q) k) else None)"
  using assms by (simp add: reserve_def load_at_def add_ac)

theorem guarded_commit:
  assumes valid: "valid_pool g cap u (p @ i # q)"
    and step: "graph_step g i j" and ok: "table_ok g"
  shows "(\<forall>k < length cap.
         reserve (cap ! k) (load_at u (p @ i # q) k) (u ! i ! k) (u ! j ! k) \<noteq> None)
       \<longleftrightarrow> pool_step g cap u (p @ i # q) (p @ j # q)"
proof -
  have replace: "k < length cap \<Longrightarrow>
      (reserve (cap ! k) (load_at u (p @ i # q) k) (u ! i ! k) (u ! j ! k) \<noteq> None)
       \<longleftrightarrow> load_at u (p @ j # q) k \<le> cap ! k" for k
  proof -
    assume "k < length cap"
    hence bound: "load_at u (p @ i # q) k \<le> cap ! k"
      using valid unfolding valid_pool_def by blast
    show ?thesis by (simp add: exact_replacement[OF bound])
  qed
  have moves: "(\<forall>k < length cap.
         reserve (cap ! k) (load_at u (p @ i # q) k) (u ! i ! k) (u ! j ! k) \<noteq> None)
       \<longleftrightarrow> (\<forall>k < length cap. load_at u (p @ j # q) k \<le> cap ! k)"
    using replace by blast
  have target: "j < length g" using step checked_row[OF ok] unfolding graph_step_def by blast
  show ?thesis
    unfolding moves pool_step_def
    using valid target step unfolding valid_pool_def graph_step_def by auto
qed

lemma double_booking_if_totals_are_stale:
  "reserve 1 0 0 1 = Some 1 \<and> reserve 1 1 0 1 = None"
  by (simp add: reserve_def)

text \<open>Identities include the case key. A confirmed commit records
state, command identity and ordered requests in the same logical step.
Conflicts and repeated commands leave all three unchanged.\<close>

type_synonym ('s,'id,'r) image = "'s \<times> 'id set \<times> 'r list"

fun publish :: "('s \<Rightarrow> 'e \<Rightarrow> ('s \<times> 'r list) option) \<Rightarrow>
    bool \<Rightarrow> 'id \<Rightarrow> 'e \<Rightarrow> ('s,'id,'r) image \<Rightarrow> ('s,'id,'r) image" where
  "publish step current token e (s,seen,work) =
    (if current \<and> token \<notin> seen then
       (case step s e of None \<Rightarrow> (s,seen,work)
        | Some (t,rs) \<Rightarrow> (t,insert token seen,work @ rs))
     else (s,seen,work))"

lemma stale_no_publication: "publish step False token e x = x"
  by (cases x rule: prod_cases3) simp

lemma retry_after_commit:
  assumes changed: "publish step current token e x \<noteq> x"
  shows "publish step again token f (publish step current token e x) = publish step current token e x"
  using changed by (cases x rule: prod_cases3) (auto split: if_splits option.splits prod.splits)

lemma publication_keeps_history:
  assumes "publish step current token e (s,seen,work) = (t,more,pending)"
  shows "seen \<subseteq> more \<and> (\<exists>suffix. pending = work @ suffix)"
  using assms by (auto split: if_splits option.splits prod.splits)

lemma migration_preserves_load:
  assumes "\<And>i. i \<in> set xs \<Longrightarrow> new ! (translate i) = old ! i"
  shows "load_at new (map translate xs) k = load_at old xs k"
  using assms by (induction xs) (auto simp: load_at_def)

end
