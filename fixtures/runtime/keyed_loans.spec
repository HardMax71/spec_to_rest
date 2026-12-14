service Lending {
  entity Loan {
    title: String
    days: Int
    borrowed_at: DateTime
  }
  state { loans: Int -> lone Loan }
  security {
    bearer: Bearer(bearer_format: "JWT")
  }

  operation CreateLoan {
    input: title: String, days: Int, borrowed_at: DateTime
    output: loan: Loan, id: Int
    requires_auth: bearer
    ensures:
      id not in pre(loans)
      loan.title = title
      loan.days = days
      loan.borrowed_at = borrowed_at
      loans' = pre(loans) + {id -> loan}
  }

  operation DeleteLoan {
    input: id: Int
    requires_auth: bearer
    requires: id in loans
    ensures:
      id not in loans'
      loans' = pre(loans) - {id}
  }

  conventions {
    CreateLoan.idempotency_key = true
    DeleteLoan.idempotency_key = true
    DeleteLoan.http_status_failure "missing" = 410
  }
}
