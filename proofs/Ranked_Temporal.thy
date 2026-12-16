theory Ranked_Temporal
  imports Temporal
begin

text \<open>Use the graph search only to propose distances. A local check on every
node suffices for the least fixed point. There is no need to rerun a quadratic
fixed-point iteration to defend against an incorrect search result.\<close>

definition next_vote :: "bool \<Rightarrow> bool \<Rightarrow> bool list \<Rightarrow> bool" where
  "next_vote u here votes = (if votes = [] then here
    else if u then list_all id votes else list_ex id votes)"

lemma vote_pre:
  "next_vote u (P i) (map P (fst (g ! i))) = pre g u {j. P j} i"
  by (auto simp: next_vote_def pre_def succs_def Let_def list_all_iff list_ex_iff)

fun earlier :: "integer \<Rightarrow> integer option \<Rightarrow> bool" where
  "earlier n None = False"
| "earlier n (Some m) = (0 \<le> m \<and> m < n)"

fun rank_ok :: "bool \<Rightarrow> bool \<Rightarrow> bool \<Rightarrow> integer option \<Rightarrow> integer option list \<Rightarrow> bool" where
  "rank_ok u a b None children =
    (\<not>b \<and> \<not>(a \<and> next_vote u False (map (\<lambda>c. c \<noteq> None) children)))"
| "rank_ok u a b (Some n) children =
    (b \<or> (a \<and> next_vote u False (map (earlier n) children)))"

lemma pre_inclusion:
  "pre g u X i \<Longrightarrow> X \<subseteq> Y \<Longrightarrow> pre g u Y i"
  by (cases u; simp add: pre_def; blast)

theorem ranked_until:
  fixes ranks :: "nat \<Rightarrow> integer option"
  assumes outside: "\<And>i. ranks i \<noteq> None \<Longrightarrow> i \<in> set (states g)"
    and valid: "\<And>i. i \<in> set (states g) \<Longrightarrow>
      rank_ok u (i \<in> A) (i \<in> B) (ranks i) (map ranks (fst (g ! i)))"
  shows "{i. ranks i \<noteq> None} = lfp (advance g u A B)"
proof (rule set_eqI, rule iffI)
  let ?F = "advance g u A B"
  fix i
  have step: "i \<in> lfp ?F" if ri: "ranks i = Some n" for i n
  using ri
  proof (induction "nat (int_of_integer n)" arbitrary: n i rule: less_induct)
    case less
    have state: "i \<in> set (states g)" using less.prems outside by auto
    have vote: "next_vote u False (map (earlier n) (map ranks (fst (g ! i)))) =
      pre g u {j. earlier n (ranks j)} i"
      using vote_pre[of u "\<lambda>j. earlier n (ranks j)" i g] less.prems
      by (simp add: comp_def)
    have smaller: "{j. earlier n (ranks j)} \<subseteq> lfp ?F"
    proof
      fix j assume "j \<in> {j. earlier n (ranks j)}"
      then obtain m where m: "ranks j = Some m" "0 \<le> m" "m < n"
        by (cases "ranks j") auto
      have "nat (int_of_integer m) < nat (int_of_integer n)" using m(2,3) by (simp add: integer_less_iff integer_less_eq_iff)
      then show "j \<in> lfp ?F" using less.hyps m(1) by blast
    qed
    have "i \<in> B \<or> (i \<in> A \<and> pre g u {j. earlier n (ranks j)} i)"
      using valid[OF state] by (simp only: rank_ok.simps less.prems vote)
    then have "i \<in> ?F (lfp ?F)" using pre_inclusion[OF _ smaller] state
      unfolding advance_def by blast
    then show ?case by (simp only: lfp_unfold[OF mono_advance, symmetric])
  qed
  assume "i \<in> {i. ranks i \<noteq> None}"
  then show "i \<in> lfp ?F" using step by auto
next
  let ?R = "{i. ranks i \<noteq> None}"
  have closed: "advance g u A B ?R \<subseteq> ?R"
  proof
    fix i assume i: "i \<in> advance g u A B ?R"
    then have state: "i \<in> set (states g)" by (simp add: advance_def)
    show "i \<in> ?R"
    proof (cases "ranks i")
      case None
      have vote: "next_vote u False (map (\<lambda>c. c \<noteq> None) (map ranks (fst (g ! i)))) =
        pre g u ?R i"
        using vote_pre[of u "\<lambda>j. ranks j \<noteq> None" i g] None by (simp add: comp_def)
      have "\<not>(i \<in> B) \<and> \<not>(i \<in> A \<and> pre g u ?R i)"
        using valid[OF state] by (simp only: rank_ok.simps None vote; blast)
      then show ?thesis using i unfolding advance_def by blast
    qed simp
  qed
  fix i assume "i \<in> lfp (advance g u A B)"
  then show "i \<in> ?R" using lfp_lowerbound[where f="advance g u A B", OF closed] by blast
qed

end
