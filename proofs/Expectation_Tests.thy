theory Expectation_Tests
  imports Expectations
begin

definition channel :: route where
  "channel = (Some (''Pending'',True),(''Approval'',False))"

definition threshold :: "string \<Rightarrow> comparison" where
  "threshold opn = (Ref True ''amount'', opn, Ref True ''limit'')"

definition payment :: "string list \<Rightarrow> result" where
  "payment work = Commit (''Paid'',[]) (map (\<lambda>name. (name,[Ref True ''amount''])) work)"

definition review :: result where
  "review = Commit (''Review'',[]) []"

definition model :: "string \<Rightarrow> string list \<Rightarrow> handler list" where
  "model opn work =
    [Handle channel [Guard (threshold opn)] (payment work) (Some review),
     Expect channel [threshold ''==''] review None,
     Expect channel [threshold ''<''] (payment [''Record'',''Pay'']) (Some review)]"

lemma boundary_and_else: "checked_claims (model ''<'' [''Record'',''Pay'']) ''Denied''"
  by code_simp

lemma wrong_boundary: "\<not> checked_claims (model ''<='' [''Record'',''Pay'']) ''Denied''"
  by code_simp

lemma swapped_requests: "\<not> checked_claims (model ''<'' [''Pay'',''Record'']) ''Denied''"
  by code_simp

lemma ignored_else:
  "\<not> checked_claims
    [Handle channel [Guard (threshold ''<'')] review None,
     Expect channel [threshold ''<''] review (Some (Reject ''WrongCode''))] ''Denied''"
  by code_simp

end
