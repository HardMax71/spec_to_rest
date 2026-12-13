service Library {
  type CopyId = Int where value > 0
  type ReaderId = Int where value > 0

  entity Copy {
    id: CopyId
    borrower: Option[ReaderId]
    held_for: Option[ReaderId]
  }

  state {
    copies: CopyId -> lone Copy
    members: Set[ReaderId]
  }

  invariant copyNumbers:
    all c in copies | copies[c].id = c

  invariant validLoans:
    all c in copies |
      copies[c].borrower = none or
      (some r in members | copies[c].borrower = some(r))

  invariant validHolds:
    all c in copies |
      copies[c].held_for = none or
      (some r in members | copies[c].held_for = some(r))

  operation Borrow {
    input: copy: CopyId, reader: ReaderId
    output: item: Copy
    requires:
      copy in copies
      reader in members
      copies[copy].borrower = none
      copies[copy].held_for = none or copies[copy].held_for = some(reader)
    ensures:
      item = pre(copies)[copy] with { borrower = some(reader), held_for = none }
      copies' = pre(copies) + {copy -> item}
      members' = members
  }

  operation Lookup {
    input: copy: CopyId
    output: item: Copy
    requires:
      copy in copies
    ensures:
      item = copies[copy]
      copies' = copies
      members' = members
  }

  operation Reserve {
    input: copy: CopyId, reader: ReaderId
    output: item: Copy
    requires:
      copy in copies
      reader in members
      copies[copy].borrower != none
      copies[copy].borrower != some(reader)
      copies[copy].held_for = none
    ensures:
      item = pre(copies)[copy] with { held_for = some(reader) }
      copies' = pre(copies) + {copy -> item}
      members' = members
  }

  operation ReturnCopy {
    input: copy: CopyId
    output: item: Copy
    requires:
      copy in copies
      copies[copy].borrower != none
    ensures:
      item = pre(copies)[copy] with { borrower = none }
      copies' = pre(copies) + {copy -> item}
      members' = members
  }

  conventions {
    Borrow.http_method = "POST"
    Borrow.http_path = "/copies/{copy}/loans"
    Borrow.http_status_success = 201

    Reserve.http_method = "POST"
    Reserve.http_path = "/copies/{copy}/holds"
    Reserve.http_status_success = 201

    ReturnCopy.http_method = "POST"
    ReturnCopy.http_path = "/copies/{copy}/return"
  }
}
