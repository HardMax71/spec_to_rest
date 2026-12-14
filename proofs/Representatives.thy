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

end
