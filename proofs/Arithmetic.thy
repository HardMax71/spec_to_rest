theory Arithmetic
  imports Main
begin

datatype operator = Plus | Minus | Times

fun calculate :: "operator \<Rightarrow> int \<Rightarrow> int \<Rightarrow> int" where
  "calculate Plus x y = x + y"
| "calculate Minus x y = x - y"
| "calculate Times x y = x * y"

lemma nonnegative_product_bounds:
  fixes a b c d x y :: int
  assumes "0 \<le> a" "a \<le> x" "x \<le> b" "0 \<le> c" "c \<le> y" "y \<le> d"
  shows "a * c \<le> x * y \<and> x * y \<le> b * d"
proof -
  have "a * c \<le> x * y"
    by (rule mult_mono) (use assms in auto)
  moreover have "x * y \<le> b * d"
    by (rule mult_mono) (use assms in auto)
  ultimately show ?thesis by simp
qed

lemma migration_corners:
  assumes x: "0 \<le> a" "a \<le> x" "x \<le> b"
    and y: "0 \<le> c" "c \<le> y" "y \<le> d"
    and corners: "\<And>i j. i \<in> {a,b} \<Longrightarrow> j \<in> {c,d} \<Longrightarrow> calculate opr i j \<in> {lo..hi}"
  shows "calculate opr x y \<in> {lo..hi}"
proof -
  have ac: "calculate opr a c \<in> {lo..hi}" by (rule corners) auto
  have ad: "calculate opr a d \<in> {lo..hi}" by (rule corners) auto
  have bc: "calculate opr b c \<in> {lo..hi}" by (rule corners) auto
  have bd: "calculate opr b d \<in> {lo..hi}" by (rule corners) auto
  show ?thesis
    using ac ad bc bd x y nonnegative_product_bounds[OF x y]
    by (cases opr; simp; linarith)
qed

lemma intermediate_fits_long:
  assumes x: "x \<in> {0..2147483647}" and y: "y \<in> {0..2147483647}"
  shows "calculate opr x y \<in> {-9223372036854775808..9223372036854775807}"
proof -
  have bound: "(0::int) \<le> x * y \<and> x * y \<le> 2147483647 * 2147483647"
    using nonnegative_product_bounds[of 0 x 2147483647 0 y 2147483647] x y by simp
  show ?thesis using x y bound by (cases opr; simp; linarith)
qed

end
