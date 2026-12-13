type Standard = string
predicate StandardWhere(value: string)
{
  isValidEmail(value)
}
type Account = string
predicate AccountWhere(value: string)
{
  matches_____________________(value)
}

predicate isValidEmail(s: string)
{
  exists a, d :: 0 < a < |s| && a + 1 < d < |s| - 1
    && s[a] == '@' && s[d] == '.'
    && (forall i :: 0 <= i < |s| ==> (i == a || s[i] != '@') && (var c := s[i] as int; !(9 <= c <= 13 || c == 32 || c == 133 || c == 160 || c == 5760 || 8192 <= c <= 8202 || c == 8232 || c == 8233 || c == 8239 || c == 8287 || c == 12288)))
}
predicate matches_____________________(s: string)
{
  exists a, d :: 0 < a < |s| && a + 1 < d < |s| - 1
    && s[a] == '@' && s[d] == '.'
    && (forall i :: 0 <= i < |s| ==> (i == a || s[i] != '@'))
}

predicate RequiresRead(x: Standard, y: Account)
{
  (StandardWhere(x))
  && (AccountWhere(y))
}
