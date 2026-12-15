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

text \<open>Inserting r distinct timestamps in an interval leaves r + 1 gaps.
Two intervals agree on every possible clipped split if both have enough
room for r points and r + 1 gaps of size d, or their lengths are equal.\<close>

lemma clipped_sum:
  "sum_list (map (min d) xs) \<le> length xs * (d::nat)"
  by (induction xs) (simp_all add: mult_Suc)

lemma room_somewhere:
  assumes "xs \<noteq> []" and "length xs * d \<le> sum_list (xs::nat list)"
  shows "\<exists>x \<in> set xs. d \<le> x"
proof (rule ccontr)
  assume "\<not> (\<exists>x \<in> set xs. d \<le> x)"
  hence "\<forall>x \<in> set xs. x < d" by auto
  hence "sum_list xs < length xs * d" using assms(1)
    by (induction xs) (auto simp: mult_Suc, case_tac xs, auto)
  thus False using assms(2) by simp
qed

theorem relocate_timestamps:
  fixes d r m x y :: nat
  assumes width: "r \<le> m" and shape: "length xs = Suc r" and count: "x = r + sum_list xs"
    and agree: "min (m + Suc m * d) x = min (m + Suc m * d) y"
  shows "\<exists>ys. length ys = Suc r \<and> y = r + sum_list ys \<and> map (min d) ys = map (min d) xs"
proof (cases "x = y")
  case True
  thus ?thesis using shape count by blast
next
  case False
  have "r + Suc r * d \<le> m + Suc m * d"
    using width by (intro add_mono mult_le_mono) auto
  hence room: "r + Suc r * d \<le> x" "r + Suc r * d \<le> y"
    using False agree by (auto simp: min_def split: if_splits)
  obtain z where z: "z \<in> set xs" "d \<le> z"
    using room_somewhere[of xs d] room(1) shape count by (cases xs) auto
  obtain a b where split: "xs = a @ z # b" using split_list[OF z(1)] by blast
  let ?left = "map (min d) a"
  let ?right = "map (min d) b"
  let ?n = "y - r - sum_list ?left - sum_list ?right"
  have "r + sum_list (map (min d) xs) \<le> y"
    using clipped_sum[of d xs] room(2) shape by simp
  hence space: "r + sum_list ?left + d + sum_list ?right \<le> y"
    by (simp add: split min.absorb1[OF z(2)] add.assoc)
  hence enough: "d \<le> ?n" by arith
  show ?thesis
    apply (rule exI[where x="?left @ ?n # ?right"])
    using space enough shape z(2) by (auto simp: split min.absorb1 comp_def intro: arg_cong[where f="map (min d)"])
qed

end
