service CompetingLoans {
  enum Status { READY, HELD, LOST }
  entity Book {
    id: Int
    status: Status
  }
  state { books: Int -> lone Book }
  transition Availability {
    entity: Book
    field: status
    READY -> HELD via Reserve
    READY -> LOST via ReportLost
  }
  operation Reserve {
    input: id: Int
    output: book: Book
    requires: id in books
    ensures:
      book = pre(books)[id] with { status = HELD }
      books' = pre(books) + {id -> book}
  }
  operation ReportLost {
    input: id: Int
    output: book: Book
    requires: id in books
    ensures:
      book = pre(books)[id] with { status = LOST }
      books' = pre(books) + {id -> book}
  }
  conventions {
    Reserve.http_method = "POST"
    Reserve.http_path = "/books/{id}/reserve"
    ReportLost.http_method = "POST"
    ReportLost.http_path = "/books/{id}/report-lost"
  }
}
