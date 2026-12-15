theory Journal
  imports Main
begin

text \<open>The index selects a previously accepted progress receipt. The
list is the projection of current credits, separate from the event log.
Zero denotes a reversed receipt and cannot be changed again.\<close>

lemma replace_quantity:
  fixes amounts :: "int list"
  assumes "i < length amounts"
  shows "sum_list (amounts[i := q]) = sum_list amounts - amounts ! i + q"
  using assms
proof (induction amounts arbitrary: i)
  case Nil
  then show ?case by simp
next
  case (Cons x xs)
  then show ?case by (cases i) (simp_all add: algebra_simps)
qed

inductive pending_book :: "int \<Rightarrow> int \<Rightarrow> int list \<Rightarrow> bool"
where
  issue: "0 < n \<Longrightarrow> pending_book n n []"
| progress: "pending_book n b xs \<Longrightarrow> 0 < k \<Longrightarrow> k < b \<Longrightarrow>
    pending_book n k (xs @ [b - k])"
| amend: "pending_book n b xs \<Longrightarrow> 0 < b + m - n \<Longrightarrow>
    pending_book m (b + m - n) xs"
| revise: "pending_book n b xs \<Longrightarrow> i < length xs \<Longrightarrow> 0 < xs ! i \<Longrightarrow>
    0 \<le> q \<Longrightarrow> 0 < b + xs ! i - q \<Longrightarrow>
    pending_book n (b + xs ! i - q) (xs[i := q])"

lemma balance_accounted:
  assumes "pending_book n b xs"
  shows "0 < b \<and> b + sum_list xs = n \<and> (\<forall>x\<in>set xs. 0 \<le> x)"
  using assms
proof induction
  case (issue n)
  then show ?case by simp
next
  case (progress n b xs k)
  then show ?case by (auto simp: algebra_simps)
next
  case (amend n b xs m)
  then show ?case by auto
next
  case (revise n b xs i q)
  have update: "sum_list (xs[i := q]) = sum_list xs - xs ! i + q"
    by (rule replace_quantity[OF revise.hyps(2)])
  have subset: "set (xs[i := q]) \<subseteq> insert q (set xs)" by (rule set_update_subset_insert)
  show ?case using update subset revise by auto
qed

lemma reversal_restores_exact_credit:
  assumes "pending_book n b xs" "i < length xs" "0 < xs ! i"
  shows "pending_book n (b + xs ! i) (xs[i := 0]) \<and>
    sum_list (xs[i := 0]) + xs ! i = sum_list xs"
proof -
  have "0 < b" using balance_accounted[OF assms(1)] by simp
  hence "0 < b + xs ! i - 0" using assms by simp
  hence "pending_book n (b + xs ! i - 0) (xs[i := 0])"
    by (rule pending_book.revise[OF assms order_refl])
  then show ?thesis using replace_quantity[OF assms(2), of 0] by simp
qed

lemma evidence_survives_append:
  assumes "map convert original = archived" "i < length original"
  shows "(archived @ later) ! i = convert (original ! i)"
  unfolding assms(1)[symmetric] using assms(2) by (simp add: nth_append)

end
