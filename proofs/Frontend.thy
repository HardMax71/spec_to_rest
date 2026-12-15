theory Frontend
  imports Decision
begin

type_synonym column = "string \<times> string \<times> string \<times> bool"
type_synonym shapes = "(string \<times> column list) list"
type_synonym pattern_fields = "string \<times> (string \<times> string option) list"

datatype operand = Word string | Sequence "string list"
type_synonym condition = "operand \<times> string \<times> operand"
datatype rhs = Value operand | Arithmetic operand string operand | Conditional condition operand operand
type_synonym assignment = "string \<times> (string \<times> rhs option) list"
datatype answer = Deny string | Move assignment "assignment list"
datatype statement = Rule bool pattern_fields "condition list" answer "answer option"
type_synonym source_block = "pattern_fields \<times> statement list"
type_synonym source_program = "statement \<times> source_block list \<times> string"

fun separated :: "string \<Rightarrow> string list list \<Rightarrow> string list" where
  "separated sep [] = []"
| "separated sep [x] = x"
| "separated sep (x # y # xs) = x @ sep # separated sep (y # xs)"

fun parameters :: "string \<Rightarrow> string list list \<Rightarrow> string list" where
  "parameters name args = (if args = [] then [name] else name # ''('' # separated '','' args @ ['')''])"

fun binding_tokens :: "pattern_fields \<Rightarrow> string list" where
  "binding_tokens (name, args) = parameters name (map (\<lambda>(x,y). x #
    (case y of None \<Rightarrow> [] | Some z \<Rightarrow> [''as'',z])) args)"

fun tokens :: "operand \<Rightarrow> string list" where
  "tokens (Word x) = [x]"
| "tokens (Sequence xs) = ''['' # separated '','' (map (\<lambda>x. [x]) xs) @ ['']'']"

fun condition_tokens :: "condition \<Rightarrow> string list" where
  "condition_tokens (a, cmp, b) = tokens a @ cmp # tokens b"

fun rhs_tokens :: "rhs \<Rightarrow> string list" where
  "rhs_tokens (Value a) = tokens a"
| "rhs_tokens (Arithmetic a opn b) = tokens a @ opn # tokens b"
| "rhs_tokens (Conditional c a b) = ''if'' # condition_tokens c @ ''then'' # tokens a @ ''else'' # tokens b"

fun output_tokens :: "assignment \<Rightarrow> string list" where
  "output_tokens (name, args) = parameters name (map (\<lambda>(x,y). x #
    (case y of None \<Rightarrow> [] | Some z \<Rightarrow> ''='' # rhs_tokens z)) args)"

fun answer_tokens :: "answer \<Rightarrow> string list" where
  "answer_tokens (Deny code) = [''reject'',code]"
| "answer_tokens (Move s rs) = output_tokens s @ concat (map (\<lambda>r. ''emit'' # output_tokens r) rs)"

fun rule_tokens :: "bool \<Rightarrow> statement \<Rightarrow> string list" where
  "rule_tokens initial (Rule assertion e guard_list a b) =
    (if initial then ''start'' else if assertion then ''expect'' else ''on'') # binding_tokens e @
    (if guard_list = [] then [] else ''when'' # separated ''and'' (map condition_tokens guard_list)) @
    ''->'' # answer_tokens a @ (case b of None \<Rightarrow> [] | Some alt \<Rightarrow> ''else'' # ''->'' # answer_tokens alt)"

fun block_tokens :: "source_block \<Rightarrow> string list" where
  "block_tokens (s,rs) = ''in'' # binding_tokens s @ ''{'' # concat (map (rule_tokens False) rs) @ [''}'']"

fun program_tokens :: "source_program \<Rightarrow> string list" where
  "program_tokens (first,blocks,d) = rule_tokens True first @ concat (map block_tokens blocks) @
    [''otherwise'', ''reject'', d, ''}'']"

type_synonym scope = "(string \<times> (expr \<times> string \<times> bool)) list"

fun lookup :: "('a \<times> 'b) list \<Rightarrow> 'a \<Rightarrow> 'b \<Rightarrow> 'b" where
  "lookup [] x d = d"
| "lookup ((y,v) # rest) x d = (if x = y then v else lookup rest x d)"

fun bind_fields :: "shapes \<Rightarrow> bool \<Rightarrow> pattern_fields \<Rightarrow> scope" where
  "bind_fields fields saved (name, args) =
    map (\<lambda>(x, y, ty, opt). (case lookup args x None of None \<Rightarrow> x | Some z \<Rightarrow> z, Ref saved y, ty, opt))
      (lookup fields name [])"

fun kind_of :: "scope \<Rightarrow> operand \<Rightarrow> (string \<times> bool) option" where
  "kind_of env (Word x) = map_option snd (map_of env x)"
| "kind_of env (Sequence _) = None"

definition units :: "string \<Rightarrow> string" where
  "units x = (let ds = dropWhile ((=) (CHR ''0'')) (filter (\<lambda>c. c \<noteq> CHR ''.'') x)
              in if ds = [] then ''0'' else ds)"

fun read_arg :: "scope \<Rightarrow> string \<times> bool \<Rightarrow> operand \<Rightarrow> expr" where
  "read_arg env (ty,opt) (Sequence xs) = Items (''Item_'' @ ty) opt xs"
| "read_arg env (ty,opt) (Word x) =
    (case map_of env x of Some r \<Rightarrow> fst r | None \<Rightarrow>
       if take 1 x \<in> set [''0'',''1'',''2'',''3'',''4'',''5'',''6'',''7'',''8'',''9'']
       then Numeric (units x) else Member ty x)"

fun read_guard :: "scope \<Rightarrow> condition \<Rightarrow> test" where
  "read_guard env (a, cmp, b) =
    (let ty = (case kind_of env a of Some t \<Rightarrow> t | None \<Rightarrow> the (kind_of env b))
     in (read_arg env ty a, cmp, read_arg env ty b))"

fun read_rhs :: "scope \<Rightarrow> string \<times> bool \<Rightarrow> rhs \<Rightarrow> expr" where
  "read_rhs env ty (Value x) = read_arg env ty x"
| "read_rhs env ty (Arithmetic a opn b) = Calculate (read_arg env ty a) opn (read_arg env ty b)"
| "read_rhs env ty (Conditional c x y) =
    (case read_guard env c of (a, cmp, b) \<Rightarrow> Choose a cmp b (read_arg env ty x) (read_arg env ty y))"

definition tag :: "string \<Rightarrow> string" where
  "tag = map (\<lambda>c. if c = CHR ''.'' then CHR ''_'' else c)"

fun read_output :: "shapes \<Rightarrow> scope \<Rightarrow> assignment \<Rightarrow> construct" where
  "read_output fields env (name, args) = (tag name,
    map (\<lambda>(x, y, ty, opt). read_rhs env (ty,opt)
      (case lookup args x None of None \<Rightarrow> Value (Word x) | Some e \<Rightarrow> e)) (lookup fields name []))"

fun read_answer :: "shapes \<Rightarrow> shapes \<Rightarrow> scope \<Rightarrow> answer \<Rightarrow> result" where
  "read_answer states sinks env (Deny code) = Reject code"
| "read_answer states sinks env (Move s rs) =
    Commit (read_output states env s) (map (read_output sinks env) rs)"

fun variant_of :: "pattern_fields \<Rightarrow> variant" where
  "variant_of (name, args) = (tag name, args \<noteq> [])"

fun read_rule :: "shapes \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> pattern_fields option \<Rightarrow> statement \<Rightarrow> handler" where
  "read_rule states events sinks saved (Rule assertion e gs a b) =
    (if assertion \<and> saved \<noteq> None then Expect else
      (let env = (case saved of None \<Rightarrow> [] | Some s \<Rightarrow> bind_fields states True s)
                 @ bind_fields events False e
       in Handle (map_option variant_of saved, variant_of e)
            (map (read_guard env) gs) (read_answer states sinks env a)
            (map_option (read_answer states sinks env) b)))"

fun resolve_rules :: "shapes \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> source_program \<Rightarrow> handler list" where
  "resolve_rules states events sinks (first,blocks,d) =
    read_rule states events sinks None first #
    concat (map (\<lambda>(s,rs). map (read_rule states events sinks (Some s)) rs) blocks)"

definition source_correct :: "string list \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> string list \<Rightarrow> bool" where
  "source_correct words states events sinks code \<longleftrightarrow> (\<exists>p. program_tokens p = words \<and>
    implements code (resolve_rules states events sinks p) (snd (snd p)))"

theorem translation:
  assumes "program_tokens p = words"
      and "render_decision (lower (resolve_rules states events sinks p)) (snd (snd p)) = code"
  shows "source_correct words states events sinks code"
  unfolding source_correct_def using assms decision_correct by blast

ML \<open>
fun read_process file lthy =
  let
    val root = Resources.master_directory (Proof_Context.theory_of lthy)
    val raw = File.read (Path.append root (Path.basic file))
    fun word c = Char.isAlphaNum c
    fun scan [] = []
      | scan (#"/" :: #"/" :: cs) = scan (drop_prefix (fn c => c <> #"\n" andalso c <> #"\r") cs)
      | scan (c :: cs) =
          if Char.isSpace c then scan cs
          else if word c then
            let val (tail,rest) = chop_prefix word cs
            in String.implode (c :: tail) :: scan rest end
          else (case cs of
            d :: rest =>
              if member (op =) ["->","==","!=","<=",">="] (String.implode [c,d])
              then String.implode [c,d] :: scan rest else String.str c :: scan cs
          | [] => [String.str c])
    fun dotted (x :: "." :: y :: xs) = (x ^ "." ^ y) :: dotted xs
      | dotted (x :: xs) = x :: dotted xs
      | dotted [] = []
    val body = dotted (drop_prefix (fn token => token <> "start") (scan (String.explode raw)))
    val (rules,finish) = chop_prefix (fn token => token <> "otherwise") body
    val rhs = HOLogic.mk_list HOLogic.stringT (map HOLogic.mk_string (rules @ take 4 finish))
  in
    lthy |> Local_Theory.define ((Binding.name "source_words", NoSyn),
      ((Binding.name "source_words_def", []), rhs)) |> snd
  end
\<close>

end
