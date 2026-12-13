service Library {
  type CopyId = Int where value > 0
  type ReaderId = Int where value > 0

  state {
    copies: Set[CopyId]
    members: Set[ReaderId]
    loans: CopyId -> lone ReaderId
    holds: CopyId -> lone ReaderId
  }

  invariant validLoans:
    all c in loans | c in copies and loans[c] in members

  invariant validHolds:
    all c in holds | c in copies and holds[c] in members

  operation Borrow {
    input: copy: CopyId, reader: ReaderId
    requires:
      copy in copies
      reader in members
      copy not in loans
      copy in holds implies holds[copy] = reader
    ensures:
      loans' = loans + {copy -> reader}
      holds' = holds - {copy}
      copies' = copies
      members' = members
  }

  operation Lookup {
    input: copy: CopyId
    output: borrower: ReaderId
    requires:
      copy in loans
    ensures:
      borrower = loans[copy]
      loans' = loans
      holds' = holds
      copies' = copies
      members' = members
  }

  operation Reserve {
    input: copy: CopyId, reader: ReaderId
    requires:
      copy in loans
      reader in members
      reader != loans[copy]
      copy not in holds
    ensures:
      holds' = holds + {copy -> reader}
      loans' = loans
      copies' = copies
      members' = members
  }

  operation Return {
    input: copy: CopyId
    requires:
      copy in loans
    ensures:
      loans' = loans - {copy}
      holds' = holds
      copies' = copies
      members' = members
  }
}
