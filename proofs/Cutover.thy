theory Cutover
  imports Decision_Coverage Host
begin

text \<open>A snapshot can select a target without replay only if every
related history ends at the same target state.\<close>

theorem unique_snapshot:
  assumes start: "R x y"
    and offered: "set inputs \<subseteq> offers"
    and step: "\<And>s t e. R s t \<Longrightarrow> e \<in> offers \<Longrightarrow>
      R (fst (old s e)) (fst (new t e)) \<and> snd (old s e) = snd (new t e)"
    and saved: "fst (replay old x inputs) = a"
    and unique: "{b. R a b} = {b'}"
  shows "replay new y inputs = (b', snd (replay old x inputs))"
proof -
  have paired: "R a (fst (replay new y inputs)) \<and>
    snd (replay old x inputs) = snd (replay new y inputs)"
    using related_flow_replays[where old=old and new=new, OF start offered step] saved by simp
  hence "fst (replay new y inputs) \<in> {b. R a b}" by simp
  then show ?thesis using unique paired by (cases "replay new y inputs") auto
qed

text \<open>Check the new reservations one resource at a time. This
argument requires exactly one contribution per active case.\<close>

fun recount :: "nat \<Rightarrow> nat \<Rightarrow> nat list \<Rightarrow> nat option" where
  "recount cap used [] = Some used"
| "recount cap used (n # ns) =
    (case reserve cap used 0 n of None \<Rightarrow> None | Some v \<Rightarrow> recount cap v ns)"

lemma checked_recount:
  assumes "used \<le> cap"
  shows "recount cap used xs =
    (if used + sum_list xs \<le> cap then Some (used + sum_list xs) else None)"
  using assms
proof (induction xs arbitrary: used)
  case Nil
  then show ?case by simp
next
  case (Cons n ns)
  then show ?case by (cases "used + n \<le> cap")
    (auto simp: reserve_def add.assoc[symmetric])
qed

text \<open>A journal can issue several requests. A refusal in the
downstream process must invalidate the entire proposal.\<close>

fun handoff :: "('s \<Rightarrow> 'e \<Rightarrow> ('s \<times> 'w list) option) \<Rightarrow>
    's \<Rightarrow> 'e list \<Rightarrow> ('s \<times> 'w list) option" where
  "handoff f s [] = Some (s, [])"
| "handoff f s (e # es) =
    (case f s e of None \<Rightarrow> None | Some (t, ws) \<Rightarrow>
      map_option (\<lambda>(u, rest). (u, ws @ rest)) (handoff f t es))"

lemma mapped_result: "map_option f x = (case x of None \<Rightarrow> None | Some v \<Rightarrow> Some (f v))"
  by (cases x) simp_all

lemma handoff_order:
  "handoff f s (xs @ ys) =
    (case handoff f s xs of None \<Rightarrow> None | Some (t, ws) \<Rightarrow>
      map_option (\<lambda>(u, rest). (u, ws @ rest)) (handoff f t ys))"
  by (induction xs arbitrary: s)
     (auto simp: mapped_result split: option.splits prod.splits)

definition posted where
  "posted record_entry f state command =
    (case record_entry (fst state) command of None \<Rightarrow> None | Some (book, es) \<Rightarrow>
       map_option (\<lambda>(s, work). ((book, s), work)) (handoff f (snd state) es))"

lemma rejected_handoff_no_publication:
  assumes "record_entry book command = Some (next, es)"
    and "handoff f s es = None"
  shows "publish (posted record_entry f) current token command ((book, s), seen, work)
    = ((book, s), seen, work)"
  using assms by (simp add: posted_def)

end
