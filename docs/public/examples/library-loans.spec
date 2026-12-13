service Library {
  type CopyId = Int where value > 0
  type ReaderId = Int where value > 0

  entity Loan {
    id: CopyId
    borrower: ReaderId
  }

  state {
    loans: CopyId -> lone Loan
    members: Set[ReaderId]
    copies: Set[CopyId]
  }

  invariant validLoans:
    all c in loans | c in copies and loans[c].id = c and loans[c].borrower in members

  operation Borrow {
    input: copy: CopyId, reader: ReaderId
    output: loan: Loan
    requires:
      copy in copies
      reader in members
      copy not in loans
    ensures:
      loan.id = copy
      loan.borrower = reader
      loans' = pre(loans) + {copy -> loan}
      members' = members
      copies' = copies
  }

  operation Lookup {
    input: copy: CopyId
    output: loan: Loan
    requires:
      copy in loans
    ensures:
      loan = loans[copy]
      loans' = loans
      members' = members
      copies' = copies
  }

  operation ReturnCopy {
    input: copy: CopyId
    requires:
      copy in loans
    ensures:
      loans' = loans - {copy}
      copy not in loans'
      members' = members
      copies' = copies
  }
}
