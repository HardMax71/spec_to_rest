theory Decision
  imports Main
begin

datatype expr =
    Ref bool string | Numeric string | Member string string | Items string bool "string list"
  | Calculate expr string expr | Choose expr string expr expr expr | Invoke string "expr list"

type_synonym comparison = "expr \<times> string \<times> expr"
datatype 'a condition = Guard 'a | Unless "'a list"
type_synonym test = "comparison condition"

fun guard_holds :: "('a \<Rightarrow> bool) \<Rightarrow> 'a condition \<Rightarrow> bool" where
  "guard_holds p (Guard t) = p t"
| "guard_holds p (Unless ts) = (\<not> list_all p ts)"

definition accepts_guards :: "('a \<Rightarrow> bool) \<Rightarrow> 'a condition list \<Rightarrow> bool" where
  "accepts_guards p gs = list_all (guard_holds p) gs"

definition conditions :: "'a list \<Rightarrow> 'a list \<Rightarrow> 'a condition list" where
  "conditions positive negative =
    map Guard positive @ (if negative = [] then [] else [Unless negative])"

lemma conditions_correct:
  "accepts_guards p (conditions ts us) \<longleftrightarrow>
    ((\<forall>t\<in>set ts. p t) \<and> (us = [] \<or> \<not> (\<forall>u\<in>set us. p u)))"
  unfolding conditions_def accepts_guards_def by (auto simp: list_all_iff)
type_synonym construct = "string \<times> expr list"
type_synonym variant = "string \<times> bool"
type_synonym route = "variant option \<times> variant"

datatype result = Reject string | Commit construct "construct list"
datatype ('r,'g,'a,'e) instruction = Expect 'r "'e list" 'a "'a option"
  | Handle 'r "'g list" 'a "'a option"
datatype ('r,'g,'a) row = Branch 'r "'g list" 'a

type_synonym handler = "(route,test,result,comparison) instruction"
type_synonym clause = "(route,test,result) row"

fun choose_rule :: "('r,'g,'a,'e) instruction list \<Rightarrow> 'r \<Rightarrow> ('g \<Rightarrow> bool) \<Rightarrow> 'a \<Rightarrow> 'a" where
  "choose_rule [] r p d = d"
| "choose_rule (Expect s gs a b # rs) r p d = choose_rule rs r p d"
| "choose_rule (Handle s ts a b # rs) r p d =
    (if s \<noteq> r then choose_rule rs r p d
     else if (\<forall>t \<in> set ts. p t) then a
     else case b of None \<Rightarrow> choose_rule rs r p d | Some alt \<Rightarrow> alt)"

fun lower :: "('r,'g,'a,'e) instruction list \<Rightarrow> ('r,'g,'a) row list" where
  "lower [] = []"
| "lower (Expect s gs a b # rs) = lower rs"
| "lower (Handle s ts a b # rs) =
    Branch s ts a # (case b of None \<Rightarrow> lower rs | Some alt \<Rightarrow> Branch s [] alt # lower rs)"

fun dispatch :: "('r,'g,'a) row list \<Rightarrow> 'r \<Rightarrow> ('g \<Rightarrow> bool) \<Rightarrow> 'a \<Rightarrow> 'a" where
  "dispatch [] r p d = d"
| "dispatch (Branch s ts a # bs) r p d =
    (if s = r \<and> list_all p ts then a else dispatch bs r p d)"

theorem lowering_correct: "dispatch (lower rs) r p d = choose_rule rs r p d"
  by (induction rs rule: lower.induct) (auto simp: list_all_iff split: option.splits)

fun first_match :: "('r \<Rightarrow> bool) \<Rightarrow> ('g \<Rightarrow> bool) \<Rightarrow> ('r,'g,'a) row list \<Rightarrow> 'a option" where
  "first_match matches p [] = None"
| "first_match matches p (Branch s ts a # cs) =
    (if matches s \<and> list_all p ts then Some a else first_match matches p cs)"

theorem selected_rule:
  "(case first_match (\<lambda>s. s = r) p (lower rs) of None \<Rightarrow> d | Some a \<Rightarrow> a) = choose_rule rs r p d"
  by (induction rs rule: lower.induct) (auto simp: list_all_iff split: option.splits)

fun interpose :: "'a \<Rightarrow> 'a list \<Rightarrow> 'a list" where
  "interpose s [] = []"
| "interpose s [x] = [x]"
| "interpose s (x # y # xs) = x # s # interpose s (y # xs)"

fun join_lines :: "string list \<Rightarrow> string" where
  "join_lines [] = []"
| "join_lines [x] = x"
| "join_lines (x # y # xs) = x @ '', '' @ join_lines (y # xs)"

fun call :: "string \<Rightarrow> string list \<Rightarrow> string" where
  "call name xs = (if xs = [] then name else name @ ''('' @ join_lines xs @ '')'')"

fun scala_expr :: "expr \<Rightarrow> string" where
  "scala_expr (Ref saved x) = (if saved then ''saved.'' else ''event.'') @ x"
| "scala_expr (Numeric n) = n"
| "scala_expr (Member t m) = t @ ''.'' @ m"
| "scala_expr (Items t opt xs) = (let vs = map (\<lambda>x. t @ ''.'' @ x) xs in
    if opt then (if vs = [] then ''None'' else call ''Some'' vs)
    else ''List['' @ t @ '']('' @ join_lines vs @ '')'')"
| "scala_expr (Invoke f args) = call (''policy_'' @ f) (map scala_expr args)"
| "scala_expr (Calculate a opname b) = ''('' @ scala_expr a @ ''.toLong '' @ opname @ '' '' @ scala_expr b @ '').toInt''"
| "scala_expr (Choose a opname b x y) = ''(if '' @ scala_expr a @ '' '' @ opname @ '' '' @ scala_expr b @
    '' then '' @ scala_expr x @ '' else '' @ scala_expr y @ '')''"

fun scala_comparison :: "comparison \<Rightarrow> string" where
  "scala_comparison (a, opname, b) = scala_expr a @ '' '' @ opname @ '' '' @ scala_expr b"

fun scala_test :: "test \<Rightarrow> string" where
  "scala_test (Guard t) = scala_comparison t"
| "scala_test (Unless ts) = ''!('' @ concat (interpose '' && '' (map scala_comparison ts)) @ '')''"

fun make :: "construct \<Rightarrow> string" where
  "make (name, args) = call name (map scala_expr args)"

fun scala_result :: "result \<Rightarrow> string" where
  "scala_result (Reject code) = ''Decision.Reject('' @ [CHR 0x22] @ code @ [CHR 0x22] @ '')''"
| "scala_result (Commit s rs) = ''Decision.Commit(State.'' @ make s @ '', '' @
    (if rs = [] then ''Nil'' else call ''List'' (map (\<lambda>v. ''Request.'' @ make v) rs)) @ '')''"

fun pattern :: "string \<Rightarrow> string \<Rightarrow> variant \<Rightarrow> string" where
  "pattern owner kind (tag, fields) = (if fields then owner @ '': '' else []) @ kind @ ''.'' @ tag"

fun scala_route :: "route \<Rightarrow> string" where
  "scala_route (s, e) = ''      case ('' @
    (case s of None \<Rightarrow> ''None'' | Some v \<Rightarrow> call ''Some'' [pattern ''saved'' ''State'' v]) @
    '', '' @ pattern ''event'' ''Event'' e @ '')''"

fun guards :: "test list \<Rightarrow> string list" where
  "guards [] = []"
| "guards [t] = [scala_test t @ '' =>'']"
| "guards (t # u # ts) = (scala_test t @ '' &&'') # guards (u # ts)"

fun render_branch :: "clause \<Rightarrow> string list" where
  "render_branch (Branch s ts a) =
    (case guards ts of [] \<Rightarrow> [scala_route s @ '' =>'']
      | x # xs \<Rightarrow> scala_route s # (''          if '' @ x) # map ((@) ''             '') xs)
    @ [''        '' @ scala_result a]"

definition render_decision :: "clause list \<Rightarrow> string \<Rightarrow> string list" where
  "render_decision cs fallback =
    [''  def decide(previous: Option[State], input: Event): Decision ='',
     ''    (previous, input) match''] @ concat (map render_branch cs) @
    [''      case _ => '' @ scala_result (Reject fallback)]"

definition implements :: "string list \<Rightarrow> handler list \<Rightarrow> string \<Rightarrow> bool" where
  "implements code rs fallback \<longleftrightarrow> (\<exists>cs. render_decision cs fallback = code \<and>
    (\<forall>r p. dispatch cs r p (Reject fallback) = choose_rule rs r p (Reject fallback)))"

theorem decision_correct:
  assumes "render_decision (lower rs) fallback = code"
  shows "implements code rs fallback"
  unfolding implements_def by (intro exI[where x="lower rs"]) (simp add: assms lowering_correct)

ML \<open>
fun read_decision file lthy =
  let
    val root = Resources.master_directory (Proof_Context.theory_of lthy)
    val lines = File.read_lines (Path.append root (Path.basic file))
    val body = lines
      |> drop_prefix (not o String.isPrefix "  def decide(")
      |> take_prefix (fn line => line <> "")
    fun policies [] = []
      | policies (x :: xs) =
          if String.isPrefix "  private def policy_" x then
            let val (scope,more) = chop_prefix (fn s => s <> "") xs
            in x :: scope @ policies more end
          else policies xs
    fun public [] = []
      | public (x :: xs) =
          if exists (fn group => String.isPrefix ("  enum " ^ group ^ " ") x orelse
              String.isPrefix ("  sealed trait " ^ group ^ " ") x) ["State","Event","Request"]
          then let val (scope,more) = chop_prefix (fn s => s <> "") xs
               in x :: scope @ public more end
          else public xs
    val rhs = HOLogic.mk_list HOLogic.stringT (map HOLogic.mk_string body)
  in
    lthy |> Local_Theory.define ((Binding.name "emitted_schema", NoSyn),
      ((Binding.name "emitted_schema_def", []), HOLogic.mk_list HOLogic.stringT
        (map HOLogic.mk_string (public lines)))) |> snd
    |> Local_Theory.define ((Binding.name "emitted_policies", NoSyn),
      ((Binding.name "emitted_policies_def", []), HOLogic.mk_list HOLogic.stringT
        (map HOLogic.mk_string (policies lines)))) |> snd
    |> Local_Theory.define ((Binding.name "emitted", NoSyn),
      ((Binding.name "emitted_def", []), rhs)) |> snd
  end
\<close>

end
