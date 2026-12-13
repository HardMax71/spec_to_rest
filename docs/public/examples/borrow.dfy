// Excerpt from the library-loans translation, with a hand-written Borrow body.

datatype Option<T> = None | Some(value: T)

ghost function TheBy<K, V>(m: map<K, V>, p: K -> bool): K
  requires exists k :: k in m && p(k)
  requires forall k1, k2 :: k1 in m && k2 in m && p(k1) && p(k2) ==> k1 == k2
  ensures TheBy(m, p) in m && p(TheBy(m, p))
{
  var k :| k in m && p(k); k
}

ghost function TheBySet<T>(s: set<T>, p: T -> bool): T
  requires exists x :: x in s && p(x)
  requires forall x1, x2 :: x1 in s && x2 in s && p(x1) && p(x2) ==> x1 == x2
  ensures TheBySet(s, p) in s && p(TheBySet(s, p))
{
  var x :| x in s && p(x); x
}

type CopyId = int
predicate CopyIdWhere(value: int)
{
  value > 0
}
type ReaderId = int
predicate ReaderIdWhere(value: int)
{
  value > 0
}

datatype Loan = Loan(id: CopyId, borrower: ReaderId)

predicate LoanInv(x: Loan)
{
  (CopyIdWhere(x.id))
  && (ReaderIdWhere(x.borrower))
}

class ServiceState
{
  var loans: map<CopyId, Loan>
  var members: set<ReaderId>
  var copies: set<CopyId>
}

predicate ServiceStateInv(st: ServiceState)
  reads st
{
  (forall c :: (c in st.loans) ==> (((c in st.copies && st.loans[c].id == c) && st.loans[c].borrower in st.members)))
  && (forall k :: k in st.loans ==> CopyIdWhere(k))
  && (forall k :: k in st.loans ==> LoanInv(st.loans[k]))
}

predicate RequiresBorrow(st: ServiceState, copy: CopyId, reader: ReaderId)
  reads st
{
  (ServiceStateInv(st))
  && (CopyIdWhere(copy))
  && (ReaderIdWhere(reader))
  && (copy in st.copies)
  && (reader in st.members)
  && (copy !in st.loans)
}
method Borrow(st: ServiceState, copy: CopyId, reader: ReaderId) returns (loan: Loan)
  modifies st
  requires ServiceStateInv(st)
  requires CopyIdWhere(copy)
  requires ReaderIdWhere(reader)
  requires copy in st.copies
  requires reader in st.members
  requires copy !in st.loans
  ensures loan.id == copy
  ensures loan.borrower == reader
  ensures st.loans == old(st.loans)[copy := loan]
  ensures st.members == old(st.members)
  ensures st.copies == old(st.copies)
  ensures ServiceStateInv(st)
{
  loan := Loan(copy, reader);
  st.loans := st.loans[copy := loan];
}
