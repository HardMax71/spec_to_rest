theory Native
  imports Frontend
begin

text \<open>The argument points at one byte per Boolean, starting with the
route match for each branch. The return register holds the zero-based
action index. A fall-through returns the index of the default action.
The model groups the straight-line instruction sequences below. It
assumes a readable array, an intact return address and the platform ABI.\<close>

datatype arch = AMD64 | AArch64
datatype block = Init | Mark | ReadBit | Select | Return

fun bytes :: "arch \<Rightarrow> block \<Rightarrow> nat list" where
  "bytes AMD64 Init = [49,192]"
| "bytes AMD64 Mark = [178,1]"
| "bytes AMD64 ReadBit = [34,23,72,255,199]"
| "bytes AMD64 Select = [132,210,116,1,195,255,192]"
| "bytes AMD64 Return = [195]"
| "bytes AArch64 Init = [233,3,0,170,0,0,128,82]"
| "bytes AArch64 Mark = [42,0,128,82]"
| "bytes AArch64 ReadBit = [43,21,64,56,74,1,11,10]"
| "bytes AArch64 Select = [74,0,0,52,192,3,95,214,0,4,0,17]"
| "bytes AArch64 Return = [192,3,95,214]"

fun encode :: "arch \<Rightarrow> block list \<Rightarrow> nat list" where
  "encode a [] = []"
| "encode a (i # is) = bytes a i @ encode a is"

lemma unique_block:
  "bytes a i @ xs = bytes a j @ ys \<longleftrightarrow> i = j \<and> xs = ys"
  by (cases a; cases i; cases j) simp_all

lemma nonempty: "bytes a i \<noteq> []"
  by (cases a; cases i) simp_all

lemma unique_decoding: "encode a xs = encode a ys \<longleftrightarrow> xs = ys"
proof (induction xs arbitrary: ys)
  case Nil
  then show ?case by (cases ys) (simp_all add: nonempty)
next
  case (Cons x xs)
  then show ?case by (cases ys) (simp_all add: unique_block nonempty)
qed

fun execute :: "block list \<Rightarrow> bool list \<Rightarrow> bool \<Rightarrow> nat \<Rightarrow> nat option" where
  "execute [] fs b i = None"
| "execute (Init # ops) fs b i = execute ops fs False 0"
| "execute (Mark # ops) fs b i = execute ops fs True i"
| "execute (ReadBit # ops) [] b i = None"
| "execute (ReadBit # ops) (x # xs) b i = execute ops xs (b \<and> x) i"
| "execute (Select # ops) fs b i =
    (if b then Some i else if Suc i < 4294967296 then execute ops fs False (Suc i) else None)"
| "execute (Return # ops) fs b i = Some i"

fun program :: "clause list \<Rightarrow> block list" where
  "program [] = [Return]"
| "program (Branch r ts a # cs) = Mark # replicate (Suc (length ts)) ReadBit @ Select # program cs"

fun flags :: "clause list \<Rightarrow> route \<Rightarrow> (test \<Rightarrow> bool) \<Rightarrow> bool list" where
  "flags [] r p = []"
| "flags (Branch s ts a # cs) r p =
    (s = r) # map (\<lambda>t. s = r \<and> p t) ts @ flags cs r p"

fun actions :: "clause list \<Rightarrow> result \<Rightarrow> result list" where
  "actions [] d = [d]"
| "actions (Branch s ts a # cs) d = a # actions cs d"

lemma read_bits:
  "execute (replicate (length ts) ReadBit @ ops) (map p ts @ xs) b i =
    execute ops xs (b \<and> list_all p ts) i"
  by (induction ts arbitrary: b) (simp_all add: conj_assoc)

lemma dispatch_index:
  assumes "i + length cs < 4294967296"
  shows "\<exists>k. execute (program cs) (flags cs r p) False i = Some (i+k) \<and>
    k \<le> length cs \<and> actions cs d ! k = dispatch cs r p d"
  using assms
proof (induction cs arbitrary: i)
  case Nil
  then show ?case by simp
next
  case (Cons c cs)
  obtain s ts a where c: "c = Branch s ts a" by (cases c) simp
  have fit: "Suc i < 4294967296" "Suc i + length cs < 4294967296" using Cons.prems by auto
  obtain k where k: "execute (program cs) (flags cs r p) False (Suc i) = Some (Suc i + k)"
    "k \<le> length cs" "actions cs d ! k = dispatch cs r p d" using Cons.IH[OF fit(2)] by blast
  show ?case
  proof (cases "s = r \<and> list_all p ts")
    case True
    then show ?thesis by (intro exI[where x=0]) (simp add: c read_bits)
  next
    case False
    then show ?thesis using fit(1) by (intro exI[where x="Suc k"]) (auto simp: c read_bits k)
  qed
qed

definition selects :: "arch \<Rightarrow> nat list \<Rightarrow> handler list \<Rightarrow> string \<Rightarrow> bool" where
  "selects a code rs reason \<longleftrightarrow> (let cs = lower rs; d = Reject reason in
    (\<exists>ops. encode a ops = code) \<and>
    (\<forall>ops r p. encode a ops = code \<longrightarrow>
      (\<exists>k. execute ops (flags cs r p) False 0 = Some k \<and>
      k \<le> length cs \<and> actions cs d ! k = choose_rule rs r p d)))"

theorem native_selection:
  assumes code: "encode a (Init # program (lower rs)) = raw" and fit: "length (lower rs) < 4294967296"
  shows "selects a raw rs reason"
proof -
  have index: "\<And>r p. \<exists>k. execute (program (lower rs)) (flags (lower rs) r p) False 0 = Some k \<and>
      k \<le> length (lower rs) \<and> actions (lower rs) (Reject reason) ! k = choose_rule rs r p (Reject reason)"
    using dispatch_index[of 0 "lower rs" _ _ "Reject reason"] fit by (simp add: lowering_correct)
  show ?thesis unfolding selects_def Let_def code[symmetric]
    by (simp only: unique_decoding; auto simp: index)
qed

fun decimal :: "nat \<Rightarrow> string" where
  "decimal n = (if n < 10 then [] else decimal (n div 10)) @ take 1 (drop (n mod 10) ''0123456789'')"

fun test_lines :: "nat \<Rightarrow> test list \<Rightarrow> string list" where
  "test_lines i [] = []"
| "test_lines i (t # ts) = (''        facts('' @ decimal i @ '') = (if '' @ scala_test t @
    '' then 1 else 0).toByte'') # test_lines (Suc i) ts"

fun flag_lines :: "nat \<Rightarrow> clause list \<Rightarrow> string list" where
  "flag_lines i [] = []"
| "flag_lines i (Branch s ts a # cs) =
    [''    (previous, input) match'', scala_route s @ '' =>'', ''        facts('' @ decimal i @ '') = 1''] @
    test_lines (Suc i) ts @ [''      case _ => ()''] @ flag_lines (Suc i + length ts) cs"

fun action_lines :: "nat \<Rightarrow> clause list \<Rightarrow> result \<Rightarrow> string list" where
  "action_lines i [] d =
    [''      case ('' @ decimal i @ '', _, _) => Some('' @ scala_result d @ '')'', ''      case _ => None'']"
| "action_lines i (Branch s ts a # cs) d =
    (''      case ('' @ decimal i @ '', '' @ drop 12 (scala_route s) @
    '' => Some('' @ scala_result a @ '')'') # action_lines (Suc i) cs d"

definition bridge :: "clause list \<Rightarrow> result \<Rightarrow> string list" where
  "bridge cs d = [''  def decideWith(previous: Option[State], input: Event)('',
    ''      select: scala.Array[scala.Byte] => scala.Int'', ''  ): Option[Decision] ='',
    ''    val facts = new scala.Array[scala.Byte]('' @ decimal (length (filter ((=) ReadBit) (program cs))) @ '')''] @
    flag_lines 0 cs @ [''    (select(facts), previous, input) match''] @ action_lines 0 cs d"

lemma exact_buffer:
  "length (flags cs r p) = length (filter ((=) ReadBit) (program cs))"
proof (induction cs)
  case Nil
  then show ?case by simp
next
  case (Cons c cs)
  obtain s ts a where "c = Branch s ts a" by (cases c) simp
  thus ?case using Cons.IH by (simp add: filter_replicate)
qed

ML \<open>
fun read_bridge file lthy =
  let
    val root = Resources.master_directory (Proof_Context.theory_of lthy)
    val lines = File.read_lines (Path.append root (Path.basic file))
    val body = drop_prefix (not o String.isPrefix "  def decideWith(") lines
    val rhs = HOLogic.mk_list HOLogic.stringT (map HOLogic.mk_string body)
  in
    lthy |> Local_Theory.define ((Binding.name "glue", NoSyn),
      ((Binding.name "glue_def", []), rhs)) |> snd
  end

fun read_machine name file lthy =
  let
    val root = Resources.master_directory (Proof_Context.theory_of lthy)
    val raw = File.read (Path.append root (Path.basic file))
    val rhs = HOLogic.mk_list HOLogic.natT
      (map (HOLogic.mk_number HOLogic.natT o Char.ord) (String.explode raw))
  in
    lthy |> Local_Theory.define ((Binding.name name, NoSyn),
      ((Binding.name (name ^ "_def"), []), rhs)) |> snd
  end
\<close>

end
