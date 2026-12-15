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


lemma related_flow_replays:
  assumes start: "R x y"
    and offered: "set inputs \<subseteq> offers"
    and step: "\<And>s t e. R s t \<Longrightarrow> e \<in> offers \<Longrightarrow>
      R (fst (old s e)) (fst (new t e)) \<and> snd (old s e) = snd (new t e)"
  shows "R (fst (replay old x inputs)) (fst (replay new y inputs)) \<and>
    snd (replay old x inputs) = snd (replay new y inputs)"
  using start offered
proof (induction inputs arbitrary: x y)
  case Nil
  then show ?case by simp
next
  case (Cons e es)
  have pair: "R (fst (old x e)) (fst (new y e)) \<and> snd (old x e) = snd (new y e)"
    using step[OF Cons.prems(1), of e] Cons.prems(2) by auto
  have rest: "set es \<subseteq> offers" using Cons.prems(2) by simp
  show ?case using Cons.IH[OF conjunct1[OF pair] rest] pair by (simp add: Let_def)
qed

primrec visited ::
  "('s \<Rightarrow> 'e \<Rightarrow> 's \<times> 'a) \<Rightarrow> 's \<Rightarrow> 'e list \<Rightarrow> ('s \<times> 'e) set"
where
  "visited step s [] = {}"
| "visited step s (e # es) = insert (s, e) (visited step (fst (step s e)) es)"

lemma example_replay:
  assumes "\<And>u e. (u, e) \<in> visited reference s es \<Longrightarrow> candidate u e = reference u e"
  shows "replay candidate s es = replay reference s es"
  using assms
proof (induction es arbitrary: s)
  case Nil
  then show ?case by simp
next
  case (Cons e es)
  have here: "candidate s e = reference s e" by (rule Cons.prems) simp
  have rest: "replay candidate (fst (reference s e)) es =
              replay reference (fst (reference s e)) es"
    by (rule Cons.IH, rule Cons.prems) simp
  show ?case by (simp add: here rest Let_def)
qed

text \<open>The projection of an open commitment is Some terms. Rejections
keep the saved state. An event matches only if its source and terms
agree with the required receipt.\<close>

lemma keep_until_receipt:
  assumes keep: "\<And>s e. due s = Some terms \<Longrightarrow> \<not> matches terms e \<Longrightarrow>
      due (fst (step s e)) = Some terms"
    and initial: "due s = Some terms"
    and waiting: "\<forall>e\<in>set es. \<not> matches terms e"
  shows "due (fst (replay step s es)) = Some terms"
  using initial waiting
proof (induction es arbitrary: s)
  case Nil
  then show ?case by simp
next
  case (Cons e es)
  have carry: "due (fst (step s e)) = Some terms"
    by (rule keep) (use Cons.prems in auto)
  show ?case using Cons.IH[OF carry] Cons.prems by (simp add: Let_def)
qed

lemma settle_after_upgrade:
  assumes issue: "old_due (fst (old s trigger)) = Some terms"
    and old_keep: "\<And>s e. old_due s = Some terms \<Longrightarrow> \<not> old_match terms e \<Longrightarrow>
      old_due (fst (old s e)) = Some terms"
    and earlier: "\<forall>e\<in>set before. \<not> old_match terms e"
    and migrate: "\<And>s. new_due (convert s) = old_due s"
    and new_keep: "\<And>s e. new_due s = Some terms \<Longrightarrow> \<not> new_match terms e \<Longrightarrow>
      new_due (fst (new s e)) = Some terms"
    and later: "\<forall>e\<in>set after. \<not> new_match terms e"
    and receipt: "new_match terms evidence"
    and settle: "\<And>s e. new_due s = Some terms \<Longrightarrow> new_match terms e \<Longrightarrow>
      new_due (fst (new s e)) = None"
  defines "current \<equiv> fst (replay new
    (convert (fst (replay old (fst (old s trigger)) before))) after)"
  shows "new_due current = Some terms \<and> new_due (fst (new current evidence)) = None"
proof -
  have carried: "new_due (convert (fst (replay old (fst (old s trigger)) before))) = Some terms"
    unfolding migrate by (rule keep_until_receipt[where matches=old_match])
      (auto intro: old_keep issue dest: bspec[OF earlier])
  have pending: "new_due current = Some terms"
    unfolding current_def by (rule keep_until_receipt[where matches=new_match])
      (auto intro: new_keep carried dest: bspec[OF later])
  show ?thesis using pending receipt by (auto intro: settle)
qed

definition within_deadline :: "bool \<Rightarrow> nat \<Rightarrow> nat \<Rightarrow> bool"
where
  "within_deadline inclusive t limit = (if inclusive then t \<le> limit else t < limit)"

lemma deadline_boundary:
  "within_deadline inclusive limit limit = inclusive"
  by (simp add: within_deadline_def)

lemma clock_replay:
  assumes keep: "\<And>s t. due s = Some limit \<Longrightarrow> due (fst (tick s t)) = Some limit"
    and flag: "\<And>s t. due s = Some limit \<Longrightarrow>
      alerted (fst (tick s t)) = (alerted s \<or> \<not> within_deadline inclusive t limit)"
    and initial: "due s = Some limit"
  shows "due (fst (replay tick s ticks)) = Some limit \<and>
    alerted (fst (replay tick s ticks)) =
      (alerted s \<or> (\<exists>t\<in>set ticks. \<not> within_deadline inclusive t limit))"
  using initial
proof (induction ticks arbitrary: s)
  case Nil
  then show ?case by simp
next
  case (Cons t ts)
  have carry: "due (fst (tick s t)) = Some limit" by (rule keep[OF Cons.prems])
  show ?case using Cons.IH[OF carry] flag[OF Cons.prems, of t]
    by (auto simp add: Let_def)
qed

lemma receipt_after_checks:
  assumes keep: "\<And>s t. due s = Some limit \<Longrightarrow> due (fst (tick s t)) = Some limit"
    and classify: "\<And>s. due s = Some limit \<Longrightarrow>
      outcome (settle s r) = within_deadline inclusive (stamp r) limit"
    and initial: "due s = Some limit"
  shows "outcome (settle (fst (replay tick s ticks)) r) = outcome (settle s r)"
proof -
  have carried: "due (fst (replay tick s ticks)) = Some limit"
    by (rule keep_until_receipt[where matches="\<lambda>_ _. False"]) (auto intro: keep initial)
  show ?thesis using classify[OF carried] classify[OF initial] by simp
qed

text \<open>Matching reports carry the remaining balance. A duplicate or
stale report leaves the balance unchanged. Events that preserve it can
be omitted from this sequence.\<close>

lemma reported_balance:
  fixes owed :: "'s \<Rightarrow> nat option"
  assumes update: "\<And>s n r. owed s = Some n \<Longrightarrow>
      owed (fst (step s r)) = Some (min n (amount r))"
    and initial: "owed s = Some n"
  shows "owed (fst (replay step s reports)) =
    Some (Min (insert n (amount ` set reports)))"
  using initial
proof (induction reports arbitrary: n s)
  case Nil
  then show ?case by simp
next
  case (Cons r rs)
  have carry: "owed (fst (step s r)) = Some (min n (amount r))"
    by (rule update[OF Cons.prems])
  show ?case
    using Cons.IH[OF carry] by (cases rs) (simp_all add: Let_def min.assoc)
qed

lemma compensate_remainder:
  fixes reports :: "'r list" and amount :: "'r \<Rightarrow> nat"
    and owed :: "'s \<Rightarrow> nat option"
  assumes update: "\<And>s n r. owed s = Some n \<Longrightarrow>
      owed (fst (step s r)) = Some (min n (amount r))"
    and initial: "owed s = Some promised"
    and release: "\<And>s n. owed s = Some n \<Longrightarrow>
      owed (cancel s n) = None \<and> credit (cancel s n) = Some n"
  defines "remaining \<equiv> Min (insert promised (amount ` set reports))"
  shows "owed (cancel (fst (replay step s reports)) remaining) = None \<and>
    credit (cancel (fst (replay step s reports)) remaining) = Some remaining \<and>
    (promised - remaining) + remaining = promised"
proof -
  have balance: "owed (fst (replay step s reports)) = Some remaining"
    unfolding remaining_def by (rule reported_balance[OF update initial])
  have bound: "remaining \<le> promised" unfolding remaining_def by (rule Min_le) auto
  show ?thesis using release[OF balance] bound by simp
qed

end
