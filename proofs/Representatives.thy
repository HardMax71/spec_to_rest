theory Representatives
  imports Main
begin

text \<open>Fix a gap between adjacent constants of one nominal integer type.
S contains the distinct values of its fields that fall inside this gap.
Rank them from the first admissible value in the gap.\<close>

definition compress :: "nat \<Rightarrow> nat set \<Rightarrow> nat \<Rightarrow> nat" where
  "compress lo S x = lo + card {z \<in> S. z < x}"

lemma representative_in_prefix:
  assumes gap: "S \<subseteq> {lo..hi}" and width: "card S \<le> n" and x: "x \<in> S"
  shows "compress lo S x \<in> {lo..hi} \<inter> {lo..<lo + n}"
proof -
  have fin: "finite S" using gap by (meson finite_atLeastAtMost finite_subset)
  have strict: "card {z \<in> S. z < x} < card S"
    by (rule psubset_card_mono[OF fin]) (use x in auto)
  have bound: "card S \<le> hi + 1 - lo"
    using card_mono[OF finite_atLeastAtMost gap] by simp
  show ?thesis using strict width bound unfolding compress_def by auto
qed

lemma increasing:
  assumes fin: "finite S" and x: "x \<in> S" and lt: "x < y"
  shows "compress lo S x < compress lo S y"
proof -
  have sub: "{z \<in> S. z < x} < {z \<in> S. z < y}" using x lt by auto
  have "finite {z \<in> S. z < y}" using fin by simp
  then show ?thesis using psubset_card_mono[OF _ sub] unfolding compress_def by simp
qed

theorem preserves_tests:
  assumes "finite S" "x \<in> S" "y \<in> S"
  shows "(compress lo S x < compress lo S y \<longleftrightarrow> x < y) \<and>
         (compress lo S x = compress lo S y \<longleftrightarrow> x = y)"
  using increasing[OF assms(1,2), of y lo] increasing[OF assms(1,3), of x lo]
  by (cases x y rule: linorder_cases) auto

text \<open>If two evaluators commute with a common, injective encoding of
their results, equality on the representatives extends to the original inputs.\<close>

theorem lift_agreement:
  assumes samples: "\<And>r. r \<in> R \<Longrightarrow> f r = g r"
    and covers: "\<And>x. x \<in> D \<Longrightarrow> \<exists>r\<in>R. \<exists>encode.
        inj_on encode {f x, g x} \<and> f r = encode (f x) \<and> g r = encode (g x)"
  shows "\<forall>x\<in>D. f x = g x"
proof
  fix x
  assume "x \<in> D"
  from covers[OF this] obtain r encode where
    member: "r \<in> R" and inj: "inj_on encode {f x, g x}"
    and left: "f r = encode (f x)" and right: "g r = encode (g x)"
    by (elim bexE exE conjE)
  have eq: "encode (f x) = encode (g x)"
    by (rule trans[OF left[symmetric] trans[OF samples[OF member] right]])
  show "f x = g x" by (rule inj_onD[OF inj eq]) simp_all
qed

text \<open>For a named choice, an axis contains every member. A row is a
possible assignment of one member to each field, in field order.\<close>

fun choice_rows :: "'a list list \<Rightarrow> 'a list list" where
  "choice_rows [] = [[]]"
| "choice_rows (xs # rest) =
    concat (map (\<lambda>x. map (Cons x) (choice_rows rest)) xs)"

lemma choice_rows_exact:
  "row \<in> set (choice_rows axes) \<longleftrightarrow>
    list_all2 (\<lambda>value axis. value \<in> set axis) row axes"
proof (induction axes arbitrary: row)
  case Nil
  then show ?case by (cases row) auto
next
  case (Cons axis axes)
  then show ?case by (cases row) auto
qed

lemma choice_rows_size:
  "length (choice_rows axes) = prod_list (map length axes)"
proof (induction axes)
  case Nil
  then show ?case by simp
next
  case (Cons axis axes)
  then show ?case by (induction axis) (simp_all add: add_mult_distrib)
qed

lemma choice_widening:
  assumes "list_all2 (\<lambda>old new. set old \<subseteq> set new) before after"
  shows "set (choice_rows before) \<subseteq> set (choice_rows after)"
  using assms by (induction rule: list_all2_induct) auto

text \<open>The names in live include pinned labels and current records. At the
next event, new names must be distinct from them and from one another.\<close>

theorem extend_live_names:
  assumes live: "finite live" "inj_on f live" "f ` live \<subseteq> pool"
    and pool: "finite pool" and event: "finite incoming"
    and room: "card (live \<union> incoming) \<le> card pool"
  shows "\<exists>g. inj_on g (live \<union> incoming) \<and> g ` (live \<union> incoming) \<subseteq> pool \<and>
    (\<forall>x \<in> live. g x = f x)"
proof -
  let ?new = "incoming - live"
  let ?free = "pool - f ` live"
  have "card (live \<union> incoming) = card live + card ?new"
    using card_Un_disjoint[of live ?new] live event
    by (simp add: Un_Diff_cancel)
  moreover have "card ?free = card pool - card live"
    using card_Diff_subset[OF _ live(3)] live card_image[OF live(2)] by simp
  ultimately have space: "card ?new \<le> card ?free" using room by arith
  obtain h where h: "h ` ?new \<subseteq> ?free" "inj_on h ?new"
    using card_le_inj[OF _ _ space] event pool by auto
  let ?g = "\<lambda>x. if x \<in> live then f x else h x"
  have "inj_on ?g (live \<union> incoming)"
    using live(2) h unfolding inj_on_def by (auto split: if_splits)
  moreover have "?g ` (live \<union> incoming) \<subseteq> pool" using live(3) h(1) by auto
  ultimately show ?thesis by (intro exI[where x="?g"]) simp
qed

end
