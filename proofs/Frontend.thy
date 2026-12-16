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
datatype answers =
    Direct answer
  | Conditions "(condition list \<times> answer) list" "answer option"
  | Cases string "string list" string "(string list \<times> answer) list"
datatype statement =
    Rule bool pattern_fields "condition list" answer "answer option"
  | Group pattern_fields "string list" "string option" "condition list" "string option" answers
type_synonym source_block = "pattern_fields list \<times> statement list"
type_synonym source_program = "statement \<times> source_block list \<times> string"

fun separated :: "string \<Rightarrow> string list list \<Rightarrow> string list" where
  "separated sep [] = []"
| "separated sep [x] = x"
| "separated sep (x # y # xs) = x @ sep # separated sep (y # xs)"

fun parameters :: "string \<Rightarrow> string list list \<Rightarrow> string list" where
  "parameters name args = (if args = [] then [name] else name # ''('' # separated '','' args @ ['')''])"

datatype policy_tree = Yield string | Switch string "(string list \<times> policy_tree) list"
type_synonym parameter = "string \<times> string \<times> string \<times> string"
type_synonym local_policy = "string \<times> parameter list \<times> string \<times> string \<times> policy_tree \<times> bool"

fun policy_tokens :: "policy_tree \<Rightarrow> string list" where
  "policy_tokens (Yield v) = [v]"
| "policy_tokens (Switch x arms) = [''match'', x, ''{''] @
    concat (map (\<lambda>(labels,child). interpose ''|'' labels @ [''->''] @ policy_tokens child) arms) @ [''}'']"

fun declaration_tokens :: "local_policy \<Rightarrow> string list" where
  "declaration_tokens (n,params,t,ty,tree,used) =
    ''policy'' # parameters n (map (\<lambda>(x,k,_,_). [x,'':'',k]) params) @
    [''->'', t, ''{''] @ policy_tokens tree @ [''}'']"

definition nested_branch :: "string \<Rightarrow> string list \<Rightarrow> string list" where
  "nested_branch header body = header # body"

fun branch_lines :: "parameter list \<Rightarrow> string \<Rightarrow> string \<Rightarrow> policy_tree \<Rightarrow> string list" where
  "branch_lines params ty pad (Yield v) = [pad @ ty @ ''.'' @ v]"
| "branch_lines params ty pad (Switch x arms) =
    (let (_,arg,kind) = the (map_of params x)
     in (pad @ arg @ '' match'') #
       concat (map (\<lambda>(labels,child).
         let variants = map (\<lambda>l. kind @ ''.'' @ l) labels;
             header = pad @ ''  case '' @ concat (interpose '' | '' variants) @ '' =>''
         in case child of Yield v \<Rightarrow> [header @ '' '' @ ty @ ''.'' @ v]
          | Switch _ _ \<Rightarrow> nested_branch header (branch_lines params ty (pad @ ''    '') child)) arms))"

fun render_policy :: "local_policy \<Rightarrow> string list" where
  "render_policy (n,params,t,ty,tree,used) =
    (if used then
       (''  private def '' @ call (''policy_'' @ n) (map (\<lambda>(_,_,x,k). x @ '': '' @ k) params)
        @ '': '' @ ty @ '' ='') # branch_lines params ty ''    '' tree
     else [])"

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

fun other_tokens :: "answer option \<Rightarrow> string list" where
  "other_tokens None = []"
| "other_tokens (Some a) = [''else'', ''->''] @ answer_tokens a"

fun checks :: "condition list \<Rightarrow> string list" where
  "checks gs = separated ''and'' (map condition_tokens gs)"

fun answers_tokens :: "answers \<Rightarrow> string list" where
  "answers_tokens (Direct a) = ''->'' # answer_tokens a"
| "answers_tokens (Conditions arms other) =
    concat (map (\<lambda>(gs,a). ''when'' # checks gs @ ''->'' # answer_tokens a) arms) @ other_tokens other"
| "answers_tokens (Cases x args ty arms) =
    ''match'' # parameters x (map (\<lambda>y. [y]) args) @ ''{'' #
    concat (map (\<lambda>(labels,a). interpose ''|'' labels @ ''->'' # answer_tokens a) arms) @ [''}'']"

fun rule_tokens :: "bool \<Rightarrow> statement \<Rightarrow> string list" where
  "rule_tokens initial (Rule assertion e guard_list a b) =
    (if initial then ''start'' else if assertion then ''expect'' else ''on'') # binding_tokens e @
    (if guard_list = [] then [] else ''when'' # checks guard_list) @
    ''->'' # answer_tokens a @ other_tokens b"
| "rule_tokens initial (Group e fields wrong gs denied arms) =
    ''on'' # binding_tokens e @ [''{''] @
    (if fields = [] then [] else ''matching'' # interpose '','' fields @ other_tokens (map_option Deny wrong)) @
    (if gs = [] then [] else ''require'' # checks gs @ other_tokens (map_option Deny denied)) @
    answers_tokens arms @ [''}'']"

fun block_tokens :: "source_block \<Rightarrow> string list" where
  "block_tokens (ss,rs) = ''in'' # separated ''|'' (map binding_tokens ss) @ [''{''] @
    concat (map (rule_tokens False) rs) @ [''}'']"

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

fun read_guard :: "scope \<Rightarrow> condition \<Rightarrow> comparison" where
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

text \<open>The source snapshot supplies the field names, types and their order.
A fixed field must appear first in every state. An imported channel has no
declaration here, so only its local import name is checked in this file.\<close>

definition declared_type :: "string \<Rightarrow> string" where
  "declared_type ty = (if take 2 ty = ''T_'' then drop 2 ty else ty)"

fun declared_field :: "column \<Rightarrow> string \<times> string" where
  "declared_field (name,_,ty,_) = (name, declared_type ty)"

fun signature_words :: "nat \<Rightarrow> string \<times> column list \<Rightarrow> string list" where
  "signature_words n (name, cols) = parameters name
    (map (\<lambda>(x,ty). [x, '':'', ty]) (map declared_field (drop n cols)))"

definition state_declaration :: "(string \<times> string) list \<Rightarrow> shapes \<Rightarrow> string list \<Rightarrow> bool" where
  "state_declaration common rows words =
    (list_all (\<lambda>(_, cols). map declared_field (take (length common) cols) = common) rows \<and>
     separated ''|'' (map (signature_words (length common)) rows) = words)"

definition channel_declaration :: "string list \<Rightarrow> shapes \<Rightarrow> string list list \<Rightarrow> bool" where
  "channel_declaration imports rows words =
     (map (signature_words 0) (take (length words) rows) = words \<and>
      list_all (\<lambda>(name, _). List.member imports (takeWhile (\<lambda>c. c \<noteq> CHR ''.'') name))
        (drop (length words) rows))"

fun constructor_line :: "string \<times> column list \<Rightarrow> string" where
  "constructor_line (name,fields) =
    ''    case '' @ call (tag name) (map (\<lambda>(_,x,ty,_). x @ '': '' @ ty) fields)"

definition constructors :: "string \<Rightarrow> shapes \<Rightarrow> string list" where
  "constructors type_name variants =
     (if variants = [] then [''  sealed trait '' @ type_name @ '' derives CanEqual'']
      else (''  enum '' @ type_name @ '' derives CanEqual:'') # map constructor_line variants)"

lemma constructor_layout:
  assumes "i < length variants"
  shows "constructors type_name variants ! Suc i = constructor_line (variants ! i)"
proof -
  have "variants \<noteq> []" using assms by auto
  then show ?thesis using assms by (simp add: constructors_def)
qed

fun read_output :: "shapes \<Rightarrow> scope \<Rightarrow> assignment \<Rightarrow> construct" where
  "read_output fields env (name, args) = (tag name,
    map (\<lambda>(x, y, ty, opt). read_rhs env (ty,opt)
      (case lookup args x None of None \<Rightarrow> Value (Word x) | Some e \<Rightarrow> e)) (lookup fields name []))"

fun read_answer :: "shapes \<Rightarrow> shapes \<Rightarrow> scope \<Rightarrow> answer \<Rightarrow> result" where
  "read_answer states sinks env (Deny code) = Reject code"
| "read_answer states sinks env (Move s rs) =
    Commit (read_output states env s) (map (read_output sinks env) rs)"

fun variant_of :: "shapes \<Rightarrow> pattern_fields \<Rightarrow> variant" where
  "variant_of fields (name, args) = (tag name, lookup fields name [] \<noteq> [])"

fun read_field :: "scope \<Rightarrow> string \<Rightarrow> expr" where
  "read_field env x = fst (the (map_of env x))"

fun read_choices ::
  "shapes \<Rightarrow> shapes \<Rightarrow> scope \<Rightarrow> route \<Rightarrow> test list \<Rightarrow> answers \<Rightarrow> handler list" where
  "read_choices states sinks env r pre (Direct a) =
    [Handle r pre (read_answer states sinks env a) None]"
| "read_choices states sinks env r pre (Conditions arms other) =
    concat (map (\<lambda>(gs,a). let tests = map (read_guard env) gs in
      Handle r (pre @ map Guard tests) (read_answer states sinks env a) None #
      (case other of None \<Rightarrow> [] | Some b \<Rightarrow>
        [Handle r (pre @ [Unless tests]) (read_answer states sinks env b) None])) arms)"
| "read_choices states sinks env r pre (Cases x args ty arms) =
    (let arg = (if args = [] then read_field env x else Invoke x (map (read_field env) args)) in
      concat (map (\<lambda>(labels,a). map (\<lambda>v. Handle r
        (pre @ [Guard (arg,''=='', Member ty v)]) (read_answer states sinks env a) None) labels) arms))"

fun read_rule :: "shapes \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> string \<Rightarrow> pattern_fields option \<Rightarrow> statement \<Rightarrow> handler list" where
  "read_rule states events sinks fallback saved (Rule assertion e gs a b) =
    (let env = (case saved of None \<Rightarrow> [] | Some s \<Rightarrow> bind_fields states True s)
                @ bind_fields events False e;
         r = (map_option (variant_of states) saved, variant_of events e);
         tests = map (read_guard env) gs;
         action = read_answer states sinks env a;
         other = map_option (read_answer states sinks env) b
     in [if assertion \<and> saved \<noteq> None then Expect r tests action other
         else Handle r (map Guard tests) action other])"
| "read_rule states events sinks fallback saved (Group e fields wrong gs denied arms) =
    (let previous = bind_fields states True (the saved);
         incoming = bind_fields events False (fst e, snd e @ map (\<lambda>x. (x, Some (''paired_'' @ x))) fields);
         env = previous @ incoming;
         same = map (\<lambda>x. (read_field incoming (''paired_'' @ x), ''=='', read_field previous x)) fields;
         tests = map (read_guard env) gs;
         r = (map_option (variant_of states) saved, variant_of events e)
     in (if fields = [] then [] else
           [Handle r [Unless same] (Reject (case wrong of None \<Rightarrow> fallback | Some code \<Rightarrow> code)) None]) @
        (case denied of None \<Rightarrow> [] | Some code \<Rightarrow>
           [Handle r (map Guard same @ [Unless tests]) (Reject code) None]) @
        read_choices states sinks env r (map Guard (same @ tests)) arms)"

fun resolve_rules :: "shapes \<Rightarrow> shapes \<Rightarrow> shapes \<Rightarrow> source_program \<Rightarrow> handler list" where
  "resolve_rules states events sinks (first,blocks,d) =
    read_rule states events sinks d None first @
    concat (map (\<lambda>(ss,rs). concat (map (\<lambda>s.
      concat (map (read_rule states events sinks d (Some s)) rs)) ss)) blocks)"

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
    val tokens = scan (String.explode raw)
    fun policies ("policy" :: n :: "(" :: more) = "policy" :: n :: "(" :: more
      | policies (_ :: more) = policies more
      | policies [] = []
    val declarations = policies (take_prefix (fn token => token <> "process") tokens)
    val state = drop_prefix (fn token => token <> "process") tokens
    val fixed = take_prefix (fn token => token <> "state") (drop 5 state)
    val body = dotted (drop_prefix (fn token => token <> "start") tokens)
    val (rules,finish) = chop_prefix (fn token => token <> "otherwise") body
    val header = take_prefix (fn token => token <> "process") tokens
    val state_words = take_prefix (fn token => token <> "start")
      (drop 1 (drop_prefix (fn token => token <> "state") state))
    fun messages owner (name :: rest) =
          let
            val (fields, more) = (case rest of
                "(" :: _ => let val (args, tail) = chop_prefix (fn t => t <> ")") rest
                            in (args @ [")"], drop 1 tail) end
              | _ => ([],rest))
            val row = (owner ^ "." ^ name) :: fields
          in row :: (case more of "|" :: xs => messages owner xs | _ => []) end
      | messages _ [] = error "Missing port variant"
    fun channels kind (direction :: owner :: "=" :: rest) =
          (if direction = kind then messages owner rest else []) @ channels kind rest
      | channels kind (_ :: rest) = channels kind rest
      | channels _ [] = []
    fun imported ("import" :: ":" :: xs) = imported xs
      | imported ("import" :: xs) = selections (drop 1 (drop_prefix (fn t => t <> "{") xs))
      | imported (_ :: xs) = imported xs
      | imported [] = []
    and selections ("}" :: xs) = imported xs
      | selections ("," :: xs) = selections xs
      | selections (_ :: "as" :: alias :: xs) = alias :: selections xs
      | selections (name :: xs) = name :: selections xs
      | selections [] = error "Unclosed import"
    fun strings words = HOLogic.mk_list HOLogic.stringT (map HOLogic.mk_string words)
    fun rows kind = HOLogic.mk_list (HOLogic.listT HOLogic.stringT)
      (map strings (channels kind header))
    fun evidence name value = Local_Theory.define ((Binding.name name, NoSyn),
      ((Binding.name (name ^ "_def"), []), value)) #> snd
  in
    lthy |> evidence "policy_words" (strings declarations)
      |> evidence "fixed_words" (strings fixed)
      |> evidence "state_words" (strings state_words)
      |> evidence "imported_names" (strings (imported header))
      |> evidence "event_words" (rows "source")
      |> evidence "request_words" (rows "sink")
      |> evidence "source_words" (strings (rules @ take 4 finish))
  end
\<close>

end
