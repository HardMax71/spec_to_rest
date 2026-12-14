theory Decision_Coverage
  imports Main
begin

definition partition_on :: "'a set \<Rightarrow> ('b \<Rightarrow> 'a set) \<Rightarrow> bool"
  where "partition_on D R \<longleftrightarrow> (\<forall>x\<in>D. \<exists>!i. x \<in> R i)"

lemma local_coverage:
  "partition_on D R \<longleftrightarrow>
    D - (\<Union>i. R i) = {} \<and> (\<forall>i j. i \<noteq> j \<longrightarrow> D \<inter> R i \<inter> R j = {})"
  unfolding partition_on_def by (auto; blast)

definition kept :: "'a set \<Rightarrow> ('a \<Rightarrow> 'b set) \<Rightarrow> ('a \<Rightarrow> 'b) \<Rightarrow> bool"
  where "kept D allowed decide \<longleftrightarrow> (\<forall>x\<in>D. decide x \<in> allowed x)"

lemma restrict_recheck:
  assumes old: "kept D allowed old"
    and changed: "kept {x \<in> D. old x \<noteq> new (m x)} allowed (new \<circ> m)"
  shows "kept D allowed (new \<circ> m)"
  using assms unfolding kept_def by (auto; metis)

lemma merge_conflict:
  assumes "x \<in> D" "y \<in> D" "m x = m y" "allowed x \<inter> allowed y = {}"
  shows "\<not> kept D allowed (new \<circ> m)"
  using assms unfolding kept_def by (auto; metis)

lemma common_outcome:
  "(\<exists>new. kept D allowed (new \<circ> m)) \<longleftrightarrow>
   (\<forall>z\<in>m ` D. \<exists>out. \<forall>x\<in>D. m x = z \<longrightarrow> out \<in> allowed x)"
proof
  assume "\<exists>new. kept D allowed (new \<circ> m)"
  then show "\<forall>z\<in>m ` D. \<exists>out. \<forall>x\<in>D. m x = z \<longrightarrow> out \<in> allowed x"
    unfolding kept_def by (simp; metis)
next
  assume a: "\<forall>z\<in>m ` D. \<exists>out. \<forall>x\<in>D. m x = z \<longrightarrow> out \<in> allowed x"
  let ?f = "\<lambda>z. SOME out. \<forall>x\<in>D. m x = z \<longrightarrow> out \<in> allowed x"
  have "kept D allowed (?f \<circ> m)"
    unfolding kept_def
  proof
    fix x
    assume x: "x \<in> D"
    have "\<exists>out. \<forall>y\<in>D. m y = m x \<longrightarrow> out \<in> allowed y" using a x by auto
    then have "\<forall>y\<in>D. m y = m x \<longrightarrow> ?f (m x) \<in> allowed y" by (rule someI_ex)
    with x show "(?f \<circ> m) x \<in> allowed x" by auto
  qed
  then show "\<exists>new. kept D allowed (new \<circ> m)" by blast
qed


primrec replay ::
  "('s \<Rightarrow> 'e \<Rightarrow> 's \<times> 'a) \<Rightarrow> 's \<Rightarrow> 'e list \<Rightarrow> 's \<times> 'a list"
where
  "replay step s [] = (s, [])"
| "replay step s (e # es) =
    (let first = step s e;
         rest = replay step (fst first) es
     in (fst rest, snd first # snd rest))"

lemma migrate_replay:
  assumes step: "\<And>s e. new (state s) (event e) =
    (state (fst (old s e)), answer (snd (old s e)))"
  shows "replay new (state s) (map event es) =
    (state (fst (replay old s es)), map answer (snd (replay old s es)))"
  by (induction es arbitrary: s) (simp_all add: step Let_def)

end
