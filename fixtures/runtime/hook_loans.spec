service Lending {
  entity Loan {
    title: String
    days: Int
  }
  state { loans: Int -> lone Loan }
  security {
    bearer: Bearer(bearer_format: "JWT")
  }

  operation CreateLoan {
    input: title: String, days: Int
    output: loan: Loan, id: Int
    requires_auth: bearer
    ensures:
      id not in pre(loans)
      loan.title = title
      loan.days = days
      loans' = pre(loans) + {id -> loan}
  }

  conventions {
    CreateLoan.webhook = true
    CreateLoan.idempotency_key = true
  }
}
