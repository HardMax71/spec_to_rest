theory Refinement
  imports Temporal
begin

text \<open>Compare two transition tables by a relation on reachable states.
A related pair must agree on observations and match each move in both
directions. This includes the self-loop at a stopped state.\<close>

definition matches :: "model \<Rightarrow> model \<Rightarrow> (nat \<Rightarrow> nat \<Rightarrow> bool) \<Rightarrow> bool" where
  "matches g h R \<longleftrightarrow> (\<forall>i j. R i j \<longrightarrow>
    i \<in> set (states g) \<and> j \<in> set (states h) \<and>
    set (snd (g ! i)) = set (snd (h ! j)) \<and>
    (\<forall>x \<in> set (succs g i). \<exists>y \<in> set (succs h j). R x y) \<and>
    (\<forall>y \<in> set (succs h j). \<exists>x \<in> set (succs g i). R x y))"

lemma reverse_match:
  assumes "matches g h R"
  shows "matches h g (\<lambda>y x. R x y)"
  using assms unfolding matches_def by blast

lemma pre_transfer:
  assumes "matches g h R" "R i j" "pre g u A i"
    and "\<And>x y. R x y \<Longrightarrow> x \<in> A \<Longrightarrow> y \<in> B"
  shows "pre h u B j"
  using assms unfolding matches_def pre_def by (cases u) (simp_all, blast+)

lemma until_transfer:
  assumes match: "matches g h R"
    and left: "\<And>x y. R x y \<Longrightarrow> x \<in> A \<Longrightarrow> y \<in> C"
    and right: "\<And>x y. R x y \<Longrightarrow> x \<in> B \<Longrightarrow> y \<in> D"
    and pair: "R i j" and start: "i \<in> lfp (advance g u A B)"
  shows "j \<in> lfp (advance h u C D)"
proof -
  let ?Y = "lfp (advance h u C D)"
  let ?X = "{x. \<forall>y. R x y \<longrightarrow> y \<in> ?Y}"
  have "advance g u A B ?X \<subseteq> ?X"
  proof (intro subsetI CollectI allI impI)
    fix x y
    assume step: "x \<in> advance g u A B ?X" and xy: "R x y"
    have valid: "y \<in> set (states h)" using match xy unfolding matches_def by blast
    have "pre g u ?X x \<Longrightarrow> pre h u ?Y y"
      by (rule pre_transfer[OF match xy]) auto
    hence "y \<in> advance h u C D ?Y"
      using step left[OF xy] right[OF xy] valid unfolding advance_def by blast
    thus "y \<in> ?Y" using lfp_unfold[OF mono_advance, of h u C D] by blast
  qed
  thus ?thesis using lfp_lowerbound[of "advance g u A B" ?X] start pair by blast
qed

theorem temporal_agreement:
  assumes models: "matches g h R" and pair: "R i j"
  shows "i \<in> meaning g f \<longleftrightarrow> j \<in> meaning h f"
  using pair
proof (induction f arbitrary: i j)
  case (Label p)
  then show ?case using models unfolding matches_def by auto
next
  case (Neg a)
  then show ?case using models unfolding matches_def by auto
next
  case (Both a b)
  then show ?case by simp
next
  case (NextStep u a)
  have "pre g u (meaning g a) i \<longleftrightarrow> pre h u (meaning h a) j"
    using NextStep.IH by (intro iffI)
      (auto intro: pre_transfer[OF models NextStep.prems] pre_transfer[OF reverse_match[OF models] NextStep.prems])
  thus ?case using models NextStep.prems unfolding matches_def by auto
next
  case (StrongUntil u a b)
  show ?case
    unfolding meaning.simps
  proof
    assume run: "i \<in> lfp (advance g u (meaning g a) (meaning g b))"
    show "j \<in> lfp (advance h u (meaning h a) (meaning h b))"
      by (rule until_transfer[OF models _ _ StrongUntil.prems run]) (use StrongUntil.IH in blast)+
  next
    assume run: "j \<in> lfp (advance h u (meaning h a) (meaning h b))"
    show "i \<in> lfp (advance g u (meaning g a) (meaning g b))"
      by (rule until_transfer[OF reverse_match[OF models] _ _ StrongUntil.prems run]) (use StrongUntil.IH in blast)+
  qed
qed

text \<open>The short graph can have several representatives for one profile.
Coverage supplies a suitable representative for the current placement of
the timestamps. Stability lets us exchange it for any node of the same
color before checking the next temporal operator.\<close>

definition view :: "model \<Rightarrow> (nat \<Rightarrow> 'a) \<Rightarrow> nat \<Rightarrow> string set \<times> 'a set" where
  "view g color i = (set (snd (g ! i)), image color (set (succs g i)))"

theorem stable_representatives:
  fixes full short :: model and f s :: "nat \<Rightarrow> 'a"
  assumes closed: "\<And>g i. g \<in> {full,short} \<Longrightarrow> i \<in> set (states g) \<Longrightarrow>
      set (succs g i) \<subseteq> set (states g)"
    and coverage: "\<And>i. i \<in> set (states full) \<Longrightarrow> \<exists>k \<in> set (states short).
      f i = s k \<and> view full f i = view short s k"
    and stable: "\<And>k j. k \<in> set (states short) \<Longrightarrow> j \<in> set (states short) \<Longrightarrow>
      s k = s j \<Longrightarrow> view short s k = view short s j"
    and start: "i \<in> set (states full)" "j \<in> set (states short)" "f i = s j"
  shows "i \<in> meaning full p \<longleftrightarrow> j \<in> meaning short p"
proof -
  let ?R = "\<lambda>x y. x \<in> set (states full) \<and> y \<in> set (states short) \<and> f x = s y"
  have agree: "\<And>x y. ?R x y \<Longrightarrow> view full f x = view short s y"
  proof -
    fix x y
    assume pair: "?R x y"
    obtain k where k: "k \<in> set (states short)" "f x = s k" "view full f x = view short s k"
      using coverage[of x] pair by blast
    have "view short s k = view short s y" using stable[OF k(1), of y] k(2) pair by simp
    thus "view full f x = view short s y" using k(3) by simp
  qed
  have "matches full short ?R"
  proof (unfold matches_def, intro allI impI)
    fix x y
    assume pair: "?R x y"
    have a: "set (succs full x) \<subseteq> set (states full)" using closed[of full x] pair by auto
    have b: "set (succs short y) \<subseteq> set (states short)" using closed[of short y] pair by auto
    have fields: "set (snd (full ! x)) = set (snd (short ! y))"
      and moves: "image f (set (succs full x)) = image s (set (succs short y))"
      using agree[OF pair] unfolding view_def by auto
    have forward: "\<And>u. u \<in> set (succs full x) \<Longrightarrow> f u \<in> image s (set (succs short y))"
      by (simp only: moves[symmetric]) blast
    have backward: "\<And>v. v \<in> set (succs short y) \<Longrightarrow> s v \<in> image f (set (succs full x))"
      by (simp only: moves) blast
    show "x \<in> set (states full) \<and> y \<in> set (states short) \<and>
        set (snd (full ! x)) = set (snd (short ! y)) \<and>
        (\<forall>u \<in> set (succs full x). \<exists>v \<in> set (succs short y). ?R u v) \<and>
        (\<forall>v \<in> set (succs short y). \<exists>u \<in> set (succs full x). ?R u v)"
    proof (intro conjI ballI)
      show "x \<in> set (states full)" "y \<in> set (states short)" using pair by simp_all
      show "set (snd (full ! x)) = set (snd (short ! y))" by (rule fields)
    next
      fix u assume u: "u \<in> set (succs full x)"
      obtain v where v: "v \<in> set (succs short y)" "f u = s v"
        using forward[OF u] by auto
      show "\<exists>v \<in> set (succs short y). ?R u v"
        by (rule bexI[where x=v]) (use v a b u in auto)
    next
      fix v assume v: "v \<in> set (succs short y)"
      obtain u where u: "u \<in> set (succs full x)" "s v = f u"
        using backward[OF v] by auto
      show "\<exists>u \<in> set (succs full x). ?R u v"
        by (rule bexI[where x=u]) (use u a b v in auto)
    qed
  qed
  thus ?thesis by (rule temporal_agreement) (simp add: start)
qed

text \<open>For AG(EF(finished)), different representatives can take
different moves. It suffices that each has a move to an earlier group
in the backwards search. Conversely, an unfinished closed set witnesses
a state from which completion is impossible.\<close>

theorem recovery_by_group:
  fixes group :: "'a \<Rightarrow> 'b" and rank :: "'b \<Rightarrow> nat"
    and step :: "'a \<Rightarrow> 'a \<Rightarrow> bool"
  assumes coverage: "\<And>x. \<exists>u. group x = label u \<and> finished x = done u \<and>
    group ` {y. step x y} = targets u"
    and earlier: "\<And>u. \<not> done u \<Longrightarrow> \<exists>g \<in> targets u. rank g < rank (label u)"
  shows "\<exists>y. step\<^sup>*\<^sup>* x y \<and> finished y"
proof (induction "rank (group x)" arbitrary: x rule: less_induct)
  case less
  show ?case
  proof (cases "finished x")
    case True
    then show ?thesis by auto
  next
    case False
    obtain u where u: "group x = label u" "finished x = done u"
      "image group {y. step x y} = targets u" using coverage[of x] by blast
    obtain y where y: "step x y" "rank (group y) < rank (group x)"
      using earlier[of u] u(1,2) False by (auto simp: u(3)[symmetric])
    obtain z where "step\<^sup>*\<^sup>* y z" "finished z" using less.hyps[OF y(2)] by blast
    thus ?thesis using y(1) by (meson converse_rtranclp_into_rtranclp)
  qed
qed

theorem no_recovery:
  assumes path: "step\<^sup>*\<^sup>* x y" and start: "group x \<in> blocked"
    and closed: "\<And>a b. step a b \<Longrightarrow> group a \<in> blocked \<Longrightarrow> group b \<in> blocked"
    and stuck: "\<And>a. group a \<in> blocked \<Longrightarrow> \<not> finished a"
  shows "\<not> finished y"
proof -
  have "group y \<in> blocked" using path start by (induction rule: rtranclp_induct) (auto intro: closed)
  thus ?thesis by (rule stuck)
qed

end
