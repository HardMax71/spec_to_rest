theory Observation
  imports Main
begin

definition computable_from :: "'a set \<Rightarrow> ('a \<Rightarrow> 'b) \<Rightarrow> ('a \<Rightarrow> 'c) \<Rightarrow> bool" where
  "computable_from domain view answer = (\<exists>impl. \<forall>x\<in>domain. impl (view x) = answer x)"

theorem local_decision:
  "computable_from domain view answer \<longleftrightarrow>
    (\<forall>x\<in>domain. \<forall>y\<in>domain. view x = view y \<longrightarrow> answer x = answer y)"
proof
  assume "computable_from domain view answer"
  then obtain impl where impl: "\<And>x. x \<in> domain \<Longrightarrow> impl (view x) = answer x"
    unfolding computable_from_def by auto
  show "\<forall>x\<in>domain. \<forall>y\<in>domain. view x = view y \<longrightarrow> answer x = answer y"
  proof (intro ballI impI)
    fix x y assume x: "x \<in> domain" and y: "y \<in> domain" and eq: "view x = view y"
    show "answer x = answer y" using impl[OF x] impl[OF y] eq by simp
  qed
next
  assume unique: "\<forall>x\<in>domain. \<forall>y\<in>domain. view x = view y \<longrightarrow> answer x = answer y"
  let ?take = "\<lambda>v. SOME x. x \<in> domain \<and> view x = v"
  show "computable_from domain view answer"
    unfolding computable_from_def
  proof (intro exI[of _ "\<lambda>v. answer (?take v)"] ballI)
    fix x assume x: "x \<in> domain"
    have "?take (view x) \<in> domain \<and> view (?take (view x)) = view x"
      by (rule someI[of _ x]) (simp add: x)
    thus "answer (?take (view x)) = answer x"
      using unique[THEN bspec, of "?take (view x)"] x by auto
  qed
qed

lemma witness:
  assumes "x \<in> domain" "y \<in> domain" "view x = view y" "answer x \<noteq> answer y"
  shows "\<not> computable_from domain view answer"
  unfolding local_decision using assms by fastforce

theorem no_duplicate_check_from_count:
  fixes voter other :: 'a
  assumes "voter \<noteq> other"
  shows "\<not> computable_from {{voter}, {other}} card (\<lambda>voted. voter \<notin> voted)"
  by (rule witness[where x="{voter}" and y="{other}"]; simp add: assms)

theorem no_freshness_without_attempt:
  fixes build :: 'a and live old :: nat
  assumes "live \<noteq> old"
  shows "\<not> computable_from {(build, live), (build, old)} fst (\<lambda>input. snd input = live)"
proof -
  have different: "old \<noteq> live" using assms by auto
  show ?thesis by (rule witness[where x="(build, live)" and y="(build, old)"]; simp add: different)
qed

end
