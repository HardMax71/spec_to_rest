theory Countdown
  imports Flow
begin

text \<open>Each representative has a base rank, a finish flag and a list
of pairs (target base, upper bound on one plus the tick difference).
The current tick is either a time, its distance to the upper endpoint,
or zero when no instant is held. Different representatives with the
same base may be used on consecutive steps.\<close>

type_synonym countdown_table = "(nat \<times> bool \<times> (nat \<times> nat) list) list"
type_synonym position = "nat \<times> nat"

definition countdown_ok :: "countdown_table \<Rightarrow> nat \<Rightarrow> bool" where
  "countdown_ok g b \<longleftrightarrow> g \<noteq> [] \<and> fst (g ! 0) = b \<and>
    (\<forall>(base,done,edges) \<in> set g. (done \<longleftrightarrow> edges = []) \<and>
      (\<forall>(dest,cost) \<in> set edges. dest + cost \<le> base))"

fun halted :: "countdown_table \<Rightarrow> position \<Rightarrow> bool" where
  "halted g (i,t) = (i < length g \<and> snd (snd (g ! i)) = [])"

fun complete :: "countdown_table \<Rightarrow> position \<Rightarrow> bool" where
  "complete g (i,t) = fst (snd (g ! i))"

fun score :: "countdown_table \<Rightarrow> position \<Rightarrow> nat" where
  "score g (i,t) = fst (g ! i) + t"

fun shift :: "countdown_table \<Rightarrow> position \<Rightarrow> position \<Rightarrow> bool" where
  "shift g (i,t) (j,u) = (i < length g \<and> j < length g \<and>
    (\<exists>cost. (fst (g ! j),cost) \<in> set (snd (snd (g ! i))) \<and> Suc u \<le> t + cost))"

lemma tick_costs:
  fixes t u :: nat
  shows "u < t \<Longrightarrow> Suc u \<le> t + 0"
    and "u \<le> t \<Longrightarrow> Suc u \<le> t + 1"
    and "u < 9223372036854775808 \<Longrightarrow> Suc u \<le> t + 9223372036854775808"
  by arith+

lemma row_ok:
  assumes "countdown_ok g b" "i < length g"
  shows "(fst (snd (g ! i)) \<longleftrightarrow> snd (snd (g ! i)) = []) \<and>
    (\<forall>(dest,cost) \<in> set (snd (snd (g ! i))). dest + cost \<le> fst (g ! i))"
  using assms(1) nth_mem[OF assms(2)] unfolding countdown_ok_def
  by (cases "g ! i" rule: prod_cases3) force

lemma shift_decreases:
  assumes cert: "countdown_ok g b" and edge: "shift g x y"
  shows "score g y < score g x"
proof -
  obtain i t j u where xy: "x = (i,t)" "y = (j,u)" by (cases x, cases y) auto
  obtain c where c: "i < length g" "(fst (g ! j),c) \<in> set (snd (snd (g ! i)))" "Suc u \<le> t + c"
    using edge by (auto simp: xy)
  have "fst (g ! j) + c \<le> fst (g ! i)" using row_ok[OF cert c(1)] c(2) by auto
  thus ?thesis using c(3) by (simp add: xy; arith)
qed

definition countdown_step :: "countdown_table \<Rightarrow> position list \<Rightarrow> position list \<Rightarrow> bool" where
  "countdown_step g xs ys \<longleftrightarrow>
    (\<exists>p x y q. xs = p @ x # q \<and> ys = p @ y # q \<and> shift g x y)"

lemma countdown_decreases:
  assumes "countdown_ok g b" "countdown_step g xs ys"
  shows "sum_list (map (score g) ys) < sum_list (map (score g) xs)"
proof -
  obtain p x y q where step: "xs = p @ x # q" "ys = p @ y # q" "shift g x y"
    using assms(2) unfolding countdown_step_def by blast
  show ?thesis using shift_decreases[OF assms(1) step(3)] by (simp add: step)
qed

theorem countdown_finite:
  assumes "countdown_ok g b"
  shows "\<not> (\<forall>n::nat. countdown_step g (f n) (f (Suc n)))"
  by (rule no_infinite_execution[OF countdown_decreases[OF assms]])

theorem countdown_completion:
  assumes cert: "countdown_ok g b"
    and path: "run_steps (countdown_step g) (replicate k (0,0)) n ys"
    and stopped: "\<forall>y \<in> set ys. halted g y"
  shows "(\<forall>y \<in> set ys. complete g y) \<and> n \<le> k * b"
proof -
  have "n + sum_list (map (score g) ys) \<le> sum_list (map (score g) (replicate k (0,0)))"
    by (rule rank_bound[OF path countdown_decreases[OF cert]])
  hence "n \<le> k * b" using cert by (simp add: countdown_ok_def sum_list_replicate)
  moreover have "halted g y \<Longrightarrow> complete g y" for y
    by (cases y) (auto dest: row_ok[OF cert])
  ultimately show ?thesis using stopped by blast
qed

end
